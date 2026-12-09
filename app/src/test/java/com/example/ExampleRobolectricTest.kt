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

    // Alpine card and Base cartridge are shown
    composeTestRule.onNodeWithTag("install_alpine_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("cartridges_list")
      .performScrollToNode(hasTestTag("cartridge_card_base-0.1.0"))
    composeTestRule.onNodeWithTag("cartridge_card_base-0.1.0").assertIsDisplayed()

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

    assertTrue(fakeLauncher.launchedCount >= 1)
    assertTrue(fakeLauncher.writtenPayloads.any { it.contains("echo ok") })
    tempRoot.deleteRecursively()
  }
}

private class FakeShellLauncher : ShellLauncher {
  var launchedCount = 0
  val writtenPayloads = CopyOnWriteArrayList<String>()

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
    queue.offer("kernelia:/root$ ".toByteArray())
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
