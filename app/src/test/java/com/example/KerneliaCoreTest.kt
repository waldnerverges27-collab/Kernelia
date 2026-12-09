package com.example

import com.example.cartridge.AlpinePackageParser
import com.example.cartridge.AlpineRootfsInstaller
import com.example.cartridge.CartridgeArchive
import com.example.cartridge.CartridgeRepository
import com.example.cartridge.CowLayerOrigin
import com.example.cartridge.PackageEcosystem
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
import com.example.terminal.PackageProgressParser
import com.example.terminal.PackageTaskStatus
import com.example.terminal.PackageTaskUiState
import com.example.terminal.TerminalColorTheme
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
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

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

  @Test
  fun alpineInstaller_and_cartridgeArchive_supportTarXzArchives() {
    val tempRoot = Files.createTempDirectory("kernelia_tarxz_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()

      val tarXzBytes = buildMinimalTestTarXz()
      val imported = CartridgeArchive.importCloneFromArchive(
        repository = repo,
        rawName = "debian-xz",
        inputStream = ByteArrayInputStream(tarXzBytes),
      )

      val importedUpper = File(imported.cartridge.upperPath!!)
      val hello = File(importedUpper, "usr/bin/hello")
      assertTrue(hello.exists())
      assertEquals("xz-ok\n", hello.readText())
      assertTrue(hello.canExecute())

      val binLink = File(importedUpper, "bin")
      assertEquals("usr/bin", Files.readSymbolicLink(binLink.toPath()).toString())
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun cartridgeRepository_resolvesUsrMergeSymlinksAndDistroDefaults() {
    val tempRoot = Files.createTempDirectory("kernelia_usrmerge_test").toFile()
    val fakeNativeDir = Files.createTempDirectory("kernelia_nat_usrmerge").toFile()
    try {
      // Simulate packaged libbusybox.so so we confirm GLIBC/APT prefers distro's own bash/dash
      File(fakeNativeDir, "libbusybox.so").writeBytes(Arm64ElfBuilder.buildHelloWorldElf())

      val repo = CartridgeRepository(baseDir = tempRoot, nativeLibDir = fakeNativeDir.absolutePath)
      repo.ensureBaseAssembled()

      val debClone = repo.cloneBase("ubuntu-noble")
      val upperRoot = File(debClone.upperPath!!)

      // Usr-merge symlink: /bin -> usr/bin while bash ELF lives in upper/usr/bin/bash
      Files.createSymbolicLink(File(upperRoot, "bin").toPath(), java.nio.file.Paths.get("usr/bin"))
      repo.writeBytes(debClone, "/usr/bin/bash", Arm64ElfBuilder.buildHelloWorldElf())
      repo.writeBytes(debClone, "/lib/aarch64-linux-gnu/ld-linux-aarch64.so.1", Arm64ElfBuilder.buildHelloWorldElf())
      repo.writeFile(debClone, "/etc/apt/sources.list", "deb http://ports.ubuntu.com/ubuntu-ports noble main\n")
      repo.writeFile(
        debClone,
        "/etc/nsswitch.conf",
        "passwd: files systemd\nhosts: files resolve [!UNAVAIL=return] myhostname\n",
      )

      val resolvedBash = repo.resolvePhysicalFile(debClone, "/bin/bash")
      assertNotNull(resolvedBash)
      assertEquals(File(upperRoot, "usr/bin/bash").canonicalPath, resolvedBash!!.canonicalPath)
      assertTrue(repo.hasBashInstalled(debClone))

      val selectedShell = repo.preferredShellExecutable(debClone, preferBash = false)
      assertEquals(File(upperRoot, "usr/bin/bash").canonicalPath, selectedShell)
      assertEquals("/bin/bash", repo.preferredVirtualShellPath(debClone, preferBash = false))

      repo.ensureDistroCompatibilityFiles(debClone)
      val aptConf = repo.readMergedFile(debClone, "/etc/apt/apt.conf.d/99kernelia-rootless.conf") as VirtualReadResult.Text
      assertTrue(aptConf.content.contains("APT::Sandbox::User \"root\";"))

      val nssRes = repo.readMergedFile(debClone, "/etc/nsswitch.conf") as VirtualReadResult.Text
      assertTrue(nssRes.content.contains("hosts:          files dns"))

      val env = repo.buildEnvironment(debClone)
      assertEquals("C.UTF-8", env["LANG"])
      assertEquals("C.UTF-8", env["LC_ALL"])
      assertEquals("/tmp", env["TMPDIR"])
      assertTrue(File(upperRoot, "tmp").isDirectory)
    } finally {
      tempRoot.deleteRecursively()
      fakeNativeDir.deleteRecursively()
    }
  }

  @Test
  fun cartridgeArchive_isolatesImportedDistroRootfsAndRelocatesOnParentDelete() {
    val tempRoot = Files.createTempDirectory("kernelia_distro_cow_test").toFile()
    try {
      val repo = CartridgeRepository(baseDir = tempRoot)
      val base = repo.ensureBaseAssembled()
      // Seed Alpine markers in base-0.1.0 to ensure they NEVER leak into an imported Debian rootfs
      repo.writeFile(base, "/etc/alpine-release", "3.21.3\n")
      repo.saveApkRepositories(base, "https://dl-cdn.alpinelinux.org/alpine/v3.21/main\n")

      val imported = CartridgeArchive.importCloneFromArchive(
        repository = repo,
        rawName = "debian-bookworm",
        inputStream = ByteArrayInputStream(buildMinimalDebianRootfsTarXz()),
      ).cartridge

      assertEquals("distro-cow", imported.mode)
      assertTrue(imported.lowerPath != base.lowerPath)
      assertTrue(File(imported.lowerPath, "etc/debian_version").isFile)
      assertTrue(imported.upperChangesCount <= 2)
      assertTrue(repo.readMergedFile(imported, "/etc/alpine-release") is VirtualReadResult.BinaryOrError)
      assertTrue(repo.readMergedFile(imported, "/etc/apk/repositories") is VirtualReadResult.BinaryOrError)
      assertEquals(com.example.cartridge.PackageEcosystem.APT, repo.detectPackageEcosystem(imported))
      assertEquals(com.example.cartridge.LibcFlavor.GLIBC, repo.detectLibcFlavor(imported))

      // Branching from distro-cow must share the same Debian rootfs lowerPath
      val childClone = repo.cloneFromCartridge(imported, "debian-dev")
      assertEquals("distro-cow", childClone.mode)
      assertEquals(imported.lowerPath, childClone.lowerPath)
      assertTrue(repo.readMergedFile(childClone, "/etc/alpine-release") is VirtualReadResult.BinaryOrError)

      // Root opaque marker must also hide lower entries cleanly
      val testRootOpq = repo.cloneBase("root-opq")
      File(testRootOpq.upperPath!!, CartridgeRepository.OPAQUE_MARKER).createNewFile()
      assertTrue(repo.readMergedFile(testRootOpq, "/etc/hostname") is VirtualReadResult.BinaryOrError)

      // Deleting parent distro cartridge must safely relocate rootfs to dependent sibling
      repo.deleteClone(imported)
      val relocatedChild = repo.listCartridges().first { it.id == childClone.id }
      assertTrue(File(relocatedChild.lowerPath, "etc/debian_version").isFile)
      assertEquals(com.example.cartridge.PackageEcosystem.APT, repo.detectPackageEcosystem(relocatedChild))
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun packageCenter_supportsEcosystemBundlesCuratedAndCacheCleanup() {
    val tempRoot = Files.createTempDirectory("kernelia_eco_cache_test").toFile()
    try {
      val aptBundles = com.example.cartridge.AlpinePackageParser.quickBundlesFor(com.example.cartridge.PackageEcosystem.APT)
      val archBundles = com.example.cartridge.AlpinePackageParser.quickBundlesFor(com.example.cartridge.PackageEcosystem.PACMAN)
      assertTrue(aptBundles.flatMap { it.packages }.containsAll(listOf("build-essential", "python3-pip")))
      assertTrue(archBundles.flatMap { it.packages }.containsAll(listOf("base-devel", "python-pip")))
      assertFalse(com.example.cartridge.AlpinePackageParser.curatedPackagesFor(com.example.cartridge.PackageEcosystem.PACMAN).isEmpty())

      val repo = CartridgeRepository(baseDir = tempRoot)
      repo.ensureBaseAssembled()

      val debClone = repo.cloneBase("deb-cache")
      repo.writeFile(debClone, "/etc/debian_version", "12.9\n")
      repo.writeBytes(debClone, "/var/cache/apt/archives/nano_7.2_arm64.deb", byteArrayOf(1, 2, 3))
      assertEquals(1, repo.clearPackageCache(debClone))
      assertTrue(repo.listMergedDir(debClone, "/var/cache/apt/archives").isEmpty())

      val archClone = repo.cloneBase("arch-cache")
      repo.writeFile(archClone, "/etc/pacman.conf", "[options]\n")
      repo.writeBytes(archClone, "/var/cache/pacman/pkg/nano-8.0-1-aarch64.pkg.tar.zst", byteArrayOf(4, 5, 6))
      assertEquals(1, repo.clearPackageCache(archClone))
      assertTrue(repo.listMergedDir(archClone, "/var/cache/pacman/pkg").isEmpty())
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun extractTarArchive_handlesReadOnlyDirsPreOrderedUsrMergeAndDeferredHardlinks() {
    val tempRoot = Files.createTempDirectory("kernelia_tar_resilience_test").toFile()
    try {
      val tarOut = ByteArrayOutputStream()
      fun writeFileEntry(path: String, bytes: ByteArray, mode: Int = 420) {
        tarOut.write(createTarHeader(name = path, mode = mode, size = bytes.size.toLong(), typeFlag = '0'))
        tarOut.write(bytes)
        val pad = (512 - (bytes.size % 512)) % 512
        if (pad > 0) tarOut.write(ByteArray(pad))
      }

      // 1. Pre-ordered usr-merge symlink emitted before usr/bin exists, then file written via bin/tool
      tarOut.write(createTarHeader(name = "bin", mode = 511, size = 0, typeFlag = '2', linkName = "usr/bin"))
      writeFileEntry("bin/tool", "tool-via-symlink\n".toByteArray(), mode = 493)

      // 2. Read-only directory (0555 = 365 decimal) followed by child file
      tarOut.write(createTarHeader(name = "var/empty/", mode = 365, size = 0, typeFlag = '5'))
      writeFileEntry("var/empty/test.txt", "readonly-parent-ok\n".toByteArray(), mode = 292)

      // 3. Hardlink emitted before its regular target file
      tarOut.write(createTarHeader(name = "usr/bin/hardlinked_tool", mode = 493, size = 0, typeFlag = '1', linkName = "usr/bin/real_tool"))
      writeFileEntry("usr/bin/real_tool", "hardlink-payload\n".toByteArray(), mode = 493)

      tarOut.write(ByteArray(1024))

      val gzOut = ByteArrayOutputStream()
      GZIPOutputStream(gzOut).use { it.write(tarOut.toByteArray()) }

      val stats = AlpineRootfsInstaller.extractTarArchive(
        inputStream = ByteArrayInputStream(gzOut.toByteArray()),
        destRoot = tempRoot,
      )

      assertEquals(3, stats.filesExtracted)
      assertEquals(1, stats.symlinksCreated)
      assertEquals(1, stats.hardlinksCreated)
      assertEquals("tool-via-symlink\n", File(tempRoot, "usr/bin/tool").readText())
      assertEquals("readonly-parent-ok\n", File(tempRoot, "var/empty/test.txt").readText())
      assertEquals("hardlink-payload\n", File(tempRoot, "usr/bin/hardlinked_tool").readText())
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun deb822AptSourcesAndCachedCatalog_areResolvedCorrectly() {
    val tempRoot = Files.createTempDirectory("kernelia_deb822_test").toFile()
    try {
      val repo = CartridgeRepository(tempRoot)
      val clone = repo.cloneBase("ubuntu-deb822")
      repo.writeFile(
        clone,
        "/etc/os-release",
        "NAME=\"Ubuntu\"\nVERSION_ID=\"24.04\"\nPRETTY_NAME=\"Ubuntu 24.04.2 LTS\"\n",
      )
      repo.writeFile(
        clone,
        "/etc/apt/sources.list",
        "# Ubuntu sources have moved to /etc/apt/sources.list.d/ubuntu.sources\n",
      )
      val deb822 = """
        Types: deb
        URIs: http://ports.ubuntu.com/ubuntu-ports/
        Suites: noble noble-updates
        Components: main universe
      """.trimIndent() + "\n"
      repo.writeFile(clone, "/etc/apt/sources.list.d/ubuntu.sources", deb822)
      repo.writeFile(clone, "/var/lib/dpkg/status", "Package: bash\nStatus: install ok installed\nVersion: 5.2\n")
      repo.writeFile(
        clone,
        "/var/lib/apt/lists/ports.ubuntu.com_ubuntu-ports_dists_noble_main_binary-arm64_Packages",
        """
        Package: curl
        Version: 8.5.0-2ubuntu10
        Installed-Size: 420
        Section: web
        Description: command line tool for transferring data with URL syntax

        Package: git
        Version: 1:2.43.0-1ubuntu7
        Installed-Size: 18500
        Section: vcs
        Description: fast, scalable, distributed revision control system
        """.trimIndent() + "\n",
      )

      val refreshed = repo.listCartridges().first { it.id == clone.id }
      assertEquals("Ubuntu 24.04.2 LTS", refreshed.distroSummary)
      assertEquals(PackageEcosystem.APT, repo.detectPackageEcosystem(refreshed))
      assertEquals(
        "/etc/apt/sources.list.d/ubuntu.sources",
        repo.resolveActiveRepoConfigPath(refreshed, PackageEcosystem.APT),
      )
      assertTrue(repo.readRepoConfigText(refreshed, PackageEcosystem.APT).contains("ports.ubuntu.com"))

      repo.saveRepoConfigText(
        refreshed,
        PackageEcosystem.APT,
        deb822.replace("ports.ubuntu.com", "mirror.fsmg.org.nz"),
      )
      assertTrue(
        repo.readMergedFile(refreshed, "/etc/apt/sources.list.d/ubuntu.sources")
          .let { it as VirtualReadResult.Text }
          .content
          .contains("mirror.fsmg.org.nz"),
      )

      val catalog = repo.listCachedCatalogPackages(refreshed)
      assertEquals(2, catalog.size)
      assertEquals("curl", catalog[0].name)
      assertEquals("git", catalog[1].name)
      assertEquals(420L * 1024L, catalog[0].installedSizeBytes)
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun pacmanCompatAndMirrors_injectDisableSandboxAndUpdateMirrorlist() {
    val tempRoot = Files.createTempDirectory("kernelia_pacman_compat_test").toFile()
    try {
      val repo = CartridgeRepository(tempRoot)
      val clone = repo.cloneBase("arch-arm")
      repo.writeFile(
        clone,
        "/etc/os-release",
        "NAME=\"Arch Linux ARM\"\nPRETTY_NAME=\"Arch Linux ARM\"\nID=archarm\n",
      )
      repo.writeFile(
        clone,
        "/etc/pacman.conf",
        """
        [options]
        HoldPkg = pacman glibc
        Architecture = aarch64
        DownloadUser = alpm
        #DisableSandbox
        [core]
        Include = /etc/pacman.d/mirrorlist
        """.trimIndent() + "\n",
      )
      repo.writeFile(
        clone,
        "/etc/pacman.d/mirrorlist",
        "# Server = http://mirror.archlinuxarm.org/\$arch/\$repo\n",
      )

      val refreshed = repo.listCartridges().first { it.id == clone.id }
      assertEquals("Arch Linux ARM", refreshed.distroSummary)
      assertEquals(PackageEcosystem.PACMAN, repo.detectPackageEcosystem(refreshed))
      assertEquals(
        "/etc/pacman.d/mirrorlist",
        repo.resolveActiveRepoConfigPath(refreshed, PackageEcosystem.PACMAN),
      )

      repo.ensureDistroCompatibilityFiles(refreshed)
      val patchedConf = (repo.readMergedFile(refreshed, "/etc/pacman.conf") as VirtualReadResult.Text).content
      assertTrue(patchedConf.lines().any { it.trim() == "DisableSandbox" })
      assertTrue(patchedConf.lines().any { it.trim() == "#DownloadUser = alpm" })
      assertTrue(File(refreshed.upperPath!!, "dev/shm").isDirectory)
      assertTrue(File(refreshed.upperPath!!, "var/lib/pacman/sync").isDirectory)

      val updatedMirrorlist = AlpinePackageParser.setPacmanMirror(
        repo.readRepoConfigText(refreshed, PackageEcosystem.PACMAN),
        "http://eu.mirror.archlinuxarm.org",
      )
      repo.saveRepoConfigText(refreshed, PackageEcosystem.PACMAN, updatedMirrorlist)
      assertTrue(
        repo.readRepoConfigText(refreshed, PackageEcosystem.PACMAN)
          .startsWith("Server = http://eu.mirror.archlinuxarm.org/\$arch/\$repo"),
      )
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun packageProgressParser_tracksApkAptPacmanAndThemes() {
    var apkState = PackageTaskUiState(
      taskId = "t-apk",
      title = "Instalando nano",
      ecosystem = PackageEcosystem.APK,
      command = "apk add nano",
    )
    apkState = PackageProgressParser.consumeChunk(
      apkState,
      "\u001b[32mfetch https://dl-cdn.alpinelinux.org/alpine/v3.21/main/aarch64/APKINDEX.tar.gz\u001b[0m\r\n" +
        "(1/2) Installing ncurses-libs (6.5-r0)\r\n" +
        "(2/2) Installing nano (8.3-r0)\r\n" +
        "OK: 14 MiB in 18 packages\r\n" +
        "__KERNELIA_PKG_DONE:0__\r\n",
    )
    assertEquals(PackageTaskStatus.SUCCEEDED, apkState.status)
    assertEquals(1f, apkState.progress!!, 0.01f)
    assertEquals(2, apkState.currentStep)
    assertEquals(2, apkState.totalSteps)
    assertEquals(0, apkState.exitCode)
    assertTrue(apkState.milestones.any { it.label.contains("nano (8.3-r0)") })
    assertTrue(apkState.technicalLogLines.any { it.contains("OK: 14 MiB") })
    assertFalse(apkState.technicalLogLines.any { it.contains("__KERNELIA_PKG_DONE") })

    var aptState = PackageTaskUiState(
      taskId = "t-apt",
      title = "Instalando curl",
      ecosystem = PackageEcosystem.APT,
      command = "apt-get install -y curl",
    )
    aptState = PackageProgressParser.consumeChunk(
      aptState,
      "Get:1 http://deb.debian.org/debian bookworm/main arm64 curl 7.88.1\r\n" +
        "Unpacking curl (7.88.1)\r\n" +
        "Setting up curl (7.88.1)\r\n" +
        "Progress: [ 68%]\r",
    )
    assertEquals(PackageTaskStatus.RUNNING, aptState.status)
    assertEquals(0.68f, aptState.progress!!, 0.01f)
    assertEquals("curl (7.88.1)", aptState.currentPackage)

    val failedPacman = PackageProgressParser.consumeChunk(
      PackageTaskUiState(
        taskId = "t-pac",
        title = "Instalando git",
        ecosystem = PackageEcosystem.PACMAN,
        command = "pacman -S git",
      ),
      ":: Synchronizing package databases...\r\nerror: target not found: nope\r\n__KERNELIA_PKG_DONE:1__\r\n",
    )
    assertEquals(PackageTaskStatus.FAILED, failedPacman.status)
    assertEquals(1, failedPacman.exitCode)
    assertTrue(failedPacman.errorSummary!!.contains("target not found"))

    val emulator = Vt100Emulator(initialCols = 20, initialRows = 3)
    emulator.feedText("\u001b[32mOK\u001b[0m")
    val draculaRendered = renderVisibleText(emulator.snapshot(), theme = TerminalColorTheme.DRACULA)
    assertTrue(draculaRendered.spanStyles.any { it.item.color == TerminalColorTheme.DRACULA.ansiPalette[2] })
  }

  @Test
  fun vt100ClearSequences_clearEntireScrollbackAndScreen() {
    val emu = Vt100Emulator(initialCols = 30, initialRows = 4)
    repeat(10) { idx -> emu.feedText("linea_$idx\r\n") }
    assertTrue(emu.snapshot().scrollbackCount > 0)

    // BusyBox clear sequence: ESC[H ESC[J
    emu.feedText("\u001b[H\u001b[J")
    val afterBusyboxClear = emu.snapshot()
    assertEquals(0, afterBusyboxClear.scrollbackCount)
    assertTrue(afterBusyboxClear.scrollbackLines.isEmpty())
    assertEquals("", afterBusyboxClear.toPlainText())

    // Fill scrollback again and test ncurses/bash clear sequence: ESC[H ESC[2J ESC[3J
    repeat(10) { idx -> emu.feedText("otra_$idx\r\n") }
    assertTrue(emu.snapshot().scrollbackCount > 0)
    emu.feedText("\u001b[H\u001b[2J\u001b[3J")
    val afterAnsiClear = emu.snapshot()
    assertEquals(0, afterAnsiClear.scrollbackCount)
    assertTrue(afterAnsiClear.scrollbackLines.isEmpty())
    assertEquals("", afterAnsiClear.toPlainText())
  }

  @Test
  fun androidShellLauncher_buildKexecArgv_invokesShAppletForBusyboxDashC() {
    val kexec = "/data/app/lib/arm64/libkexec.so"
    val busyboxFile = File("/tmp/rootfs/bin/busybox")

    // Case 1: virtualExePath = /bin/busybox with -c command -> must pass /bin/sh as guest argv[0]
    val cmdWithVpath = com.example.pty.AndroidShellLauncher.buildKexecArgv(
      kexecExePath = kexec,
      resolvedExecutable = busyboxFile,
      extraArgs = listOf("-c", "apk update"),
      asInteractiveShell = false,
      virtualExePath = "/bin/busybox",
    ).toList()
    val dashDash1 = cmdWithVpath.indexOf("--")
    assertTrue(dashDash1 >= 0)
    assertEquals(listOf("/bin/sh", "-c", "apk update"), cmdWithVpath.drop(dashDash1 + 1))

    // Case 2: virtualExePath = null with -c command -> must still pass -- and /bin/sh before -c
    val cmdNoVpath = com.example.pty.AndroidShellLauncher.buildKexecArgv(
      kexecExePath = kexec,
      resolvedExecutable = busyboxFile,
      extraArgs = listOf("-c", "apk add nano"),
      asInteractiveShell = false,
      virtualExePath = null,
    ).toList()
    val dashDash2 = cmdNoVpath.indexOf("--")
    assertTrue(dashDash2 >= 0)
    assertEquals(listOf("/bin/sh", "-c", "apk add nano"), cmdNoVpath.drop(dashDash2 + 1))

    // Case 3: direct BusyBox inspection (--help) keeps /bin/busybox as argv[0]
    val cmdHelp = com.example.pty.AndroidShellLauncher.buildKexecArgv(
      kexecExePath = kexec,
      resolvedExecutable = busyboxFile,
      extraArgs = listOf("--help"),
      asInteractiveShell = false,
      virtualExePath = "/bin/busybox",
    ).toList()
    val dashDash3 = cmdHelp.indexOf("--")
    assertEquals(listOf("/bin/busybox", "--help"), cmdHelp.drop(dashDash3 + 1))

    // Case 4: bash uses /bin/bash as argv[0]
    val bashArgs = com.example.pty.AndroidShellLauncher.buildKexecArgv(
      kexecExePath = kexec,
      resolvedExecutable = File("/tmp/rootfs/bin/bash"),
      extraArgs = listOf("-c", "apt-get update"),
      asInteractiveShell = false,
      virtualExePath = "/bin/bash",
    ).toList()
    val dashDash4 = bashArgs.indexOf("--")
    assertEquals(listOf("/bin/bash", "-c", "apt-get update"), bashArgs.drop(dashDash4 + 1))
  }

  private fun buildMinimalDebianRootfsTarXz(): ByteArray {
    val tarOut = ByteArrayOutputStream()
    fun addDir(name: String) {
      tarOut.write(createTarHeader(name = name, mode = 493, size = 0, typeFlag = '5'))
    }
    fun addFile(name: String, bytes: ByteArray, mode: Int = 420) {
      tarOut.write(createTarHeader(name = name, mode = mode, size = bytes.size.toLong(), typeFlag = '0'))
      tarOut.write(bytes)
      val pad = (512 - (bytes.size % 512)) % 512
      if (pad > 0) tarOut.write(ByteArray(pad))
    }

    addDir("etc/")
    addDir("etc/apt/")
    addDir("var/")
    addDir("var/lib/")
    addDir("var/lib/dpkg/")
    addDir("lib/")
    addDir("lib/aarch64-linux-gnu/")
    addDir("usr/")
    addDir("usr/bin/")

    addFile("etc/os-release", "ID=debian\nPRETTY_NAME=\"Debian GNU/Linux 12\"\n".toByteArray())
    addFile("etc/debian_version", "12.9\n".toByteArray())
    addFile("etc/apt/sources.list", "deb http://deb.debian.org/debian bookworm main\n".toByteArray())
    addFile("var/lib/dpkg/status", "Package: bash\nStatus: install ok installed\nVersion: 5.2\n".toByteArray())
    addFile("lib/aarch64-linux-gnu/ld-linux-aarch64.so.1", Arm64ElfBuilder.buildHelloWorldElf(), mode = 493)
    addFile("usr/bin/bash", Arm64ElfBuilder.buildHelloWorldElf(), mode = 493)
    tarOut.write(createTarHeader(name = "bin", mode = 511, size = 0, typeFlag = '2', linkName = "usr/bin"))
    tarOut.write(ByteArray(1024))

    val xzOut = ByteArrayOutputStream()
    XZOutputStream(xzOut, LZMA2Options(LZMA2Options.PRESET_MIN)).use { it.write(tarOut.toByteArray()) }
    return xzOut.toByteArray()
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

  private fun buildMinimalTestTarXz(): ByteArray {
    val tarOut = ByteArrayOutputStream()
    tarOut.write(createTarHeader(name = "usr/", mode = 493, size = 0, typeFlag = '5'))
    tarOut.write(createTarHeader(name = "usr/bin/", mode = 493, size = 0, typeFlag = '5'))
    val content = "xz-ok\n".toByteArray()
    tarOut.write(createTarHeader(name = "usr/bin/hello", mode = 493, size = content.size.toLong(), typeFlag = '0'))
    tarOut.write(content)
    val pad = (512 - (content.size % 512)) % 512
    if (pad > 0) tarOut.write(ByteArray(pad))
    tarOut.write(
      createTarHeader(
        name = "bin",
        mode = 511,
        size = 0,
        typeFlag = '2',
        linkName = "usr/bin",
      )
    )
    tarOut.write(ByteArray(1024))

    val xzOut = ByteArrayOutputStream()
    XZOutputStream(xzOut, LZMA2Options(LZMA2Options.PRESET_MIN)).use { it.write(tarOut.toByteArray()) }
    return xzOut.toByteArray()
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
