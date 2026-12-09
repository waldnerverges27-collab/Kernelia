package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.cartridge.CartridgeRepository
import com.example.pty.LaunchReport
import com.example.pty.PtySession
import com.example.pty.ShellEngineMode
import com.example.pty.ShellLaunchOutcome
import com.example.pty.ShellLauncher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @get:Rule
  val composeTestRule = createComposeRule()

  @Test
  fun appName_matchesKernelia() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("Kernelia", context.getString(R.string.app_name))
  }

  @Test
  fun cuj_cloneCartridge_openFiles_and_viewDiagnostics() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val tempRoot = File(app.filesDir, "robolectric_test_${System.nanoTime()}").apply { mkdirs() }
    val repo = CartridgeRepository(baseDir = tempRoot)
    val fakeLauncher = FakeShellLauncher()
    val vm = KerneliaViewModel(app, repository = repo, launcher = fakeLauncher)

    composeTestRule.setContent {
      KerneliaApp(viewModel = vm)
    }
    composeTestRule.waitForIdle()

    // Alpine card, Import button, Export button, and Base cartridge are shown
    composeTestRule.onNodeWithTag("install_alpine_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("cartridges_list")
      .performScrollToNode(hasTestTag("import_cartridge_button"))
    composeTestRule.onNodeWithTag("import_cartridge_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("cartridges_list")
      .performScrollToNode(hasTestTag("cartridge_card_base-0.1.0"))
    composeTestRule.onNodeWithTag("cartridge_card_base-0.1.0").assertIsDisplayed()
    composeTestRule.onNodeWithTag("export_cartridge_base-0.1.0").assertIsDisplayed()

    // Clone a new COW cartridge via UI
    composeTestRule.onNodeWithTag("clone_cartridge_fab").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("clone_name_input").performTextReplacement("laboratorio")
    composeTestRule.onNodeWithTag("confirm_clone_button").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("cartridges_list")
      .performScrollToNode(hasTestTag("cartridge_card_laboratorio"))
    composeTestRule.onNodeWithTag("cartridge_card_laboratorio").assertIsDisplayed()
    composeTestRule.onNodeWithTag("inspect_cow_laboratorio").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.cowChanges.isOpen
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("close_cow_changes_button").performClick()
    composeTestRule.waitForIdle()

    // Navigate to Files tab
    composeTestRule.onNodeWithTag("nav_archivos").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("files_create_fab").assertIsDisplayed()
    composeTestRule.onNodeWithTag("files_import_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("files_list")
      .performScrollToNode(hasTestTag("file_row_etc"))
    composeTestRule.onNodeWithTag("file_row_etc").assertIsDisplayed()
    composeTestRule.onNodeWithTag("files_quick_path_/etc").performClick()
    composeTestRule.waitForIdle()
    assertEquals("/etc", vm.uiState.value.files.currentDir)

    // Navigate to Diagnostics tab
    composeTestRule.onNodeWithTag("nav_diagnostico").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("diag_device_card").assertIsDisplayed()
    composeTestRule.onNodeWithTag("copy_report_button").assertIsDisplayed()

    // Navigate to Terminal tab and start fake PTY session
    composeTestRule.onNodeWithTag("nav_terminal").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("terminal_tab_tab-1").assertIsDisplayed()
    composeTestRule.onNodeWithTag("terminal_restart_button").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.terminal.isRunning
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("terminal_viewport").assertIsDisplayed()
    composeTestRule.onNodeWithTag("terminal_direct_input").performTextInput("echo ok\n")
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      fakeLauncher.writtenPayloads.any { it.contains("echo ok") }
    }
    composeTestRule.onNodeWithTag("terminal_copy_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("terminal_paste_button").performClick()
    composeTestRule.waitForIdle()
    val initialFont = vm.uiState.value.terminal.fontSizeSp
    composeTestRule.onNodeWithTag("terminal_zoom_in_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(initialFont + 1, vm.uiState.value.terminal.fontSizeSp)
    composeTestRule.onNodeWithTag("terminal_zoom_out_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(initialFont, vm.uiState.value.terminal.fontSizeSp)
    composeTestRule.onNodeWithTag("terminal_home_key").performScrollTo().performClick()
    composeTestRule.onNodeWithTag("terminal_pgup_key").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      fakeLauncher.writtenPayloads.contains("\u001b[H") &&
        fakeLauncher.writtenPayloads.contains("\u001b[5~")
    }
    composeTestRule.onNodeWithTag("terminal_packages_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("close_packages_button").performClick()
    composeTestRule.waitForIdle()

    // Multi-session concurrent terminal tabs: open tab-2, send command, verify isolated buffers, close tab-2
    composeTestRule.onNodeWithTag("terminal_new_tab_button").performScrollTo().performClick()
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.terminal.activeSessionId == "tab-2" && vm.uiState.value.terminal.isRunning
    }
    composeTestRule.waitForIdle()
    assertEquals(2, vm.uiState.value.terminal.sessions.size)
    composeTestRule.onNodeWithTag("terminal_direct_input").performTextInput("tab2_only\n")
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.terminal.snapshot.toPlainText().contains("tab2_only")
    }
    composeTestRule.onNodeWithTag("terminal_tab_tab-1").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals("tab-1", vm.uiState.value.terminal.activeSessionId)
    assertTrue(!vm.uiState.value.terminal.snapshot.toPlainText().contains("tab2_only"))
    composeTestRule.onNodeWithTag("terminal_tab_tab-2").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals("tab-2", vm.uiState.value.terminal.activeSessionId)
    composeTestRule.onNodeWithTag("terminal_close_tab_tab-2").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    assertEquals(1, vm.uiState.value.terminal.sessions.size)
    assertEquals("tab-1", vm.uiState.value.terminal.activeSessionId)

    assertTrue(fakeLauncher.launchedCount >= 2)
    assertTrue(fakeLauncher.writtenPayloads.any { it.contains("echo ok") })
    tempRoot.deleteRecursively()
  }

  @Test
  fun cuj_packagesCenter_tabsCatalogAndRepos() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val tempRoot = File(app.filesDir, "robolectric_pkg_${System.nanoTime()}").apply { mkdirs() }
    val repo = CartridgeRepository(baseDir = tempRoot)
    val base = repo.ensureBaseAssembled()
    repo.writeFile(
      base,
      "/etc/apk/repositories",
      "https://dl-cdn.alpinelinux.org/alpine/v3.21/main\n#https://dl-cdn.alpinelinux.org/alpine/v3.21/community\n",
    )
    repo.writeFile(
      base,
      "/lib/apk/db/installed",
      "P:busybox\nV:1.37.0-r12\nT:Toolbox CLI\nI:942080\n\n",
    )
    val clone = repo.cloneBase("pkg-lab")
    repo.writeFile(
      clone,
      "/lib/apk/db/installed",
      "P:busybox\nV:1.37.0-r12\nT:Toolbox CLI\nI:942080\n\nP:git\nV:2.47.2-r0\no:git\nL:GPL-2.0\nT:Version control\nI:4194304\n\n",
    )
    repo.writeFile(clone, "/etc/apk/world", "busybox\ngit\n")

    val fakeLauncher = FakeShellLauncher()
    val vm = KerneliaViewModel(app, repository = repo, launcher = fakeLauncher)

    composeTestRule.setContent {
      KerneliaApp(viewModel = vm)
    }
    composeTestRule.waitForIdle()

    // Open Packages center for cloned cartridge
    composeTestRule.onNodeWithTag("cartridges_list")
      .performScrollToNode(hasTestTag("open_packages_pkg-lab"))
    composeTestRule.onNodeWithTag("open_packages_pkg-lab").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.packages.installedPackages.size == 2
    }
    composeTestRule.waitForIdle()

    // Installed tab: filter + expand package details
    composeTestRule.onNodeWithTag("apk_filter_input").performTextReplacement("git")
    composeTestRule.onNodeWithTag("apk_installed_list")
      .performScrollToNode(hasTestTag("apk_pkg_git"))
    composeTestRule.onNodeWithTag("apk_pkg_git").assertIsDisplayed().performClick()
    composeTestRule.onNodeWithTag("apk_installed_list")
      .performScrollToNode(hasTestTag("apk_reinstall_git"))
    composeTestRule.onNodeWithTag("apk_reinstall_git").assertIsDisplayed()

    // Catalog tab: inspect package input, bundles, and install button
    composeTestRule.onNodeWithTag("packages_tab_catalog").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("apk_package_input").performTextReplacement("nano")
    composeTestRule.onNodeWithTag("apk_install_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("apk_bundle_esenciales").assertIsDisplayed()

    // Repositories tab: toggle community repo and verify isolated persistence in clone
    composeTestRule.onNodeWithTag("packages_tab_repos").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("apk_community_chip").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.packages.communityRepoEnabled
    }
    assertTrue(vm.uiState.value.packages.communityRepoEnabled)
    composeTestRule.onNodeWithTag("apk_update_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("apk_upgrade_button").assertIsDisplayed()

    composeTestRule.onNodeWithTag("close_packages_button").performClick()
    composeTestRule.waitForIdle()
    tempRoot.deleteRecursively()
  }

  @Test
  fun cuj_terminalThemes_and_visualPackageInstallerOverlay() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val tempRoot = File(app.filesDir, "robolectric_pkg_overlay_${System.nanoTime()}").apply { mkdirs() }
    val repo = CartridgeRepository(baseDir = tempRoot)
    val base = repo.ensureBaseAssembled()
    repo.writeFile(base, "/etc/apk/repositories", "https://dl-cdn.alpinelinux.org/alpine/v3.21/main\n")
    repo.writeFile(base, "/lib/apk/db/installed", "P:busybox\nV:1.37.0-r12\nT:Toolbox CLI\nI:942080\n\n")

    val fakeLauncher = FakeShellLauncher()
    val vm = KerneliaViewModel(app, repository = repo, launcher = fakeLauncher)

    composeTestRule.setContent {
      KerneliaApp(viewModel = vm)
    }
    composeTestRule.waitForIdle()

    // Navigate to Terminal and switch color theme
    composeTestRule.onNodeWithTag("nav_terminal").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("terminal_theme_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("terminal_theme_catppuccin").performClick()
    composeTestRule.waitForIdle()
    assertEquals(com.example.terminal.TerminalColorTheme.CATPPUCCIN, vm.uiState.value.terminal.theme)

    // Launch managed package operation via PackagesDialog and verify real-time Compose progress card
    composeTestRule.onNodeWithTag("terminal_packages_button").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.packages.isOpen
    }
    composeTestRule.onNodeWithTag("packages_tab_catalog").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("apk_package_input").performTextReplacement("nano")
    composeTestRule.onNodeWithTag("apk_install_button").performClick()

    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.terminal.packageTask != null && fakeLauncher.hasActiveQueue()
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("package_progress_overlay").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pkg_linear_progress").performScrollTo().assertIsDisplayed()

    // Simulate real package manager output chunk reaching completion
    fakeLauncher.emitOutput(
      "(1/2) Installing ncurses-libs (6.5-r0)\r\n" +
        "(2/2) Installing nano (8.3-r0)\r\n" +
        "__KERNELIA_PKG_DONE:0__\r\n"
    )
    composeTestRule.waitUntil(timeoutMillis = 3000) {
      ShadowLooper.idleMainLooper()
      vm.uiState.value.terminal.packageTask?.status == com.example.terminal.PackageTaskStatus.SUCCEEDED
    }
    composeTestRule.waitForIdle()

    // Technical install output must NOT pollute the main interactive terminal buffer
    val terminalText = vm.uiState.value.terminal.snapshot.toPlainText()
    assertTrue(!terminalText.contains("Installing ncurses-libs"))
    assertTrue(!terminalText.contains("__KERNELIA_PKG_DONE"))

    // Opening technical log must present a separate Compose dialog card
    composeTestRule.onNodeWithTag("pkg_toggle_raw_log_button").performScrollTo().performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("pkg_technical_log_dialog").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pkg_technical_log_text").assertIsDisplayed()
    composeTestRule.onNodeWithTag("pkg_close_raw_log_button").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("pkg_done_button").performScrollTo().assertIsDisplayed().performClick()
    composeTestRule.waitForIdle()
    assertEquals(null, vm.uiState.value.terminal.packageTask)
    tempRoot.deleteRecursively()
  }
}

