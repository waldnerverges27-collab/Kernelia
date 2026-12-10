package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.screens.CartridgesScreen
import com.example.ui.screens.CowChangesDialog
import com.example.ui.screens.DiagnosticsScreen
import com.example.ui.screens.DisplayScreen
import com.example.ui.screens.FilesScreen
import com.example.ui.screens.PackagesDialog
import com.example.ui.screens.TerminalScreen
import com.example.ui.theme.KerneliaTheme

enum class KerneliaTab(
  val titleRes: Int,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val testTag: String,
) {
  CARTRIDGES(R.string.nav_cartuchos, Icons.Filled.Layers, Icons.Outlined.Layers, "nav_cartuchos"),
  TERMINAL(R.string.nav_terminal, Icons.Filled.Terminal, Icons.Outlined.Terminal, "nav_terminal"),
  DISPLAY(R.string.nav_display, Icons.Filled.DesktopWindows, Icons.Outlined.DesktopWindows, "nav_display"),
  FILES(R.string.nav_archivos, Icons.Filled.FolderOpen, Icons.Outlined.FolderOpen, "nav_archivos"),
  DIAGNOSTICS(R.string.nav_diagnostico, Icons.Filled.BugReport, Icons.Outlined.BugReport, "nav_diagnostico"),
}

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      KerneliaTheme {
        KerneliaApp()
      }
    }
  }
}

