package com.example

import com.example.cartridge.AlpineRootfsInstaller
import com.example.cartridge.CartridgeRepository
import com.example.cartridge.CowLayerOrigin
import com.example.cartridge.VirtualReadResult
import com.example.pty.Arm64ElfBuilder
import com.example.pty.LaunchReport
import com.example.pty.MemExecProbeEntry
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.example.terminal.Vt100Emulator
import com.example.ui.screens.TERMINAL_INPUT_SENTINEL
import com.example.ui.screens.computeTerminalBufferEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KerneliaCoreTest {

  @Test
  fun cartridgeCow_copyUpAndWhiteout_neverModifiesBase() {
    val tempRoot = Files.createTempDirectory("kernelia_cow_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      val base = repo.ensureBaseAssembled()
      val clone = repo.cloneBase("mi-clon")

      // 1. Base file initially appears as LOWER in clone
      val initial = repo.readMergedFile(clone, "/etc/hostname") as VirtualReadResult.Text
      assertEquals(CowLayerOrigin.LOWER, initial.origin)
      assertEquals("kernelia\n", initial.content)

      // 2. Editing in clone performs copy-up without changing base
      repo.writeFile(clone, "/etc/hostname", "clon-host\n")
      val editedClone = repo.readMergedFile(clone, "/etc/hostname") as VirtualReadResult.Text
      assertEquals(CowLayerOrigin.COPY_UP, editedClone.origin)
      assertEquals("clon-host\n", editedClone.content)

      val untouchedBase = repo.readMergedFile(base, "/etc/hostname") as VirtualReadResult.Text
      assertEquals("kernelia\n", untouchedBase.content)

      // 3. Deleting a LOWER file creates whiteout .wh.* in clone only
      repo.deleteEntry(clone, "/root/bienvenida.txt")
      val afterDelete = repo.readMergedFile(clone, "/root/bienvenida.txt")
      assertTrue(afterDelete is VirtualReadResult.BinaryOrError)
      assertTrue(File(clone.upperPath!!, "root/.wh.bienvenida.txt").exists())
      assertTrue(File(base.lowerPath, "root/bienvenida.txt").exists())

      // 4. Resetting upper restores base view cleanly
      repo.resetCloneUpper(clone)
      val restored = repo.readMergedFile(clone, "/root/bienvenida.txt") as VirtualReadResult.Text
      assertEquals(CowLayerOrigin.LOWER, restored.origin)
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun busyboxMigration_preservesRegularFileAsAnteriorBackup() {
    val tempRoot = Files.createTempDirectory("kernelia_bb_test").toFile()
    val fakeNativeDir = Files.createTempDirectory("kernelia_nat_test").toFile()
    try {
      val libBusybox = File(fakeNativeDir, "libbusybox.so").apply { writeText("ELF_MOCK") }
      val repoNoLib = CartridgeRepository(baseDir = tempRoot, nativeLibDir = null)
      repoNoLib.ensureBaseAssembled()
      val legacyFile = repoNoLib.busyboxPathInRootfs().apply {
        parentFile?.mkdirs()
        writeText("OLD_BINARY")
      }
      assertTrue(legacyFile.isFile)

      val repoWithLib = CartridgeRepository(baseDir = tempRoot, nativeLibDir = fakeNativeDir.absolutePath)
      repoWithLib.migrateBusyboxLink()

      val backup = File(legacyFile.parentFile, "busybox.anterior")
      assertTrue(backup.exists())
      assertEquals("OLD_BINARY", backup.readText())
      assertTrue(libBusybox.exists())
    } finally {
      tempRoot.deleteRecursively()
      fakeNativeDir.deleteRecursively()
    }
  }

  @Test
  fun launchReport_preservesPerStepErrnoWithoutMasking() {
    val json = """
      {
        "masterFd": -1,
        "pid": -1,
        "ptyNum": 4,
        "failedStage": 10,
        "exePath": "/data/app/lib/arm64/libbusybox.so",
        "steps": [
          {"step": "open_ptmx", "errno": 0, "msg": "ok"},
          {"step": "tiocsptlck", "errno": 0, "msg": "ok"},
          {"step": "execve_direct", "errno": 2, "msg": "No such file or directory"},
          {"step": "memfd_create", "errno": 0, "msg": "ok"},
          {"step": "execveat_memfd", "errno": 13, "msg": "Permission denied"}
        ]
      }
    """.trimIndent()

    val report = LaunchReport.fromJson(json)
    assertFalse(report.isSuccess)
    assertEquals(2, report.steps.first { it.step == "execve_direct" }.errno)
    assertEquals(13, report.steps.first { it.step == "execveat_memfd" }.errno)
    assertTrue(report.summaryError().contains("execve_direct"))
    assertTrue(report.summaryError().contains("2"))

    val okProbeJson = """
      {
        "masterFd": -1,
        "pid": -1,
        "ptyNum": 2,
        "failedStage": 0,
        "exePath": "/system/bin/sh",
        "steps": [
          {"step": "open_ptmx", "errno": 0, "msg": "ok"},
          {"step": "tiocsptlck", "errno": 0, "msg": "ok"},
          {"step": "tiocgptn", "errno": 0, "msg": "ok"},
          {"step": "open_slave", "errno": 0, "msg": "ok"},
          {"step": "fork", "errno": 0, "msg": "ok"},
          {"step": "execve_direct", "errno": 0, "msg": "ok"}
        ]
      }
    """.trimIndent()
    val okProbe = LaunchReport.fromJson(okProbeJson)
    assertFalse(okProbe.isSuccess)
    assertTrue(okProbe.isProbeSuccess)
    assertEquals("Ejecución permitida (errno 0)", okProbe.summaryError())
  }

  @Test
  fun vt100Emulator_decodesSplitUtf8AndPreservesResize() {
    val vt = Vt100Emulator(initialCols = 20, initialRows = 6)
    val textBytes = "hola ñandú\r\nlinea 2".toByteArray(Charsets.UTF_8)
    // Split mid-UTF8 sequence intentionally
    vt.feedBytes(textBytes.copyOfRange(0, 6))
    vt.feedBytes(textBytes.copyOfRange(6, textBytes.size))

    val snap1 = vt.snapshot()
    val line0 = snap1.visibleLines[0].map { it.ch }.joinToString("").trimEnd()
    val line1 = snap1.visibleLines[1].map { it.ch }.joinToString("").trimEnd()
    assertEquals("hola ñandú", line0)
    assertEquals("linea 2", line1)

    vt.resize(30, 10)
    val snap2 = vt.snapshot()
    assertEquals(30, snap2.cols)
    assertEquals(10, snap2.rows)
    assertEquals("hola ñandú", snap2.visibleLines[0].map { it.ch }.joinToString("").trimEnd())
  }

  @Test
  fun vt100Snapshot_toPlainText_trimsTrailingSpacesAndBlankRows() {
    val vt = Vt100Emulator(initialCols = 24, initialRows = 5)
    vt.feedText("/ # ls /\r\nbin   etc   usr\r\n")
    val plain = vt.snapshot().toPlainText()
    assertEquals("/ # ls /\nbin   etc   usr", plain)
  }

  @Test
  fun terminalBufferEdit_handlesComposingBackspaceAndEnter() {
    // 1. Plain commit with Enter
    val enterEdit = computeTerminalBufferEdit(
      previousSentTail = "",
      newValue = TextFieldValue("${TERMINAL_INPUT_SENTINEL}ls\n", TextRange(5)),
    )
    assertEquals(listOf("ls\r"), enterEdit.emittedChunks)
    assertEquals(TERMINAL_INPUT_SENTINEL, enterEdit.nextFieldValue.text)
    assertEquals("", enterEdit.nextSentTail)

    // 2. Backspace into sentinel
    val bsEdit = computeTerminalBufferEdit(
      previousSentTail = "",
      newValue = TextFieldValue(" ", TextRange(1)),
    )
    assertEquals(listOf("\u007F"), bsEdit.emittedChunks)
    assertEquals(TERMINAL_INPUT_SENTINEL, bsEdit.nextFieldValue.text)

    // 3. Composing word followed by autocorrect commit
    val comp1 = computeTerminalBufferEdit(
      previousSentTail = "",
      newValue = TextFieldValue(
        text = "${TERMINAL_INPUT_SENTINEL}l",
        selection = TextRange(3),
        composition = TextRange(2, 3),
      ),
    )
    assertEquals(listOf("l"), comp1.emittedChunks)
    assertEquals("l", comp1.nextSentTail)

    val compCommit = computeTerminalBufferEdit(
      previousSentTail = comp1.nextSentTail,
      newValue = TextFieldValue("${TERMINAL_INPUT_SENTINEL}apk ", TextRange(6)),
    )
    assertEquals(listOf("\u007F", "apk "), compCommit.emittedChunks)
    assertEquals(TERMINAL_INPUT_SENTINEL, compCommit.nextFieldValue.text)
    assertEquals("", compCommit.nextSentTail)
  }

  @Test
  fun memExecProbe_parsesMixedResults() {
    val json = """
      {
        "probes": [
          {"mode":"anon_wx_mprotect","ok":true,"stage":"ok","errno":0,"signal":0,"msg":"OK (ret=42)"},
          {"mode":"anon_rwx_mmap","ok":false,"stage":"mmap","errno":13,"signal":0,"msg":"Permission denied"},
          {"mode":"filesdir_mmap_rx","ok":false,"stage":"mmap","errno":13,"signal":0,"msg":"Permission denied"}
        ]
      }
    """.trimIndent()

    val parsed = MemExecProbeEntry.listFromJson(json)
    assertEquals(3, parsed.size)
    assertTrue(parsed[0].ok)
    assertEquals("anon_wx_mprotect", parsed[0].mode)
    assertFalse(parsed[1].ok)
    assertEquals(13, parsed[1].errno)
    assertEquals("filesdir_mmap_rx", parsed[2].mode)
  }

  @Test
  fun arm64ElfBuilder_createsValidElf64Aarch64Binary() {
    val tempRoot = Files.createTempDirectory("kernelia_elf_test").toFile()
    try {
      val elfBytes = Arm64ElfBuilder.buildHelloWorldElf()
      assertEquals(177, elfBytes.size)
      val file = File(tempRoot, "hello.elf").apply { writeBytes(elfBytes) }
      assertTrue(Arm64ElfBuilder.isElf64Aarch64(file))
      assertTrue(elfBytes.decodeToString().contains("KERNELIA_USERLAND_ELF_OK\n"))
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun alpineInstaller_parsesLatestReleasesYaml() {
    val sampleYaml = """
      ---
      - arch: aarch64
        flavor: alpine-uboot
        file: alpine-uboot-3.21.3-aarch64.tar.gz
        sha256: 0000
      - arch: aarch64
        flavor: alpine-minirootfs
        version: 3.21.3
        file: alpine-minirootfs-3.21.3-aarch64.tar.gz
        sha256: abcdef123456
    """.trimIndent()

    val info = AlpineRootfsInstaller.parseLatestReleasesYaml(sampleYaml)!!
    assertEquals("3.21.3", info.version)
    assertEquals("alpine-minirootfs-3.21.3-aarch64.tar.gz", info.fileName)
    assertEquals("abcdef123456", info.sha256)
    assertTrue(info.downloadUrl.endsWith("alpine-minirootfs-3.21.3-aarch64.tar.gz"))
  }

  @Test
  fun alpineInstaller_extractsTarGzWithPermissionsAndSafeSymlink() {
    val tempRoot = Files.createTempDirectory("kernelia_tar_test").toFile()
    try {
      val tarGzBytes = buildMinimalTestTarGz()
      val stats = AlpineRootfsInstaller.extractTarGz(
        inputStream = ByteArrayInputStream(tarGzBytes),
        destRoot = tempRoot,
      )

      assertEquals(1, stats.filesExtracted)
      assertEquals(1, stats.symlinksCreated)

      val hello = File(tempRoot, "bin/hello")
      assertTrue(hello.exists())
      assertEquals("hi\n", hello.readText())
      assertTrue(hello.canExecute())

      val shLink = File(tempRoot, "bin/sh")
      val linkTarget = Files.readSymbolicLink(shLink.toPath()).toString()
      assertEquals("hello", linkTarget)
      assertEquals("bin/secret", AlpineRootfsInstaller.normalizeArchiveRelPath("../../bin/secret"))
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  private fun buildMinimalTestTarGz(): ByteArray {
    val tarOut = ByteArrayOutputStream()
    // 1. Directory "bin/"
    tarOut.write(createTarHeader(name = "bin/", mode = 493, size = 0, typeFlag = '5'))
    // 2. Regular executable file "bin/hello"
    val content = "hi\n".toByteArray()
    tarOut.write(createTarHeader(name = "bin/hello", mode = 493, size = content.size.toLong(), typeFlag = '0'))
    tarOut.write(content)
    val pad = (512 - (content.size % 512)) % 512
    if (pad > 0) tarOut.write(ByteArray(pad))
    // 3. Symlink "bin/sh" -> "/bin/hello" (should normalize safely to "hello" inside bin/)
    tarOut.write(
      createTarHeader(
        name = "bin/sh",
        mode = 511,
        size = 0,
        typeFlag = '2',
        linkName = "/bin/hello",
      )
    )
    // End-of-archive 2 zero blocks
    tarOut.write(ByteArray(1024))

    val gzOut = ByteArrayOutputStream()
    GZIPOutputStream(gzOut).use { it.write(tarOut.toByteArray()) }
    return gzOut.toByteArray()
  }

  private fun createTarHeader(
    name: String,
    mode: Int,
    size: Long,
    typeFlag: Char,
    linkName: String = "",
  ): ByteArray {
    val h = ByteArray(512)
    name.toByteArray().copyInto(h, 0)
    String.format("%07o\u0000", mode).toByteArray().copyInto(h, 100)
    "0000000\u0000".toByteArray().copyInto(h, 108)
    "0000000\u0000".toByteArray().copyInto(h, 116)
    String.format("%011o\u0000", size).toByteArray().copyInto(h, 124)
    "00000000000\u0000".toByteArray().copyInto(h, 136)
    for (i in 148 until 156) h[i] = ' '.code.toByte()
    h[156] = typeFlag.code.toByte()
    linkName.toByteArray().copyInto(h, 157)
    "ustar\u000000".toByteArray().copyInto(h, 257)
    val csum = h.sumOf { it.toInt() and 0xFF }
    String.format("%06o\u0000 ", csum).toByteArray().copyInto(h, 148)
    return h
  }
}