private class FakeShellLauncher : ShellLauncher {
  var launchedCount = 0
  val writtenPayloads = CopyOnWriteArrayList<String>()
  @Volatile
  private var activeQueue: LinkedBlockingQueue<ByteArray>? = null

  fun hasActiveQueue(): Boolean = activeQueue != null

  fun emitOutput(text: String) {
    activeQueue?.offer(text.toByteArray())
  }

  override fun launch(
    preferredExecutable: String,
    cwd: String,
    env: Map<String, String>,
    cols: Int,
    rows: Int,
    allowFallbackShell: Boolean,
    extraArgs: List<String>,
    asInteractiveShell: Boolean,
    virtualExePath: String?,
  ): ShellLaunchOutcome {
    launchedCount++
    val queue = LinkedBlockingQueue<ByteArray>()
    activeQueue = queue
    if (asInteractiveShell) {
      queue.offer("kernelia:/root$ ".toByteArray())
    }
    val session = object : PtySession {
      private var alive = true
      override val mode = ShellEngineMode.KPTY_SYSTEM_SH
      override val launchReport: LaunchReport? = null
      override val exePath = preferredExecutable
      override val isAlive: Boolean get() = alive

      override fun readChunk(maxBytes: Int): ByteArray? {
        while (alive) {
          val item = queue.poll(50, TimeUnit.MILLISECONDS)
          if (item != null) return item
        }
        return null
      }

      override fun writeBytes(data: ByteArray): Int {
        writtenPayloads.add(String(data))
        queue.offer(data)
        return data.size
      }

      override fun resize(cols: Int, rows: Int) {}

      override fun close() {
        alive = false
      }
    }
    return ShellLaunchOutcome.Connected(session = session, primaryAttemptReport = null)
  }
}
