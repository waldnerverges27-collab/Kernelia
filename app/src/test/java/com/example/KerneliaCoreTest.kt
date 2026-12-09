package com.example

import com.example.cartridge.AlpineRootfsInstaller
import com.example.cartridge.CartridgeArchive
import com.example.cartridge.CartridgeRepository
import com.example.cartridge.CowLayerOrigin
import com.example.cartridge.VirtualReadResult
import com.example.pty.Arm64ElfBuilder
import com.example.pty.LaunchReport
import com.example.pty.MemExecProbeEntry
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import com.example.terminal.Vt100Emulator
import com.example.ui.screens.TERMINAL_INPUT_SENTINEL
import com.example.ui.screens.computeTerminalBufferEdit
import com.example.ui.screens.handleTerminalHardwareKey
import com.example.ui.screens.renderVisibleText
import com.example.ui.screens.xterm256Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
  fun cartridgeCow_opaqueDirAndUpperRevert_isolatesCleanly() {
    val tempRoot = Files.createTempDirectory("kernelia_opq_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()
      val clone = repo.cloneBase("opq-clon")

      // Deleting /etc (present in lower) then recreating /etc should mark it opaque (.wh..wh..opq)
      // so old lower files like /etc/hostname stay hidden, while newly created /etc/newfile appears as UPPER.
      repo.deleteEntry(clone, "/etc")
      repo.createDirectory(clone, "/etc")
      repo.writeFile(clone, "/etc/newfile", "hola\n")

      val hiddenHostname = repo.readMergedFile(clone, "/etc/hostname")
      assertTrue(hiddenHostname is VirtualReadResult.BinaryOrError)
      assertTrue(File(clone.upperPath!!, "etc/${CartridgeRepository.OPAQUE_MARKER}").exists())

      val listed = repo.listMergedDir(clone, "/etc")
      assertEquals(listOf("newfile"), listed.map { it.name })
      assertEquals(CowLayerOrigin.UPPER, listed.first().origin)

      // Upper changes list should exclude .wh..wh..opq metadata and let us revert /etc/newfile cleanly
      val changes = repo.listUpperChanges(clone)
      assertTrue(changes.any { it.virtualPath == "/etc/newfile" && !it.isWhiteout && !it.shadowsLower })
      assertFalse(changes.any { it.virtualPath.contains(CartridgeRepository.OPAQUE_MARKER) })

      repo.revertUpperEntry(clone, "/etc/newfile")
      assertTrue(repo.readMergedFile(clone, "/etc/newfile") is VirtualReadResult.BinaryOrError)
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun cartridgeCow_cloneFromExistingClone_copiesUpperAndDetectsBash() {
    val tempRoot = Files.createTempDirectory("kernelia_branch_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()
      val devClone = repo.cloneBase("dev")
      repo.writeFile(devClone, "/etc/hostname", "dev-host\n")
      repo.deleteEntry(devClone, "/root/bienvenida.txt")

      val bashUpper = File(devClone.upperPath!!, "bin/bash").apply {
        parentFile?.mkdirs()
        writeBytes(Arm64ElfBuilder.buildHelloWorldElf())
      }
      assertTrue(bashUpper.exists())
      assertTrue(repo.hasBashInstalled(devClone))
      assertEquals(bashUpper.absolutePath, repo.preferredShellExecutable(devClone, preferBash = true))

      val branched = repo.cloneFromCartridge(devClone, "branch")
      val branchedHostname = repo.readMergedFile(branched, "/etc/hostname") as VirtualReadResult.Text
      assertEquals("dev-host\n", branchedHostname.content)
      assertTrue(repo.readMergedFile(branched, "/root/bienvenida.txt") is VirtualReadResult.BinaryOrError)
      assertTrue(repo.hasBashInstalled(branched))

      // Mutating branch must not mutate devClone
      repo.writeFile(branched, "/etc/hostname", "branch-host\n")
      val devAfter = repo.readMergedFile(devClone, "/etc/hostname") as VirtualReadResult.Text
      assertEquals("dev-host\n", devAfter.content)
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
  fun vt100Emulator_supportsAltScreenAndStableScrollbackRevision() {
    val vt = Vt100Emulator(initialCols = 20, initialRows = 4)
    vt.feedText("line1\r\nline2\r\nline3\r\nline4\r\n")
    val snapBeforeTyping = vt.snapshot()
    assertEquals(1, snapBeforeTyping.scrollbackCount)
    val sbRevBefore = snapBeforeTyping.scrollbackRevision

    // Typing on current line should NOT increment scrollbackRevision
    vt.feedText("ls -la")
    val snapWhileTyping = vt.snapshot()
    assertEquals(sbRevBefore, snapWhileTyping.scrollbackRevision)

    // Enter alternate screen (?1049h) as nano/top do
    vt.feedText("\u001b[?1049h\u001b[2J\u001b[1;1HNANO_TUI")
    val altSnap = vt.snapshot()
    assertTrue(altSnap.isAltScreen)
    assertEquals(0, altSnap.scrollbackCount)
    assertEquals("NANO_TUI", altSnap.toPlainText())

    // Exit alternate screen (?1049l) restores original prompt and scrollback
    vt.feedText("\u001b[?1049l")
    val restored = vt.snapshot()
    assertFalse(restored.isAltScreen)
    assertEquals(1, restored.scrollbackCount)
    assertTrue(restored.toPlainText().contains("ls -la"))
  }

  @Test
  fun vt100Emulator_supports256ColorsRgbUnderlineScrollAndTuiModes() {
    val vt = Vt100Emulator(initialCols = 20, initialRows = 4)

    // 256-color fg (196) + bg (236) + underline (SGR 4 -> SGR 24)
    vt.feedText("\u001b[38;5;196;48;5;236;4mX\u001b[24mY")
    // RGB truecolor fg (255, 0, 0) maps to xterm-256 red (196)
    vt.feedText("\u001b[38;2;255;0;0mR\u001b[0m")

    val colorSnap = vt.snapshot()
    val row0 = colorSnap.visibleLines[0]
    assertEquals('X', row0[0].ch)
    assertEquals(196, row0[0].fgColorIndex)
    assertEquals(236, row0[0].bgColorIndex)
    assertTrue(row0[0].underline)

    assertEquals('Y', row0[1].ch)
    assertFalse(row0[1].underline)

    assertEquals('R', row0[2].ch)
    assertEquals(196, row0[2].fgColorIndex)

    // Cursor visibility (?25l / ?25h) & DECCKM application cursor keys (?1h / ?1l)
    vt.feedText("\u001b[?25l\u001b[?1h")
    val tuiSnap = vt.snapshot()
    assertFalse(tuiSnap.cursorVisible)
    assertTrue(tuiSnap.applicationCursorKeys)

    vt.feedText("\u001b[?25h\u001b[?1l")
    val normalSnap = vt.snapshot()
    assertTrue(normalSnap.cursorVisible)
    assertFalse(normalSnap.applicationCursorKeys)

    // Scroll Up (CSI S) and Scroll Down (CSI T)
    vt.feedText("\u001b[2J\u001b[1;1HL0\r\nL1\r\nL2\r\nL3")
    vt.feedText("\u001b[1S")
    val afterScrollUp = vt.snapshot()
    assertEquals(
      listOf("L1", "L2", "L3", ""),
      afterScrollUp.visibleLines.map { row -> row.joinToString("") { it.ch.toString() }.trimEnd() },
    )
    assertEquals(1, afterScrollUp.scrollbackCount)

    vt.feedText("\u001b[1T")
    val afterScrollDown = vt.snapshot()
    assertEquals(
      listOf("", "L1", "L2", "L3"),
      afterScrollDown.visibleLines.map { row -> row.joinToString("") { it.ch.toString() }.trimEnd() },
    )
  }

  @Test
  fun terminalRenderer_renders256ColorsUnderlineHiddenCursorAndHardwareKeys() {
    // 1. xterm-256 palette mapping
    assertNotNull(xterm256Color(0))
    assertEquals(Color(0xFF000000), xterm256Color(16))
    assertEquals(Color(0xFFFF0000), xterm256Color(196))
    assertEquals(Color(0xFFFFFFFF), xterm256Color(231))
    assertEquals(Color(8, 8, 8), xterm256Color(232))
    assertEquals(Color(238, 238, 238), xterm256Color(255))
    assertNull(xterm256Color(-1))
    assertNull(xterm256Color(256))

    // 2. Render underline & hidden cursor
    val vt = Vt100Emulator(initialCols = 12, initialRows = 4)
    vt.feedText("\u001b[38;5;196;4mhi\u001b[0m\u001b[?25l")
    val snap = vt.snapshot()
    val rendered = renderVisibleText(snap)
    assertTrue(rendered.text.startsWith("hi"))
    assertTrue(rendered.spanStyles.any { it.item.textDecoration == TextDecoration.Underline })
    // Cursor is hidden, so only 1 span ("hi") should exist (no trailing cursor space span)
    assertEquals(1, rendered.spanStyles.size)

    // 3. Hardware keys: normal vs DECCKM application cursor mode + Page/Home/End/Delete
    val sent = mutableListOf<String>()
    fun dispatch(keyCode: Int, appCursor: Boolean) {
      val handled = handleTerminalHardwareKey(
        event = ComposeKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, keyCode)),
        applicationCursorKeys = appCursor,
        onSend = { sent.add(it) },
        onPaste = {},
      )
      assertTrue(handled)
    }

    dispatch(AndroidKeyEvent.KEYCODE_DPAD_UP, appCursor = false)
    dispatch(AndroidKeyEvent.KEYCODE_DPAD_UP, appCursor = true)
    dispatch(AndroidKeyEvent.KEYCODE_MOVE_HOME, appCursor = false)
    dispatch(AndroidKeyEvent.KEYCODE_MOVE_HOME, appCursor = true)
    dispatch(AndroidKeyEvent.KEYCODE_MOVE_END, appCursor = true)
    dispatch(AndroidKeyEvent.KEYCODE_FORWARD_DEL, appCursor = false)
    dispatch(AndroidKeyEvent.KEYCODE_PAGE_UP, appCursor = false)
    dispatch(AndroidKeyEvent.KEYCODE_PAGE_DOWN, appCursor = false)

    assertEquals(
      listOf(
        "\u001b[A",
        "\u001bOA",
        "\u001b[H",
        "\u001bOH",
        "\u001bOF",
        "\u001b[3~",
        "\u001b[5~",
        "\u001b[6~",
      ),
      sent,
    )
  }

  @Test
  fun alpinePackageParser_tracksBaseAndClonePackages() {
    val tempRoot = Files.createTempDirectory("kernelia_pkg_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()
      val baseDb = """
        P:busybox
        V:1.37.0-r12
        o:busybox
        L:GPL-2.0-only
        U:https://busybox.net/
        D:so:libc.musl-aarch64.so.1
        T:Size optimized toolbox of many common UNIX utilities
        I:942080

      """.trimIndent() + "\n"
      val base = repo.listCartridges().first()
      repo.writeFile(base, "/lib/apk/db/installed", baseDb)
      repo.writeFile(base, "/etc/apk/world", "alpine-baselayout\nbusybox\n")

      val clone = repo.cloneBase("pkg-clon")
      val cloneDb = baseDb + """
        P:nano
        V:8.2-r0
        o:nano
        L:GPL-3.0-or-later
        U:https://www.nano-editor.org/
        D:ncurses-terminfo-base so:libc.musl-aarch64.so.1
        T:Enhanced clone of the Pico text editor
        I:286720

      """.trimIndent() + "\n"
      repo.writeFile(clone, "/lib/apk/db/installed", cloneDb)
      repo.writeFile(clone, "/etc/apk/world", "alpine-baselayout\nbusybox\nnano>=8.0\n")

      val clonePkgs = repo.listInstalledPackages(clone)
      assertEquals(2, clonePkgs.size)
      val nano = clonePkgs.first { it.name == "nano" }
      val busybox = clonePkgs.first { it.name == "busybox" }
      assertTrue(nano.addedInClone)
      assertFalse(busybox.addedInClone)
      assertEquals("8.2-r0", nano.version)
      assertEquals("GPL-3.0-or-later", nano.license)
      assertEquals("https://www.nano-editor.org/", nano.url)
      assertEquals(listOf("ncurses-terminfo-base", "so:libc.musl-aarch64.so.1"), nano.dependencies)
      assertTrue(nano.isExplicit)
      assertTrue(busybox.isExplicit)
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun alpinePackageParser_togglesCommunityTestingMirrorsAndReadsApkIndex() {
    val tempRoot = Files.createTempDirectory("kernelia_repo_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      val base = repo.ensureBaseAssembled()
      val initialRepos = """
        https://dl-cdn.alpinelinux.org/alpine/v3.21/main
        #https://dl-cdn.alpinelinux.org/alpine/v3.21/community
      """.trimIndent() + "\n"
      repo.saveApkRepositories(base, initialRepos)
      assertFalse(com.example.cartridge.AlpinePackageParser.isCommunityRepoEnabled(repo.readApkRepositories(base)))

      val clone = repo.cloneBase("repo-clon")
      val enabled = com.example.cartridge.AlpinePackageParser.toggleCommunityRepo(
        repo.readApkRepositories(clone),
        enable = true,
      )
      val withTesting = com.example.cartridge.AlpinePackageParser.toggleEdgeTestingRepo(enabled, enable = true)
      val switchedMirror = com.example.cartridge.AlpinePackageParser.setApkMirror(
        withTesting,
        "https://mirrors.edge.kernel.org/alpine",
      )
      repo.saveApkRepositories(clone, switchedMirror)

      val cloneRepos = repo.readApkRepositories(clone)
      assertTrue(com.example.cartridge.AlpinePackageParser.isCommunityRepoEnabled(cloneRepos))
      assertTrue(com.example.cartridge.AlpinePackageParser.isEdgeTestingRepoEnabled(cloneRepos))
      assertEquals("mirrors.edge.kernel.org", com.example.cartridge.AlpinePackageParser.currentMirrorHost(cloneRepos))
      assertFalse(com.example.cartridge.AlpinePackageParser.isCommunityRepoEnabled(repo.readApkRepositories(base)))

      // Seed compressed APKINDEX.*.tar.gz in clone's /var/cache/apk and verify catalog parsing + cache clear
      val indexText = """
        P:ripgrep
        V:14.1.1-r0
        o:ripgrep
        L:MIT
        T:Line-oriented search tool that recursively searches your current directory
        I:1843200

        P:jq
        V:1.7.1-r0
        o:jq
        L:MIT
        T:Lightweight command-line JSON processor
        I:311296

      """.trimIndent() + "\n"
      repo.writeBytes(clone, "/var/cache/apk/APKINDEX.abc123.tar.gz", buildApkIndexTarGz(indexText))
      val catalog = repo.listCachedCatalogPackages(clone)
      assertEquals(listOf("jq", "ripgrep"), catalog.map { it.name })
      assertEquals("14.1.1-r0", catalog.first { it.name == "ripgrep" }.version)

      val removed = repo.clearApkCache(clone)
      assertEquals(1, removed)
      assertTrue(repo.listCachedCatalogPackages(clone).isEmpty())
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun packageRepository_supportsAptAndPacmanEcosystemsInCustomRootfs() {
    val tempRoot = Files.createTempDirectory("kernelia_multi_distro_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      val base = repo.ensureBaseAssembled()

      // Debian / Ubuntu dpkg/apt clone
      val debClone = repo.cloneBase("debian-arm64")
      repo.writeFile(
        debClone,
        "/etc/apt/sources.list",
        "deb http://ports.ubuntu.com/ubuntu-ports noble main universe\n",
      )
      repo.writeFile(
        debClone,
        "/var/lib/dpkg/status",
        """
          Package: curl
          Status: install ok installed
          Installed-Size: 420
          Version: 8.5.0-2ubuntu10
          Depends: libc6, libcurl4t64
          Homepage: https://curl.se/
          Description: command line tool for transferring data with URL syntax

          Package: removed-pkg
          Status: deinstall ok config-files
          Version: 1.0

        """.trimIndent(),
      )
      assertEquals(com.example.cartridge.PackageEcosystem.APT, repo.detectPackageEcosystem(debClone))
      val debPkgs = repo.listInstalledPackages(debClone)
      assertEquals(1, debPkgs.size)
      assertEquals("curl", debPkgs.first().name)
      assertEquals(420L * 1024L, debPkgs.first().installedSizeBytes)
      assertTrue(debPkgs.first().addedInClone)

      // Arch Linux pacman clone
      val archClone = repo.cloneBase("arch-arm64")
      repo.writeFile(archClone, "/etc/pacman.d/mirrorlist", "Server = http://mirror.archlinuxarm.org/aarch64/\$repo\n")
      repo.writeFile(
        archClone,
        "/var/lib/pacman/local/neovim-0.10.2-1/desc",
        """
          %NAME%
          neovim

          %VERSION%
          0.10.2-1

          %DESC%
          Fork of Vim aiming to improve user experience

          %URL%
          https://neovim.io

          %SIZE%
          25165824

          %LICENSE%
          Apache-2.0

          %REASON%
          0

          %DEPENDS%
          luajit
          libuv
        """.trimIndent(),
      )
      assertEquals(com.example.cartridge.PackageEcosystem.PACMAN, repo.detectPackageEcosystem(archClone))
      val archPkgs = repo.listInstalledPackages(archClone)
      assertEquals(1, archPkgs.size)
      assertEquals("neovim", archPkgs.first().name)
      assertEquals("0.10.2-1", archPkgs.first().version)
      assertTrue(archPkgs.first().isExplicit)
      assertEquals(com.example.cartridge.PackageEcosystem.NONE, repo.detectPackageEcosystem(base))
      repo.saveApkRepositories(base, "https://dl-cdn.alpinelinux.org/alpine/v3.21/main\n")
      assertEquals(com.example.cartridge.PackageEcosystem.APK, repo.detectPackageEcosystem(base))

      // LibcFlavor detection across musl / glibc / glibc+kpatch (Fase 7)
      assertEquals(com.example.cartridge.LibcFlavor.NONE, repo.detectLibcFlavor(base))
      repo.writeBytes(base, "/lib/ld-musl-aarch64.so.1", Arm64ElfBuilder.buildHelloWorldElf())
      assertEquals(com.example.cartridge.LibcFlavor.MUSL, repo.detectLibcFlavor(base))

      repo.writeBytes(debClone, "/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1", Arm64ElfBuilder.buildHelloWorldElf())
      assertEquals(com.example.cartridge.LibcFlavor.GLIBC, repo.detectLibcFlavor(debClone))

      repo.writeBytes(archClone, "/lib/ld-linux-aarch64.so.1", Arm64ElfBuilder.buildHelloWorldElf())
      repo.writeBytes(archClone, "/lib/libkpatch_glibc.so", Arm64ElfBuilder.buildHelloWorldElf())
      assertEquals(com.example.cartridge.LibcFlavor.GLIBC_PATCHED, repo.detectLibcFlavor(archClone))
      assertEquals(com.example.cartridge.LibcFlavor.MUSL, repo.detectLibcFlavor(base))
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun cartridgeFiles_detectsExecutableScriptWithoutFlaggingPlainTextOrElf() {
    val tempRoot = Files.createTempDirectory("kernelia_script_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()
      val clone = repo.cloneBase("script-clon")
      repo.writeFile(clone, "/root/run.sh", "#!/bin/sh\necho ok\n")
      repo.writeFile(clone, "/root/notes.txt", "just plain notes\n")
      val elfBytes = com.example.pty.Arm64ElfBuilder.buildHelloWorldElf()
      File(clone.upperPath!!, "root/bin_tool").apply {
        parentFile?.mkdirs()
        writeBytes(elfBytes)
      }

      val entries = repo.listMergedDir(clone, "/root").associateBy { it.name }
      val script = entries.getValue("run.sh")
      val notes = entries.getValue("notes.txt")
      val elf = entries.getValue("bin_tool")

      assertTrue(script.isExecutableScript)
      assertFalse(script.isExecutableElf)
      assertFalse(notes.isExecutableScript)
      assertFalse(notes.isExecutableElf)
      assertFalse(elf.isExecutableScript)
      assertTrue(elf.isExecutableElf)
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun cartridgeWriteBytes_marksScriptsAndElfsExecutableAndClearsWhiteout() {
    val tempRoot = Files.createTempDirectory("kernelia_writebytes_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()
      val clone = repo.cloneBase("import-clon")
      repo.writeFile(repo.listCartridges().first(), "/etc/sample.sh", "#!/bin/sh\necho base\n")
      val upperRoot = File(clone.upperPath!!)
      repo.deleteEntry(clone, "/etc/sample.sh")
      assertTrue(File(upperRoot, "etc/.wh.sample.sh").exists())

      repo.writeBytes(clone, "/etc/sample.sh", "#!/bin/sh\necho imported\n".toByteArray())
      val importedScript = File(upperRoot, "etc/sample.sh")
      assertTrue(importedScript.exists())
      assertTrue(importedScript.canExecute())
      assertFalse(File(upperRoot, "etc/.wh.sample.sh").exists())

      repo.writeBytes(clone, "/root/hello_bin", com.example.pty.Arm64ElfBuilder.buildHelloWorldElf())
      assertTrue(File(upperRoot, "root/hello_bin").canExecute())
    } finally {
      tempRoot.deleteRecursively()
    }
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

  @Test
  fun cartridgeBase_preparesApkDirsAndPreservesResolvConfOnExtract() {
    val tempRoot = Files.createTempDirectory("kernelia_apk_prep_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()
      val baseRootfs = repo.baseRootfsDir()
      assertTrue(File(baseRootfs, "etc/apk").isDirectory)
      assertTrue(File(baseRootfs, "var/cache/apk").isDirectory)
      assertTrue(File(baseRootfs, "etc/resolv.conf").readText().contains("8.8.8.8"))

      val tarGzBytes = buildMinimalTestTarGzWithResolv()
      AlpineRootfsInstaller.extractTarGz(
        inputStream = ByteArrayInputStream(tarGzBytes),
        destRoot = baseRootfs,
        preserveExisting = setOf("etc/resolv.conf", "etc/hosts"),
      )
      assertTrue(File(baseRootfs, "etc/resolv.conf").readText().contains("8.8.8.8"))
      assertTrue(File(baseRootfs, "etc/hosts").readText().contains("kernelia"))
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun cartridgeBase_provisionsPasswdGroupAndShellsWithoutOverwriting() {
    val tempRoot = Files.createTempDirectory("kernelia_passwd_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()
      val baseRootfs = repo.baseRootfsDir()
      val passwdFile = File(baseRootfs, "etc/passwd")
      val groupFile = File(baseRootfs, "etc/group")
      val shellsFile = File(baseRootfs, "etc/shells")

      assertTrue(passwdFile.readText().contains("root:x:0:0:root:/root:/bin/sh"))
      assertTrue(groupFile.readText().contains("root:x:0:"))
      assertTrue(shellsFile.readText().contains("/bin/sh"))

      // Custom / Alpine passwd should be preserved across ensureBaseAssembled()
      passwdFile.writeText("root:x:0:0:root:/root:/bin/ash\nalpine:x:1000:1000::/home/alpine:/bin/ash\n")
      repo.ensureBaseAssembled()
      assertTrue(passwdFile.readText().contains("alpine:x:1000:1000"))
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun cartridgeArchive_exportsAndImportsClonePreservingWhiteoutsAndSymlinks() {
    val tempRoot = Files.createTempDirectory("kernelia_archive_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()
      val sourceClone = repo.cloneBase("export-src")
      val upperRoot = File(sourceClone.upperPath!!)

      repo.writeFile(sourceClone, "/etc/hostname", "exported-host\n")
      repo.writeBytes(sourceClone, "/root/run.sh", "#!/bin/sh\necho ok\n".toByteArray())
      val longPath = "/opt/" + "nested_segment/".repeat(7) + "config.txt"
      assertTrue(longPath.length > 100)
      repo.writeFile(sourceClone, longPath, "pax-long-content\n")
      repo.deleteEntry(sourceClone, "/root/bienvenida.txt")

      val symPath = File(upperRoot, "root/latest_host").toPath()
      symPath.parent?.toFile()?.mkdirs()
      Files.createSymbolicLink(symPath, java.nio.file.Paths.get("/etc/hostname"))

      // Internal VFS /proc cache file must never leak into COW stats or tar.gz backups
      File(upperRoot, "proc").mkdirs()
      File(upperRoot, "proc/.kexec_stat").writeText("cpu 100\n")
      assertFalse(repo.listUpperChanges(sourceClone).any { it.virtualPath.contains(".kexec_") })

      val archiveOut = ByteArrayOutputStream()
      val exportStats = CartridgeArchive.exportLayerTarGz(upperRoot, archiveOut)
      assertTrue(exportStats.filesWritten >= 3)
      assertTrue(exportStats.symlinksWritten == 1)

      val imported = CartridgeArchive.importCloneFromTarGz(
        repository = repo,
        rawName = "restored-clone",
        inputStream = ByteArrayInputStream(archiveOut.toByteArray()),
      )
      assertFalse(imported.cartridge.isBase)
      val importedUpper = File(imported.cartridge.upperPath!!)

      val hostRes = repo.readMergedFile(imported.cartridge, "/etc/hostname") as VirtualReadResult.Text
      assertEquals("exported-host\n", hostRes.content)
      assertTrue(File(importedUpper, "root/run.sh").canExecute())
      val longRes = repo.readMergedFile(imported.cartridge, longPath) as VirtualReadResult.Text
      assertEquals("pax-long-content\n", longRes.content)
      assertTrue(repo.readMergedFile(imported.cartridge, "/root/bienvenida.txt") is VirtualReadResult.BinaryOrError)
      assertEquals("hostname", File(importedUpper, "root/latest_host").let {
        Files.readSymbolicLink(it.toPath()).toString().substringAfterLast('/')
      })
      assertFalse(File(importedUpper, "proc/.kexec_stat").exists())
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  private fun buildMinimalTestTarGzWithResolv(): ByteArray {
    val tarOut = ByteArrayOutputStream()
    val content = "# empty\n".toByteArray()
    tarOut.write(createTarHeader(name = "etc/resolv.conf", mode = 420, size = content.size.toLong(), typeFlag = '0'))
    tarOut.write(content)
    val pad = (512 - (content.size % 512)) % 512
    if (pad > 0) tarOut.write(ByteArray(pad))
    tarOut.write(ByteArray(1024))
    val gzOut = ByteArrayOutputStream()
    GZIPOutputStream(gzOut).use { it.write(tarOut.toByteArray()) }
    return gzOut.toByteArray()
  }

  private fun buildApkIndexTarGz(indexText: String): ByteArray {
    val tarOut = ByteArrayOutputStream()
    val descBytes = "v3.21.0\n".toByteArray()
    tarOut.write(createTarHeader(name = "DESCRIPTION", mode = 420, size = descBytes.size.toLong(), typeFlag = '0'))
    tarOut.write(descBytes)
    val descPad = (512 - (descBytes.size % 512)) % 512
    if (descPad > 0) tarOut.write(ByteArray(descPad))

    val content = indexText.toByteArray()
    tarOut.write(createTarHeader(name = "APKINDEX", mode = 420, size = content.size.toLong(), typeFlag = '0'))
    tarOut.write(content)
    val pad = (512 - (content.size % 512)) % 512
    if (pad > 0) tarOut.write(ByteArray(pad))
    tarOut.write(ByteArray(1024))
    val gzOut = ByteArrayOutputStream()
    GZIPOutputStream(gzOut).use { it.write(tarOut.toByteArray()) }
    return gzOut.toByteArray()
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