@Composable
fun KerneliaApp(
  viewModel: KerneliaViewModel = viewModel(),
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var currentTab by rememberSaveable { mutableStateOf(KerneliaTab.CARTRIDGES) }

  if (currentTab != KerneliaTab.CARTRIDGES) {
    BackHandler { currentTab = KerneliaTab.CARTRIDGES }
  }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val useRail = maxWidth >= 600.dp
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
    val imeVisible = imeBottomDp > 80.dp
    val hideBottomBarForIme = !useRail && imeVisible &&
      (currentTab == KerneliaTab.TERMINAL || currentTab == KerneliaTab.DISPLAY)

    Scaffold(
      containerColor = MaterialTheme.colorScheme.background,
      contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime),
      bottomBar = {
        if (!useRail && !hideBottomBarForIme) {
          NavigationBar {
            KerneliaTab.entries.forEach { tab ->
              val selected = currentTab == tab
              NavigationBarItem(
                selected = selected,
                onClick = {
                  currentTab = tab
                  if (tab == KerneliaTab.CARTRIDGES || tab == KerneliaTab.FILES) {
                    viewModel.refreshCartridges()
                  } else if (tab == KerneliaTab.DISPLAY) {
                    viewModel.refreshDisplayReadiness()
                  }
                },
                icon = {
                  Icon(
                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                    contentDescription = stringResource(tab.titleRes),
                  )
                },
                label = { Text(stringResource(tab.titleRes)) },
                modifier = Modifier.testTag(tab.testTag),
              )
            }
          }
        }
      },
    ) { innerPadding ->
      val effectiveBottom = maxOf(innerPadding.calculateBottomPadding(), imeBottomDp)

      Row(
        modifier = Modifier
          .fillMaxSize()
          .padding(
            start = innerPadding.calculateStartPadding(layoutDirection),
            top = innerPadding.calculateTopPadding(),
            end = innerPadding.calculateEndPadding(layoutDirection),
            bottom = effectiveBottom,
          ),
      ) {
        if (useRail) {
          NavigationRail {
            KerneliaTab.entries.forEach { tab ->
              val selected = currentTab == tab
              NavigationRailItem(
                selected = selected,
                onClick = {
                  currentTab = tab
                  if (tab == KerneliaTab.CARTRIDGES || tab == KerneliaTab.FILES) {
                    viewModel.refreshCartridges()
                  } else if (tab == KerneliaTab.DISPLAY) {
                    viewModel.refreshDisplayReadiness()
                  }
                },
                icon = {
                  Icon(
                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                    contentDescription = stringResource(tab.titleRes),
                  )
                },
                label = { Text(stringResource(tab.titleRes)) },
                modifier = Modifier.testTag(tab.testTag),
              )
            }
          }
        }

        when (currentTab) {
          KerneliaTab.CARTRIDGES -> CartridgesScreen(
            cartridges = uiState.cartridges,
            activeCartridgeId = uiState.activeCartridgeId,
            isAlpineInstalled = uiState.isAlpineInstalled,
            alpineVersion = uiState.alpineVersion,
            isInstallingAlpine = uiState.isInstallingAlpine,
            alpineInstallProgress = uiState.alpineInstallProgress,
            alpineInstallError = uiState.alpineInstallError,
            onInstallAlpine = { url -> viewModel.installAlpineRootfs(url) },
            onInstallCustomRootfsClone = { name, url -> viewModel.installRootfsUrlAsDistroClone(name, url) },
            onSelectCartridge = { viewModel.selectCartridge(it.id) },
            onOpenTerminal = { cartridge ->
              viewModel.openCartridgeTerminal(cartridge)
              currentTab = KerneliaTab.TERMINAL
            },
            onOpenFiles = { cartridge ->
              viewModel.selectCartridge(cartridge.id)
              currentTab = KerneliaTab.FILES
            },
            onOpenPackages = { cartridge -> viewModel.openPackages(cartridge) },
            onInspectCowChanges = { cartridge -> viewModel.openCowChanges(cartridge) },
            onCloneBase = { name, source -> viewModel.cloneBase(name, source) },
            onResetClone = { viewModel.resetClone(it) },
            onDeleteClone = { viewModel.deleteClone(it) },
            cartridgeStatusMessage = uiState.cartridgeStatusMessage,
            onExportCartridge = { cartridge, uri -> viewModel.exportCartridge(cartridge, uri) },
            onImportCartridgeArchive = { name, uri -> viewModel.importCartridgeArchive(name, uri) },
            modifier = Modifier.weight(1f),
          )

          KerneliaTab.TERMINAL -> TerminalScreen(
            activeCartridge = uiState.activeCartridge,
            terminalState = uiState.terminal,
            onStartTerminal = { viewModel.startTerminal() },
            onSendInput = { viewModel.sendInput(it) },
            onToggleCtrl = { viewModel.toggleCtrl() },
            onToggleAlt = { viewModel.toggleAlt() },
            onToggleShell = { viewModel.toggleShellFlavor() },
            onZoomOut = { viewModel.adjustTerminalFontSize(-1) },
            onZoomIn = { viewModel.adjustTerminalFontSize(1) },
            onNewTab = { viewModel.createTerminalTab() },
            onSelectTab = { viewModel.selectTerminalTab(it) },
            onCloseTab = { viewModel.closeTerminalTab(it) },
            onSelectTheme = { viewModel.setTerminalTheme(it) },
            onRunPackageOperation = { title, command, eco ->
              viewModel.runPackageOperation(uiState.activeCartridge, title, command, eco)
            },
            onTogglePackageRawLog = { viewModel.togglePackageRawLog() },
            onCancelPackageTask = { viewModel.cancelPackageTask() },
            onDismissPackageTask = { viewModel.dismissPackageTask() },
            onResize = { cols, rows -> viewModel.resizeTerminal(cols, rows) },
            onClear = { viewModel.clearTerminal() },
            onOpenPackages = { viewModel.openPackages() },
            onOpenDiagnostics = { currentTab = KerneliaTab.DIAGNOSTICS },
            onInspectCowChanges = {
              uiState.activeCartridge?.let { viewModel.openCowChanges(it) }
            },
            onToggleViewMode = { viewModel.toggleTerminalViewMode() },
            onToggleXRay = { viewModel.toggleTerminalXRay() },
            onSaveCapsuleAsScript = { capsule -> viewModel.saveCapsuleAsScript(capsule) },
            cartridges = uiState.cartridges,
            onToggleSplit = { viewModel.toggleSplitTerminal() },
            onToggleBroadcast = { viewModel.toggleBroadcastInput() },
            onSetSplitFocusSecondary = { viewModel.setSplitFocusSecondary(it) },
            onSelectSecondaryCartridge = { viewModel.selectSecondaryCartridge(it) },
            onResizeSecondary = { cols, rows -> viewModel.resizeSecondaryTerminal(cols, rows) },
            isImeVisible = imeVisible,
            modifier = Modifier.weight(1f),
          )

          KerneliaTab.FILES -> FilesScreen(
            activeCartridge = uiState.activeCartridge,
            filesState = uiState.files,
            onNavigateDir = { viewModel.refreshFiles(it) },
            onOpenEntry = { viewModel.openFile(it) },
            onRunElf = { entry ->
              viewModel.runElfEntry(entry)
              currentTab = KerneliaTab.TERMINAL
            },
            onRunScriptPath = { vPath ->
              viewModel.runScriptVirtualPath(vPath)
              currentTab = KerneliaTab.TERMINAL
            },
            onCloseFile = { viewModel.closeOpenFile() },
            onSaveFile = { viewModel.saveOpenFile(it) },
            onCreateEntry = { name, isDir -> viewModel.createEntry(name, isDir) },
            onDeleteEntry = { viewModel.deleteFileEntry(it) },
            onImportUri = { uri -> viewModel.importHostUri(uri) },
            modifier = Modifier.weight(1f),
          )

          KerneliaTab.DISPLAY -> DisplayScreen(
            activeCartridge = uiState.activeCartridge,
            displayState = uiState.display,
            framebufferPixels = viewModel.displayFramebufferPixels,
            onConnect = { host, port, pass -> viewModel.connectDisplay(host, port, pass) },
            onDisconnect = { viewModel.disconnectDisplay() },
            onRefreshReadiness = { viewModel.refreshDisplayReadiness() },
            onInstallDesktopPackages = { title, command, eco ->
              currentTab = KerneliaTab.TERMINAL
              viewModel.runPackageOperation(uiState.activeCartridge, title, command, eco)
            },
            onLaunchXvncAndConnect = { viewModel.launchCartridgeXvncAndConnect() },
            onToggleRightClick = { viewModel.toggleDisplayRightClick() },
            onPointerEvent = { mask, x, y -> viewModel.sendDisplayPointer(mask, x, y) },
            onKeySym = { sym, ctrl -> viewModel.sendDisplayKeySym(sym, ctrl) },
            onSendText = { txt -> viewModel.sendDisplayText(txt) },
            modifier = Modifier.weight(1f),
          )

          KerneliaTab.DIAGNOSTICS -> DiagnosticsScreen(
            report = uiState.diagnosticReport,
            isProbing = uiState.isProbing,
            onRunDiagnostics = { viewModel.runDiagnostics() },
            modifier = Modifier.weight(1f),
          )
        }
      }

      if (uiState.packages.isOpen) {
        val pkgEcosystem = uiState.packages.ecosystem
        PackagesDialog(
          state = uiState.packages,
          onDismiss = { viewModel.closePackages() },
          onRefresh = { viewModel.refreshPackages() },
          onRunApkUpdate = {
            val target = uiState.packages.cartridge
            viewModel.closePackages()
            currentTab = KerneliaTab.TERMINAL
            viewModel.runPackageOperation(
              cartridge = target,
              title = "Actualizando índices (${pkgEcosystem.cliName})",
              command = pkgEcosystem.updateCommand(),
              ecosystem = pkgEcosystem,
            )
          },
          onRunApkUpgrade = {
            val target = uiState.packages.cartridge
            viewModel.closePackages()
            currentTab = KerneliaTab.TERMINAL
            viewModel.runPackageOperation(
              cartridge = target,
              title = "Actualizando sistema (${pkgEcosystem.cliName})",
              command = pkgEcosystem.upgradeCommand(),
              ecosystem = pkgEcosystem,
            )
          },
          onRunApkFix = {
            val target = uiState.packages.cartridge
            viewModel.closePackages()
            currentTab = KerneliaTab.TERMINAL
            viewModel.runPackageOperation(
              cartridge = target,
              title = "Reparando dependencias (${pkgEcosystem.cliName})",
              command = pkgEcosystem.fixCommand(),
              ecosystem = pkgEcosystem,
            )
          },
          onCleanCache = { viewModel.cleanPackageCache() },
          onToggleCommunityRepo = { enable -> viewModel.toggleCommunityRepo(enable) },
          onToggleEdgeTestingRepo = { enable -> viewModel.toggleEdgeTestingRepo(enable) },
          onSelectMirror = { mirrorBaseUrl -> viewModel.selectApkMirror(mirrorBaseUrl) },
          onSaveRepositoriesText = { rawRepos -> viewModel.saveRepositoriesText(rawRepos) },
          onInstallPackage = { rawPkg ->
            val safe = viewModel.sanitizeApkPackageTokens(rawPkg)
            if (safe.isNotEmpty()) {
              val target = uiState.packages.cartridge
              viewModel.closePackages()
              currentTab = KerneliaTab.TERMINAL
              viewModel.runPackageOperation(
                cartridge = target,
                title = "Instalando $safe",
                command = pkgEcosystem.installCommand(safe),
                ecosystem = pkgEcosystem,
              )
            }
          },
          onRemovePackage = { rawPkg ->
            val safe = viewModel.sanitizeApkPackageTokens(rawPkg)
            if (safe.isNotEmpty()) {
              val target = uiState.packages.cartridge
              viewModel.closePackages()
              currentTab = KerneliaTab.TERMINAL
              viewModel.runPackageOperation(
                cartridge = target,
                title = "Eliminando $safe",
                command = pkgEcosystem.removeCommand(safe),
                ecosystem = pkgEcosystem,
              )
            }
          },
        )
      }

      if (uiState.cowChanges.isOpen) {
        CowChangesDialog(
          state = uiState.cowChanges,
          onDismiss = { viewModel.closeCowChanges() },
          onRevertEntry = { entry -> viewModel.revertCowEntry(entry) },
          onResetAll = { cartridge -> viewModel.resetClone(cartridge) },
        )
      }
    }
  }
}
