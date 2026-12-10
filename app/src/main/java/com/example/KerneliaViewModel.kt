package com.example

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.cartridge.AlpineInstallProgress
import com.example.cartridge.AlpineRootfsInstaller
import com.example.cartridge.CartridgeInfo
import com.example.cartridge.CartridgeRepository
import com.example.cartridge.CowChangeEntry
import com.example.cartridge.CowLayerOrigin
import com.example.cartridge.VirtualFileEntry
import com.example.cartridge.VirtualReadResult
import com.example.display.CartridgeDisplayReadiness
import com.example.display.DisplayConnectionStatus
import com.example.display.DisplayUiState
import com.example.display.RfbClient
import com.example.display.RfbKeySyms
import com.example.display.buildDisplayBootstrapPlan
import com.example.pty.AndroidShellLauncher
import com.example.pty.DeviceDiagnosticReport
import com.example.pty.DeviceDiagnostics
import com.example.pty.LaunchReport
import com.example.pty.PtySession
import com.example.pty.ShellEngineMode
import com.example.pty.ShellLaunchOutcome
import com.example.pty.ShellLauncher
import com.example.terminal.CommandCowDelta
import com.example.terminal.CowEntryFingerprint
import com.example.terminal.PackageProgressParser
import com.example.terminal.PackageTaskStatus
import com.example.terminal.PackageTaskUiState
import com.example.terminal.TerminalColorTheme
import com.example.terminal.TerminalCommandCapsule
import com.example.terminal.TerminalSecondaryPaneState
import com.example.terminal.TerminalSnapshot
import com.example.terminal.TerminalViewMode
import com.example.terminal.TerminalXRaySnapshot
import com.example.terminal.Vt100Emulator
import com.example.terminal.computeCommandCowDelta
import com.example.terminal.snapshotCowFingerprints
import com.example.terminal.stripAnsiForCapsule
import com.example.cartridge.AlpinePackageParser
import com.example.cartridge.CartridgeArchive
import com.example.cartridge.CatalogApkPackage
import com.example.cartridge.InstalledApkPackage
import com.example.cartridge.LibcFlavor
import com.example.cartridge.PackageEcosystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

data class TerminalSessionTab(
  val sessionId: String,
  val title: String,
  val cartridgeId: String,
  val isRunning: Boolean = false,
  val isStarting: Boolean = false,
)

data class TerminalUiState(
  val isRunning: Boolean = false,
  val isStarting: Boolean = false,
  val mode: ShellEngineMode? = null,
  val executablePath: String = "",
  val notice: String? = null,
  val errorReason: String? = null,
  val launchReport: LaunchReport? = null,
  val snapshot: TerminalSnapshot = Vt100Emulator().snapshot(),
  val ctrlArmed: Boolean = false,
  val altArmed: Boolean = false,
  val preferBash: Boolean = false,
  val hasBashAvailable: Boolean = false,
  val fontSizeSp: Int = 13,
  val theme: TerminalColorTheme = TerminalColorTheme.CYBER,
  val viewMode: TerminalViewMode = TerminalViewMode.VT100,
  val xrayEnabled: Boolean = false,
  val xray: TerminalXRaySnapshot? = null,
  val capsules: List<TerminalCommandCapsule> = emptyList(),
  val packageTask: PackageTaskUiState? = null,
  val activeSessionId: String = "tab-1",
  val sessions: List<TerminalSessionTab> = emptyList(),
  val splitEnabled: Boolean = false,
  val broadcastInput: Boolean = false,
  val splitFocusSecondary: Boolean = false,
  val secondaryPane: TerminalSecondaryPaneState? = null,
)

data class OpenFileEditorState(
  val virtualPath: String,
  val content: String,
  val origin: CowLayerOrigin,
  val physicalPath: String,
)

data class FilesUiState(
  val currentDir: String = "/",
  val entries: List<VirtualFileEntry> = emptyList(),
  val openFile: OpenFileEditorState? = null,
  val statusMessage: String? = null,
)

data class PackagesUiState(
  val isOpen: Boolean = false,
  val cartridge: CartridgeInfo? = null,
  val isAlpineInstalled: Boolean = false,
  val ecosystem: PackageEcosystem = PackageEcosystem.APK,
  val libcFlavor: LibcFlavor = LibcFlavor.NONE,
  val installedPackages: List<InstalledApkPackage> = emptyList(),
  val cachedCatalogPackages: List<CatalogApkPackage> = emptyList(),
  val communityRepoEnabled: Boolean = false,
  val edgeTestingEnabled: Boolean = false,
  val currentMirrorHost: String? = null,
  val activeRepoFilePath: String = "/etc/apk/repositories",
  val repositoriesText: String = "",
  val worldText: String = "",
  val statusMessage: String? = null,
)

data class CowChangesUiState(
  val isOpen: Boolean = false,
  val cartridge: CartridgeInfo? = null,
  val entries: List<CowChangeEntry> = emptyList(),
)

data class KerneliaUiState(
  val cartridges: List<CartridgeInfo> = emptyList(),
  val activeCartridgeId: String = "base-0.1.0",
  val isAlpineInstalled: Boolean = false,
  val alpineVersion: String? = null,
  val isInstallingAlpine: Boolean = false,
  val alpineInstallProgress: AlpineInstallProgress? = null,
  val alpineInstallError: String? = null,
  val terminal: TerminalUiState = TerminalUiState(),
  val files: FilesUiState = FilesUiState(),
  val packages: PackagesUiState = PackagesUiState(),
  val cowChanges: CowChangesUiState = CowChangesUiState(),
  val display: DisplayUiState = DisplayUiState(),
  val diagnosticReport: DeviceDiagnosticReport? = null,
  val isProbing: Boolean = false,
  val cartridgeStatusMessage: String? = null,
) {
  val activeCartridge: CartridgeInfo?
    get() = cartridges.firstOrNull { it.id == activeCartridgeId } ?: cartridges.firstOrNull()
}

class KerneliaViewModel @JvmOverloads constructor(
  application: Application,
  private val repository: CartridgeRepository = CartridgeRepository(
    baseDir = application.filesDir,
    nativeLibDir = application.applicationInfo.nativeLibraryDir,
  ),
  private val launcher: ShellLauncher = AndroidShellLauncher(
    nativeLibDir = application.applicationInfo.nativeLibraryDir,
  ),
) : AndroidViewModel(application) {

  private class ManagedTerminalTab(
    val sessionId: String,
    var cartridgeId: String,
    var title: String,
    cols: Int,
    rows: Int,
  ) {
    val emulator = Vt100Emulator(initialCols = cols, initialRows = rows)
    val inputDispatcher = Dispatchers.IO.limitedParallelism(1)
    var ptySession: PtySession? = null
    var readerJob: Job? = null
    var isRunning: Boolean = false
    var isStarting: Boolean = false
    var mode: ShellEngineMode? = null
    var executablePath: String = ""
    var notice: String? = null
    var errorReason: String? = null
    var launchReport: LaunchReport? = null
    var ctrlArmed: Boolean = false
    var altArmed: Boolean = false
    var preferBash: Boolean = false
    var packageTask: PackageTaskUiState? = null
    var packageJob: Job? = null
    var packageSession: PtySession? = null
    var viewMode: TerminalViewMode = TerminalViewMode.VT100
    var xrayEnabled: Boolean = false
    var xray: TerminalXRaySnapshot? = null
    var xrayFile: File? = null
    var xrayPollJob: Job? = null
    val pendingCommandLine = StringBuilder()
    val capsules = mutableListOf<TerminalCommandCapsule>()
    var activeCapsuleId: String? = null
    var activeCapsuleBeforeCow: Map<String, CowEntryFingerprint> = emptyMap()
    val activeCapsuleOutput = StringBuilder()
    var activeCapsuleSettleJob: Job? = null
  }

  private var lastCols = 52
  private var lastRows = 24
  private var nextTabSeq = 2
  private var nextCapsuleSeq = 1
  private var activeTabId = "tab-1"
  private var splitEnabled = false
  private var secondaryTabId: String? = null
  private var broadcastInput = false
  private var splitFocusSecondary = false
  private var cowPulseRefreshJob: Job? = null
  private val displayInputDispatcher = Dispatchers.IO.limitedParallelism(1)
  private var rfbClient: RfbClient? = null
  private var displayReadJob: Job? = null
  @Volatile
  var displayFramebufferPixels: IntArray = IntArray(0)
    private set
  private val terminalTabs = mutableListOf(
    ManagedTerminalTab(
      sessionId = "tab-1",
      cartridgeId = "base-0.1.0",
      title = "Base Linux 0.1.0",
      cols = lastCols,
      rows = lastRows,
    )
  )

  private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val _uiState = MutableStateFlow(
    KerneliaUiState(
      terminal = TerminalUiState(
        fontSizeSp = prefs.getInt(KEY_TERMINAL_FONT_SP, DEFAULT_TERMINAL_FONT_SP)
          .coerceIn(MIN_TERMINAL_FONT_SP, MAX_TERMINAL_FONT_SP),
        theme = TerminalColorTheme.fromId(prefs.getString(KEY_TERMINAL_THEME, TerminalColorTheme.CYBER.id)),
        activeSessionId = activeTabId,
        sessions = listOf(
          TerminalSessionTab(
            sessionId = "tab-1",
            title = "Base Linux 0.1.0",
            cartridgeId = "base-0.1.0",
          )
        ),
      )
    )
  )
  val uiState: StateFlow<KerneliaUiState> = _uiState.asStateFlow()

  init {
    refreshCartridges()
    runDiagnostics()
  }

  private fun activeTab(): ManagedTerminalTab =
    terminalTabs.firstOrNull { it.sessionId == activeTabId } ?: terminalTabs.first()

  private fun publishActiveTerminal() {
    val tab = activeTab()
    val cartridges = _uiState.value.cartridges
    val tabCartridge = cartridges.firstOrNull { it.id == tab.cartridgeId }
      ?: _uiState.value.activeCartridge
    val bashAvail = tabCartridge?.let { repository.hasBashInstalled(it) } ?: false
    val snap = tab.emulator.snapshot()
    val tabSummaries = terminalTabs.map {
      TerminalSessionTab(
        sessionId = it.sessionId,
        title = it.title,
        cartridgeId = it.cartridgeId,
        isRunning = it.isRunning,
        isStarting = it.isStarting,
      )
    }
    val secTab = if (splitEnabled) {
      terminalTabs.firstOrNull { it.sessionId == secondaryTabId && it.sessionId != tab.sessionId }
    } else {
      null
    }
    if (splitEnabled && secTab == null) {
      splitEnabled = false
      secondaryTabId = null
      broadcastInput = false
      splitFocusSecondary = false
    }
    val secondaryState = secTab?.let { s ->
      val sCartridge = cartridges.firstOrNull { it.id == s.cartridgeId }
      TerminalSecondaryPaneState(
        sessionId = s.sessionId,
        title = s.title,
        cartridgeId = s.cartridgeId,
        distroLabel = sCartridge?.distroSummary?.takeIf { it.isNotBlank() } ?: sCartridge?.name.orEmpty(),
        isRunning = s.isRunning,
        isStarting = s.isStarting,
        errorReason = s.errorReason,
        snapshot = s.emulator.snapshot(),
        xray = s.xray,
      )
    }
    _uiState.update { state ->
      state.copy(
        terminal = state.terminal.copy(
          isRunning = tab.isRunning,
          isStarting = tab.isStarting,
          mode = tab.mode,
          executablePath = tab.executablePath,
          notice = tab.notice,
          errorReason = tab.errorReason,
          launchReport = tab.launchReport,
          snapshot = snap,
          ctrlArmed = tab.ctrlArmed,
          altArmed = tab.altArmed,
          preferBash = tab.preferBash,
          hasBashAvailable = bashAvail,
          viewMode = tab.viewMode,
          xrayEnabled = tab.xrayEnabled,
          xray = tab.xray,
          capsules = tab.capsules.toList(),
          packageTask = tab.packageTask,
          activeSessionId = tab.sessionId,
          sessions = tabSummaries,
          splitEnabled = splitEnabled && secondaryState != null,
          broadcastInput = broadcastInput && splitEnabled && secondaryState != null,
          splitFocusSecondary = splitFocusSecondary && splitEnabled && secondaryState != null,
          secondaryPane = secondaryState,
        )
      )
    }
  }

  fun refreshCartridges() {
    val list = repository.listCartridges()
    val alpineReady = repository.isAlpineInstalled()
    val alpineVer = repository.alpineVersion()
    _uiState.update { state ->
      val activeId = if (list.any { it.id == state.activeCartridgeId }) {
        state.activeCartridgeId
      } else {
        list.firstOrNull()?.id ?: "base-0.1.0"
      }
      val activeObj = list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
      val bashAvailable = activeObj?.let { repository.hasBashInstalled(it) } ?: false
      state.copy(
        cartridges = list,
        activeCartridgeId = activeId,
        isAlpineInstalled = alpineReady,
        alpineVersion = alpineVer,
        terminal = state.terminal.copy(hasBashAvailable = bashAvailable),
      )
    }
    refreshFiles()
    refreshDisplayReadiness()
  }

  fun installAlpineRootfs(customTarGzUrl: String? = null) {
    if (_uiState.value.isInstallingAlpine) return
    _uiState.update {
      it.copy(
        isInstallingAlpine = true,
        alpineInstallError = null,
        alpineInstallProgress = AlpineInstallProgress(
          stage = "prepare",
          detail = "Preparando instalación de Alpine ARM64 en base-0.1.0...",
        ),
      )
    }
    viewModelScope.launch {
      val result = runCatching {
        withContext(Dispatchers.IO) {
          repository.ensureBaseAssembled()
          AlpineRootfsInstaller.installMiniRootfs(
            baseRootfsDir = repository.baseRootfsDir(),
            customTarGzUrl = customTarGzUrl,
          ) { progress ->
            _uiState.update { state -> state.copy(alpineInstallProgress = progress) }
          }
        }
      }
      result.onSuccess { res ->
        _uiState.update {
          it.copy(
            isInstallingAlpine = false,
            isAlpineInstalled = repository.isAlpineInstalled(),
            alpineVersion = res.version,
            alpineInstallError = null,
          )
        }
        refreshCartridges()
        runDiagnostics()
      }.onFailure { err ->
        _uiState.update {
          it.copy(
            isInstallingAlpine = false,
            alpineInstallError = err.message ?: "Error al instalar Alpine ARM64",
          )
        }
      }
    }
  }

  fun installRootfsUrlAsDistroClone(name: String, url: String) {
    val trimmedUrl = url.trim()
    if (trimmedUrl.isEmpty() || _uiState.value.isInstallingAlpine) return
    val targetName = name.trim().ifEmpty { "mi-distro" }
    _uiState.update {
      it.copy(
        isInstallingAlpine = true,
        alpineInstallError = null,
        alpineInstallProgress = AlpineInstallProgress(
          stage = "prepare",
          detail = "Preparando descarga de rootfs aislado '$targetName'...",
        ),
        cartridgeStatusMessage = null,
      )
    }
    viewModelScope.launch {
      val result = runCatching {
        withContext(Dispatchers.IO) {
          repository.ensureBaseAssembled()
          val stagingDir = repository.baseRootfsDir().parentFile ?: repository.baseRootfsDir()
          AlpineRootfsInstaller.importRootfsFromUrlToClone(
            repository = repository,
            rawName = targetName,
            urlStr = trimmedUrl,
            stagingDir = stagingDir,
          ) { progress ->
            _uiState.update { state -> state.copy(alpineInstallProgress = progress) }
          }
        }
      }
      result.onSuccess { imported ->
        _uiState.update {
          it.copy(
            isInstallingAlpine = false,
            alpineInstallError = null,
            cartridgeStatusMessage = "Instalado '${imported.cartridge.name}' (${imported.cartridge.mode}): ${imported.stats.filesExtracted} archivos, ${imported.stats.symlinksCreated} enlaces.",
          )
        }
        refreshCartridges()
        selectCartridge(imported.cartridge.id)
        runDiagnostics()
      }.onFailure { err ->
        _uiState.update {
          it.copy(
            isInstallingAlpine = false,
            alpineInstallError = err.message ?: "Error al descargar o extraer rootfs por URL",
          )
        }
      }
    }
  }

  fun selectCartridge(id: String) {
    _uiState.update { state ->
      val target = state.cartridges.firstOrNull { it.id == id }
      val bashAvailable = target?.let { repository.hasBashInstalled(it) } ?: false
      val onlyTab = terminalTabs.singleOrNull()
      val updatedSessions = if (
        target != null &&
          onlyTab != null &&
          !onlyTab.isRunning &&
          !onlyTab.isStarting &&
          onlyTab.executablePath.isEmpty()
      ) {
        onlyTab.cartridgeId = target.id
        onlyTab.title = target.name
        listOf(
          TerminalSessionTab(
            sessionId = onlyTab.sessionId,
            title = onlyTab.title,
            cartridgeId = onlyTab.cartridgeId,
            isRunning = onlyTab.isRunning,
          )
        )
      } else {
        state.terminal.sessions
      }
      state.copy(
        activeCartridgeId = id,
        terminal = state.terminal.copy(
          hasBashAvailable = bashAvailable,
          sessions = updatedSessions,
        ),
      )
    }
    refreshFiles("/")
    refreshDisplayReadiness()
  }

  fun cloneBase(name: String, source: CartridgeInfo? = null) {
    val created = repository.cloneFromCartridge(source, name)
    refreshCartridges()
    selectCartridge(created.id)
  }

  fun resetClone(cartridge: CartridgeInfo) {
    repository.resetCloneUpper(cartridge)
    refreshCartridges()
    if (_uiState.value.cowChanges.isOpen && _uiState.value.cowChanges.cartridge?.id == cartridge.id) {
      openCowChanges(cartridge)
    }
  }

  fun deleteClone(cartridge: CartridgeInfo) {
    if (cartridge.isBase) return
    val baseId = _uiState.value.cartridges.firstOrNull { it.isBase }?.id ?: "base-0.1.0"
    terminalTabs.filter { it.cartridgeId == cartridge.id }.forEach { tab ->
      stopTabSession(tab)
      tab.cartridgeId = baseId
      tab.title = "Base Linux 0.1.0"
    }
    repository.deleteClone(cartridge)
    refreshCartridges()
    publishActiveTerminal()
  }

  fun exportCartridge(cartridge: CartridgeInfo, destinationUri: Uri) {
    _uiState.update {
      it.copy(cartridgeStatusMessage = "Exportando ${cartridge.name} a .tar.gz...")
    }
    viewModelScope.launch {
      val result = runCatching {
        withContext(Dispatchers.IO) {
          val resolver = getApplication<Application>().contentResolver
          val sourceRoot = if (cartridge.isBase) {
            repository.baseRootfsDir()
          } else {
            java.io.File(cartridge.upperPath ?: cartridge.rootPath)
          }
          resolver.openOutputStream(destinationUri)?.use { out ->
            CartridgeArchive.exportLayerTarGz(sourceRoot, out)
          } ?: error("No se pudo abrir el destino para exportar")
        }
      }
      result.onSuccess { stats ->
        _uiState.update {
          it.copy(
            cartridgeStatusMessage = "Exportado ${cartridge.name}: ${stats.filesWritten} archivos, ${stats.symlinksWritten} enlaces, ${stats.directoriesWritten} dirs.",
          )
        }
      }.onFailure { err ->
        _uiState.update {
          it.copy(
            cartridgeStatusMessage = "Error al exportar ${cartridge.name}: ${err.message ?: "desconocido"}",
          )
        }
      }
    }
  }

  fun importCartridgeArchive(name: String, sourceUri: Uri) {
    _uiState.update {
      it.copy(cartridgeStatusMessage = "Importando rootfs (.tar.gz / .tar.xz)...")
    }
    viewModelScope.launch {
      val result = runCatching {
        withContext(Dispatchers.IO) {
          val resolver = getApplication<Application>().contentResolver
          resolver.openInputStream(sourceUri)?.use { input ->
            CartridgeArchive.importCloneFromArchive(
              repository = repository,
              rawName = name,
              inputStream = input,
            )
          } ?: error("No se pudo leer el archivo seleccionado")
        }
      }
      result.onSuccess { imported ->
        refreshCartridges()
        selectCartridge(imported.cartridge.id)
        _uiState.update {
          it.copy(
            cartridgeStatusMessage = "Importado clon '${imported.cartridge.name}': ${imported.stats.filesExtracted} archivos, ${imported.stats.symlinksCreated} enlaces.",
          )
        }
      }.onFailure { err ->
        _uiState.update {
          it.copy(
            cartridgeStatusMessage = "Error al importar archivo: ${err.message ?: "formato inválido"}",
          )
        }
      }
    }
  }

  // --- Terminal (Multi-session concurrent PTY) ---

  fun createTerminalTab(
    cartridge: CartridgeInfo? = _uiState.value.activeCartridge,
    autoStart: Boolean = true,
    initialCommand: String? = null,
  ) {
    val target = cartridge ?: return
    val seq = nextTabSeq++
    val newId = "tab-$seq"
    val tab = ManagedTerminalTab(
      sessionId = newId,
      cartridgeId = target.id,
      title = "${target.name} #$seq",
      cols = lastCols,
      rows = lastRows,
    )
    terminalTabs.add(tab)
    activeTabId = newId
    if (target.id != _uiState.value.activeCartridgeId) {
      selectCartridge(target.id)
    }
    publishActiveTerminal()
    if (autoStart) {
      startTerminal(target, initialCommand = initialCommand)
    }
  }

  fun openCartridgeTerminal(cartridge: CartridgeInfo, initialCommand: String? = null) {
    selectCartridge(cartridge.id)
    val existing = terminalTabs.firstOrNull { it.cartridgeId == cartridge.id && it.isRunning }
      ?: terminalTabs.firstOrNull { it.cartridgeId == cartridge.id }
    if (existing != null) {
      selectTerminalTab(existing.sessionId)
      if (existing.isRunning && existing.ptySession != null) {
        if (!initialCommand.isNullOrBlank()) {
          sendInputToTab(existing, "$initialCommand\r")
        }
      } else if (!existing.isStarting) {
        startTerminal(cartridge, initialCommand = initialCommand)
      }
      return
    }
    val current = activeTab()
    if (!current.isRunning && !current.isStarting && terminalTabs.size == 1) {
      current.cartridgeId = cartridge.id
      current.title = cartridge.name
      publishActiveTerminal()
      startTerminal(cartridge, initialCommand = initialCommand)
    } else {
      createTerminalTab(cartridge, autoStart = true, initialCommand = initialCommand)
    }
  }

  fun selectTerminalTab(sessionId: String) {
    val tab = terminalTabs.firstOrNull { it.sessionId == sessionId } ?: return
    activeTabId = tab.sessionId
    if (tab.emulator.cols != lastCols || tab.emulator.rows != lastRows) {
      tab.emulator.resize(lastCols, lastRows)
      tab.ptySession?.resize(lastCols, lastRows)
    }
    if (_uiState.value.activeCartridgeId != tab.cartridgeId &&
      _uiState.value.cartridges.any { it.id == tab.cartridgeId }
    ) {
      selectCartridge(tab.cartridgeId)
    }
    publishActiveTerminal()
  }

  fun closeTerminalTab(sessionId: String) {
    if (terminalTabs.size <= 1) {
      val only = terminalTabs.first()
      stopTabSession(only)
      only.emulator.clear()
      publishActiveTerminal()
      return
    }
    val idx = terminalTabs.indexOfFirst { it.sessionId == sessionId }
    if (idx < 0) return
    val removed = terminalTabs.removeAt(idx)
    stopTabSession(removed)
    if (activeTabId == sessionId) {
      val next = terminalTabs[idx.coerceAtMost(terminalTabs.lastIndex)]
      activeTabId = next.sessionId
      if (next.emulator.cols != lastCols || next.emulator.rows != lastRows) {
        next.emulator.resize(lastCols, lastRows)
        next.ptySession?.resize(lastCols, lastRows)
      }
      if (_uiState.value.activeCartridgeId != next.cartridgeId &&
        _uiState.value.cartridges.any { it.id == next.cartridgeId }
      ) {
        selectCartridge(next.cartridgeId)
      }
    }
    if (secondaryTabId == sessionId) {
      secondaryTabId = terminalTabs.firstOrNull { it.sessionId != activeTabId }?.sessionId
      if (secondaryTabId == null) {
        splitEnabled = false
        broadcastInput = false
        splitFocusSecondary = false
      }
    }
    publishActiveTerminal()
  }

  fun startTerminal(
    cartridge: CartridgeInfo? = null,
    initialCommand: String? = null,
  ) {
    val tab = activeTab()
    val resolvedCartridge = cartridge
      ?: _uiState.value.cartridges.firstOrNull { it.id == tab.cartridgeId }
      ?: _uiState.value.activeCartridge
      ?: return

    tab.cartridgeId = resolvedCartridge.id
    if (resolvedCartridge.id != _uiState.value.activeCartridgeId) {
      selectCartridge(resolvedCartridge.id)
    }
    startTabShell(tab, resolvedCartridge, initialCommand)
  }

  private fun startTabShell(
    tab: ManagedTerminalTab,
    resolvedCartridge: CartridgeInfo,
    initialCommand: String? = null,
  ) {

    stopTabSession(tab)
    tab.emulator.clear()
    tab.isStarting = true
    tab.isRunning = false
    tab.errorReason = null
    tab.notice = null
    publishActiveTerminal()

    viewModelScope.launch {
      val preferBash = tab.preferBash
      withContext(Dispatchers.IO) {
        repository.ensureDistroCompatibilityFiles(resolvedCartridge)
      }
      val preferred = repository.preferredShellExecutable(resolvedCartridge, preferBash = preferBash)
      val virtualShell = repository.preferredVirtualShellPath(resolvedCartridge, preferBash = preferBash)
      val passVirtualExe = !preferred.endsWith("libbusybox.so") &&
        preferred != "/system/bin/sh" &&
        !virtualShell.isNullOrBlank()
      val cwd = repository.resolveWorkingDir(resolvedCartridge)
      val xrayDir = File(getApplication<Application>().filesDir, "kernelia/xray").apply { mkdirs() }
      val xrayFile = File(xrayDir, "${tab.sessionId}.json").also { it.delete() }
      tab.xrayFile = xrayFile
      tab.xray = null
      val env = repository.buildEnvironment(resolvedCartridge).toMutableMap().apply {
        put("SHELL", virtualShell ?: "/bin/sh")
        put("KERNELIA_XRAY_PATH", xrayFile.absolutePath)
      }
      val cols = tab.emulator.cols
      val rows = tab.emulator.rows

      val outcome = withContext(Dispatchers.IO) {
        launcher.launch(
          preferredExecutable = preferred,
          cwd = cwd,
          env = env,
          cols = cols,
          rows = rows,
          allowFallbackShell = true,
          asInteractiveShell = true,
          virtualExePath = if (passVirtualExe) virtualShell else null,
        )
      }

      when (outcome) {
        is ShellLaunchOutcome.Connected -> {
          tab.ptySession = outcome.session
          tab.isStarting = false
          tab.isRunning = true
          tab.mode = outcome.session.mode
          tab.executablePath = outcome.session.exePath
          tab.notice = outcome.notice
          tab.errorReason = null
          tab.launchReport = outcome.primaryAttemptReport
          publishActiveTerminal()
          startReaderLoop(tab, outcome.session)
          if (tab.xrayEnabled) {
            startXrayPolling(tab)
          }
          if (!initialCommand.isNullOrBlank()) {
            sendInputToTab(tab, "$initialCommand\r")
          }
        }
        is ShellLaunchOutcome.Failed -> {
          tab.emulator.feedText("\u001b[1;31mError al iniciar terminal:\u001b[0m ${outcome.reason}\r\n")
          tab.isStarting = false
          tab.isRunning = false
          tab.errorReason = outcome.reason
          tab.launchReport = outcome.report
          tab.packageTask?.let { pending ->
            if (pending.status == PackageTaskStatus.RUNNING) {
              tab.packageTask = pending.copy(
                status = PackageTaskStatus.FAILED,
                stageLabel = "No se pudo iniciar la shell",
                errorSummary = outcome.reason,
              )
            }
          }
          publishActiveTerminal()
        }
      }
    }
  }

  fun runElfEntry(entry: VirtualFileEntry) {
    val target = _uiState.value.activeCartridge ?: return
    if (entry.isExecutableScript && !entry.isExecutableElf) {
      runScriptVirtualPath(entry.virtualPath)
      return
    }
    val physical = repository.resolvePhysicalFile(target, entry.virtualPath) ?: return
    val resolved = runCatching { physical.canonicalFile }.getOrDefault(physical)

    val tab = activeTab()
    tab.cartridgeId = target.id
    stopTabSession(tab)
    tab.emulator.clear()
    tab.isStarting = true
    tab.isRunning = false
    tab.errorReason = null
    tab.notice = "Ejecutando ${entry.virtualPath} vía libkexec.so"
    publishActiveTerminal()

    viewModelScope.launch {
      val cwd = repository.resolveWorkingDir(target)
      val env = repository.buildEnvironment(target)
      val args = if (entry.name.contains("busybox", ignoreCase = true)) {
        listOf("--help")
      } else {
        emptyList()
      }
      val outcome = withContext(Dispatchers.IO) {
        launcher.launch(
          preferredExecutable = resolved.absolutePath,
          cwd = cwd,
          env = env,
          cols = tab.emulator.cols,
          rows = tab.emulator.rows,
          allowFallbackShell = false,
          extraArgs = args,
          asInteractiveShell = false,
          virtualExePath = entry.virtualPath,
        )
      }
      when (outcome) {
        is ShellLaunchOutcome.Connected -> {
          tab.ptySession = outcome.session
          tab.emulator.feedText("\u001b[1;36mkexec\u001b[0m -> ${entry.virtualPath}\r\n\r\n")
          tab.isStarting = false
          tab.isRunning = true
          tab.mode = outcome.session.mode
          tab.executablePath = outcome.session.exePath
          tab.notice = outcome.notice ?: "Ejecutado vía kexec (${entry.virtualPath})"
          tab.errorReason = null
          tab.launchReport = outcome.primaryAttemptReport
          publishActiveTerminal()
          startReaderLoop(tab, outcome.session)
        }
        is ShellLaunchOutcome.Failed -> {
          tab.emulator.feedText("\u001b[1;31mError kexec:\u001b[0m ${outcome.reason}\r\n")
          tab.isStarting = false
          tab.isRunning = false
          tab.errorReason = outcome.reason
          tab.launchReport = outcome.report
          publishActiveTerminal()
        }
      }
    }
  }

  fun runScriptVirtualPath(virtualPath: String) {
    val target = _uiState.value.activeCartridge ?: return
    val quoted = "'" + virtualPath.replace("'", "'\"'\"'") + "'"
    runCommandInTerminal(target, "chmod +x $quoted 2>/dev/null; $quoted")
  }

  private fun startReaderLoop(tab: ManagedTerminalTab, session: PtySession) {
    val dirtySignal = Channel<Unit>(Channel.CONFLATED)
    tab.readerJob = viewModelScope.launch(Dispatchers.IO) {
      val publisherJob = launch {
        for (ignored in dirtySignal) {
          if (tab.sessionId == activeTabId) {
            val snap = tab.emulator.snapshot()
            _uiState.update {
              it.copy(
                terminal = it.terminal.copy(
                  snapshot = snap,
                  packageTask = tab.packageTask,
                )
              )
            }
          } else if (splitEnabled && tab.sessionId == secondaryTabId) {
            val snap = tab.emulator.snapshot()
            _uiState.update {
              val curSec = it.terminal.secondaryPane ?: return@update it
              if (curSec.sessionId != tab.sessionId) return@update it
              it.copy(
                terminal = it.terminal.copy(
                  secondaryPane = curSec.copy(snapshot = snap)
                )
              )
            }
          }
          delay(16)
        }
      }
      try {
        while (isActive && session.isAlive) {
          val chunk = session.readChunk(4096) ?: break
          tab.emulator.feedBytes(chunk)
          appendCapsuleChunkIfNeeded(tab, chunk)
          dirtySignal.trySend(Unit)
        }
      } finally {
        dirtySignal.close()
        publisherJob.join()
      }
      finalizeActiveCapsuleNow(tab)
      tab.emulator.feedText("\r\n\u001b[33m[Sesión finalizada]\u001b[0m\r\n")
      tab.isRunning = false
      tab.xrayPollJob?.cancel()
      tab.xrayPollJob = null
      publishActiveTerminal()
      withContext(Dispatchers.Main.immediate) {
        refreshCartridges()
      }
    }
  }

  fun runCommandInTerminal(
    cartridge: CartridgeInfo? = _uiState.value.activeCartridge,
    command: String,
  ) {
    val target = cartridge ?: return
    val tab = activeTab()
    val running = tab.isRunning && tab.ptySession != null && target.id == tab.cartridgeId
    if (running) {
      sendInputToTab(tab, "$command\r")
    } else {
      openCartridgeTerminal(target, initialCommand = command)
    }
  }

  fun runPackageOperation(
    cartridge: CartridgeInfo? = _uiState.value.activeCartridge,
    title: String,
    command: String,
    ecosystem: PackageEcosystem,
  ) {
    val target = cartridge ?: return
    selectCartridge(target.id)
    val tab = activeTab()
    tab.cartridgeId = target.id
    tab.packageJob?.cancel()
    tab.packageSession?.close()
    tab.packageSession = null

    val wrapped = PackageProgressParser.wrapCommandWithSentinel(command)
    val initialTask = PackageTaskUiState(
      taskId = "pkg-${System.nanoTime()}",
      title = title,
      ecosystem = ecosystem,
      command = command,
      stageLabel = "Conectando con ${ecosystem.cliName}...",
    )
    tab.packageTask = initialTask
    publishActiveTerminal()

    tab.packageJob = viewModelScope.launch(Dispatchers.IO) {
      var bgSession: PtySession? = null
      try {
        repository.ensureDistroCompatibilityFiles(target)
        val preferBash = tab.preferBash
        val preferred = repository.preferredShellExecutable(target, preferBash = preferBash)
        val virtualShell = repository.preferredVirtualShellPath(target, preferBash = preferBash)
        val passVirtualExe = !preferred.endsWith("libbusybox.so") &&
          preferred != "/system/bin/sh" &&
          !virtualShell.isNullOrBlank()
        val cwd = repository.resolveWorkingDir(target)
        val env = repository.buildEnvironment(target).toMutableMap().apply {
          put("SHELL", virtualShell ?: "/bin/sh")
          put("DEBIAN_FRONTEND", "noninteractive")
        }

        val outcome = launcher.launch(
          preferredExecutable = preferred,
          cwd = cwd,
          env = env,
          cols = 80,
          rows = 24,
          allowFallbackShell = true,
          extraArgs = listOf("-c", wrapped),
          asInteractiveShell = false,
          virtualExePath = if (passVirtualExe) virtualShell else null,
        )

        when (outcome) {
          is ShellLaunchOutcome.Failed -> {
            val cur = tab.packageTask
            if (cur != null && cur.status == PackageTaskStatus.RUNNING) {
              tab.packageTask = cur.copy(
                status = PackageTaskStatus.FAILED,
                stageLabel = "No se pudo iniciar la operación",
                errorSummary = outcome.reason,
                technicalLogLines = (cur.technicalLogLines + outcome.reason).takeLast(500),
              )
              withContext(Dispatchers.Main.immediate) { publishActiveTerminal() }
            }
          }
          is ShellLaunchOutcome.Connected -> {
            bgSession = outcome.session
            tab.packageSession = outcome.session
            var lastPublishMs = 0L
            while (isActive && outcome.session.isAlive) {
              val chunk = outcome.session.readChunk(4096) ?: break
              val text = String(chunk, StandardCharsets.UTF_8)
              val activeTask = tab.packageTask ?: break
              if (activeTask.status != PackageTaskStatus.RUNNING) break
              val nextTask = PackageProgressParser.consumeChunk(activeTask, text)
              tab.packageTask = nextTask
              val now = System.currentTimeMillis()
              if (nextTask.status != PackageTaskStatus.RUNNING || now - lastPublishMs >= 32L) {
                lastPublishMs = now
                withContext(Dispatchers.Main.immediate) { publishActiveTerminal() }
              }
              if (nextTask.status != PackageTaskStatus.RUNNING) break
            }
            val remaining = tab.packageTask
            if (remaining != null && remaining.status == PackageTaskStatus.RUNNING) {
              tab.packageTask = PackageProgressParser.finalizeOnEof(remaining)
            }
            withContext(Dispatchers.Main.immediate) {
              refreshCartridges()
              publishActiveTerminal()
            }
          }
        }
      } finally {
        bgSession?.close()
        if (tab.packageSession == bgSession) {
          tab.packageSession = null
        }
      }
    }
  }

  fun togglePackageRawLog() {
    val tab = activeTab()
    val current = tab.packageTask ?: return
    tab.packageTask = current.copy(showRawLog = !current.showRawLog)
    publishActiveTerminal()
  }

  fun dismissPackageTask() {
    val tab = activeTab()
    tab.packageJob?.cancel()
    tab.packageJob = null
    tab.packageSession?.close()
    tab.packageSession = null
    tab.packageTask = null
    publishActiveTerminal()
  }

  fun cancelPackageTask() {
    val tab = activeTab()
    val current = tab.packageTask ?: return
    if (current.status == PackageTaskStatus.RUNNING) {
      tab.packageSession?.writeBytes("\u0003".toByteArray(StandardCharsets.UTF_8))
      tab.packageSession?.close()
      tab.packageSession = null
      tab.packageJob?.cancel()
      tab.packageJob = null
      tab.packageTask = current.copy(
        status = PackageTaskStatus.FAILED,
        stageLabel = "Operación cancelada",
        errorSummary = "Cancelado por el usuario.",
      )
      publishActiveTerminal()
    }
  }

  fun sendInput(raw: String) {
    val primary = activeTab()
    val secondary = if (splitEnabled) {
      terminalTabs.firstOrNull { it.sessionId == secondaryTabId && it.sessionId != primary.sessionId }
    } else {
      null
    }
    when {
      secondary != null && broadcastInput -> {
        sendInputToTab(primary, raw)
        sendInputToTab(secondary, raw)
      }
      secondary != null && splitFocusSecondary -> {
        sendInputToTab(secondary, raw)
      }
      else -> sendInputToTab(primary, raw)
    }
  }

  private fun sendInputToTab(tab: ManagedTerminalTab, raw: String) {
    val session = tab.ptySession ?: return
    val bytes = if (tab.ctrlArmed && raw.length == 1) {
      val ch = raw[0].uppercaseChar()
      if (ch in '@'..'_' || ch in 'A'..'Z') {
        byteArrayOf((ch.code and 0x1F).toByte())
      } else {
        raw.toByteArray(StandardCharsets.UTF_8)
      }
    } else if (tab.altArmed) {
      byteArrayOf(0x1B) + raw.toByteArray(StandardCharsets.UTF_8)
    } else {
      raw.toByteArray(StandardCharsets.UTF_8)
    }

    if (tab.ctrlArmed || tab.altArmed) {
      tab.ctrlArmed = false
      tab.altArmed = false
      if (tab.sessionId == activeTabId) {
        publishActiveTerminal()
      }
    }

    viewModelScope.launch(tab.inputDispatcher) {
      session.writeBytes(bytes)
    }

    trackInputForCommandCapsule(tab, raw)

    if (raw.contains('\r') || raw.contains('\n')) {
      scheduleCowPulseRefresh(tab.cartridgeId)
    }
  }

  private fun trackInputForCommandCapsule(tab: ManagedTerminalTab, raw: String) {
    if (tab.emulator.snapshot().isAltScreen) {
      tab.pendingCommandLine.clear()
      return
    }
    for (ch in raw) {
      when (ch) {
        '\r', '\n' -> {
          val cmd = tab.pendingCommandLine.toString().trim()
          tab.pendingCommandLine.clear()
          if (cmd.isNotEmpty()) {
            beginCommandCapsule(tab, cmd)
          }
        }
        '\u007F', '\b' -> {
          val len = tab.pendingCommandLine.length
          if (len > 0) tab.pendingCommandLine.deleteCharAt(len - 1)
        }
        '\u0003', '\u0015' -> tab.pendingCommandLine.clear()
        '\u001B' -> Unit
        else -> if (!ch.isISOControl() && tab.pendingCommandLine.length < 512) {
          tab.pendingCommandLine.append(ch)
        }
      }
    }
  }

  private fun beginCommandCapsule(tab: ManagedTerminalTab, command: String) {
    tab.activeCapsuleSettleJob?.cancel()
    val prevId = tab.activeCapsuleId
    if (prevId != null) {
      val prevIdx = tab.capsules.indexOfFirst { it.id == prevId }
      if (prevIdx >= 0 && tab.capsules[prevIdx].isRunning) {
        tab.capsules[prevIdx] = tab.capsules[prevIdx].copy(
          isRunning = false,
          completedAtMs = System.currentTimeMillis(),
        )
      }
    }

    val capId = "cap-${nextCapsuleSeq++}"
    val capsule = TerminalCommandCapsule(
      id = capId,
      command = command,
      cartridgeId = tab.cartridgeId,
      startedAtMs = System.currentTimeMillis(),
      isRunning = true,
    )
    tab.activeCapsuleId = capId
    tab.activeCapsuleOutput.clear()
    tab.activeCapsuleBeforeCow = emptyMap()
    tab.capsules.add(capsule)
    while (tab.capsules.size > 40) {
      tab.capsules.removeAt(0)
    }
    if (tab.sessionId == activeTabId) {
      publishActiveTerminal()
    }

    val target = _uiState.value.cartridges.firstOrNull { it.id == tab.cartridgeId }
    if (target != null && !target.isBase) {
      viewModelScope.launch(Dispatchers.IO) {
        val before = snapshotCowFingerprints(repository.listUpperChanges(target))
        if (tab.activeCapsuleId == capId) {
          tab.activeCapsuleBeforeCow = before
        }
      }
    }
    scheduleCapsuleSettle(tab, capId)
  }

  private fun appendCapsuleChunkIfNeeded(tab: ManagedTerminalTab, chunk: ByteArray) {
    val capId = tab.activeCapsuleId ?: return
    if (tab.emulator.snapshot().isAltScreen) return
    val text = stripAnsiForCapsule(String(chunk, StandardCharsets.UTF_8))
    if (text.isEmpty()) return
    synchronized(tab.activeCapsuleOutput) {
      if (tab.activeCapsuleOutput.length < 12_000) {
        tab.activeCapsuleOutput.append(text)
      }
      val rawOut = tab.activeCapsuleOutput.toString()
      val idx = tab.capsules.indexOfFirst { it.id == capId }
      if (idx >= 0) {
        val cap = tab.capsules[idx]
        val cleaned = cleanCapsuleOutput(rawOut, cap.command)
        tab.capsules[idx] = cap.copy(outputText = cleaned)
      }
    }
    if (tab.sessionId == activeTabId) {
      publishActiveTerminal()
    }
    scheduleCapsuleSettle(tab, capId)
  }

  private fun cleanCapsuleOutput(raw: String, command: String): String {
    var trimmed = raw.trimStart('\n', '\r')
    if (trimmed.startsWith(command)) {
      trimmed = trimmed.removePrefix(command).trimStart('\n', '\r')
    }
    return trimmed
  }

  private fun scheduleCapsuleSettle(tab: ManagedTerminalTab, capId: String) {
    tab.activeCapsuleSettleJob?.cancel()
    tab.activeCapsuleSettleJob = viewModelScope.launch {
      delay(480)
      if (tab.activeCapsuleId != capId) return@launch
      finalizeActiveCapsuleNow(tab)
    }
  }

  private suspend fun finalizeActiveCapsuleNow(tab: ManagedTerminalTab) {
    val capId = tab.activeCapsuleId ?: return
    val target = _uiState.value.cartridges.firstOrNull { it.id == tab.cartridgeId }
    val delta = if (target != null && !target.isBase) {
      withContext(Dispatchers.IO) {
        val after = repository.listUpperChanges(target)
        computeCommandCowDelta(tab.activeCapsuleBeforeCow, after)
      }
    } else {
      CommandCowDelta()
    }
    val idx = tab.capsules.indexOfFirst { it.id == capId }
    if (idx >= 0) {
      val cur = tab.capsules[idx]
      tab.capsules[idx] = cur.copy(
        isRunning = false,
        completedAtMs = cur.completedAtMs ?: System.currentTimeMillis(),
        cowDelta = delta,
      )
    }
    tab.activeCapsuleId = null
    if (tab.sessionId == activeTabId) {
      publishActiveTerminal()
    }
  }

  private fun scheduleCowPulseRefresh(cartridgeId: String) {
    val target = _uiState.value.cartridges.firstOrNull { it.id == cartridgeId } ?: return
    if (target.isBase) return
    cowPulseRefreshJob?.cancel()
    cowPulseRefreshJob = viewModelScope.launch {
      delay(450)
      val list = withContext(Dispatchers.IO) { repository.listCartridges() }
      _uiState.update { state -> state.copy(cartridges = list) }
    }
  }

  fun toggleTerminalViewMode() {
    val tab = activeTab()
    tab.viewMode = if (tab.viewMode == TerminalViewMode.VT100) {
      TerminalViewMode.CAPSULES
    } else {
      TerminalViewMode.VT100
    }
    publishActiveTerminal()
  }

  fun toggleTerminalXRay() {
    val tab = activeTab()
    tab.xrayEnabled = !tab.xrayEnabled
    if (tab.xrayEnabled && tab.isRunning) {
      startXrayPolling(tab)
    } else if (!tab.xrayEnabled) {
      tab.xrayPollJob?.cancel()
      tab.xrayPollJob = null
    }
    publishActiveTerminal()
  }

  private fun startXrayPolling(tab: ManagedTerminalTab) {
    tab.xrayPollJob?.cancel()
    val file = tab.xrayFile ?: return
    tab.xrayPollJob = viewModelScope.launch(Dispatchers.IO) {
      while (isActive && tab.xrayEnabled && tab.isRunning) {
        val parsed = runCatching {
          if (file.isFile) TerminalXRaySnapshot.fromJson(file.readText()) else null
        }.getOrNull()
        if (parsed != null && parsed != tab.xray) {
          tab.xray = parsed
          if (tab.sessionId == activeTabId || (splitEnabled && tab.sessionId == secondaryTabId)) {
            withContext(Dispatchers.Main.immediate) { publishActiveTerminal() }
          }
        }
        delay(350)
      }
    }
  }

  // --- Ola 3: Dual-Cartridge Split & Broadcast Input ---

  fun toggleSplitTerminal(targetCartridgeId: String? = null) {
    if (splitEnabled && targetCartridgeId == null) {
      splitEnabled = false
      broadcastInput = false
      splitFocusSecondary = false
      publishActiveTerminal()
      return
    }
    val cartridges = _uiState.value.cartridges
    val primary = activeTab()
    val desiredCartridge = if (targetCartridgeId != null) {
      cartridges.firstOrNull { it.id == targetCartridgeId }
    } else {
      cartridges.firstOrNull { it.id != primary.cartridgeId }
        ?: cartridges.firstOrNull { it.id == primary.cartridgeId }
        ?: _uiState.value.activeCartridge
    } ?: return

    val existingSecondary = terminalTabs.firstOrNull {
      it.sessionId != primary.sessionId &&
        (targetCartridgeId == null || it.cartridgeId == desiredCartridge.id)
    }
    val secTab = if (existingSecondary != null) {
      existingSecondary
    } else {
      val seq = nextTabSeq++
      val newId = "tab-$seq"
      ManagedTerminalTab(
        sessionId = newId,
        cartridgeId = desiredCartridge.id,
        title = "${desiredCartridge.name} #$seq",
        cols = lastCols.coerceAtLeast(24),
        rows = lastRows.coerceAtLeast(8),
      ).also { terminalTabs.add(it) }
    }
    secondaryTabId = secTab.sessionId
    primary.viewMode = TerminalViewMode.VT100
    splitEnabled = true
    publishActiveTerminal()
    if (!secTab.isRunning && !secTab.isStarting) {
      startTabShell(secTab, desiredCartridge)
    }
  }

  fun toggleBroadcastInput() {
    if (!splitEnabled) return
    broadcastInput = !broadcastInput
    publishActiveTerminal()
  }

  fun setSplitFocusSecondary(focusSecondary: Boolean) {
    if (!splitEnabled) return
    if (splitFocusSecondary == focusSecondary) return
    splitFocusSecondary = focusSecondary
    publishActiveTerminal()
  }

  fun selectSecondaryCartridge(cartridge: CartridgeInfo) {
    val secTab = terminalTabs.firstOrNull { it.sessionId == secondaryTabId && it.sessionId != activeTabId }
    if (secTab == null) {
      toggleSplitTerminal(cartridge.id)
      return
    }
    secTab.cartridgeId = cartridge.id
    secTab.title = cartridge.name
    splitEnabled = true
    publishActiveTerminal()
    startTabShell(secTab, cartridge)
  }

  fun resizeSecondaryTerminal(cols: Int, rows: Int) {
    val secTab = terminalTabs.firstOrNull { it.sessionId == secondaryTabId } ?: return
    if (cols == secTab.emulator.cols && rows == secTab.emulator.rows) return
    secTab.emulator.resize(cols, rows)
    secTab.ptySession?.resize(cols, rows)
    publishActiveTerminal()
  }

  fun saveCapsuleAsScript(capsule: TerminalCommandCapsule): String? {
    val target = _uiState.value.cartridges.firstOrNull { it.id == capsule.cartridgeId }
      ?: _uiState.value.activeCartridge
      ?: return null
    val slug = capsule.command
      .lowercase()
      .replace(Regex("[^a-z0-9]+"), "_")
      .trim('_')
      .take(24)
      .ifEmpty { "comando" }
    val virtualPath = "/root/cmd_${slug}.sh"
    val scriptBody = "#!/bin/sh\n# Guardado desde Cápsula Kernelia\n${capsule.command}\n"
    repository.writeFile(target, virtualPath, scriptBody)
    refreshCartridges()
    return virtualPath
  }

  fun toggleCtrl() {
    val tab = activeTab()
    tab.ctrlArmed = !tab.ctrlArmed
    publishActiveTerminal()
  }

  fun toggleAlt() {
    val tab = activeTab()
    tab.altArmed = !tab.altArmed
    publishActiveTerminal()
  }

  fun toggleShellFlavor() {
    val tab = activeTab()
    tab.preferBash = !tab.preferBash
    publishActiveTerminal()
    if (tab.isRunning || tab.isStarting) {
      startTerminal()
    }
  }

  fun adjustTerminalFontSize(deltaSp: Int) {
    val nextSize = (_uiState.value.terminal.fontSizeSp + deltaSp)
      .coerceIn(MIN_TERMINAL_FONT_SP, MAX_TERMINAL_FONT_SP)
    if (nextSize == _uiState.value.terminal.fontSizeSp) return
    prefs.edit().putInt(KEY_TERMINAL_FONT_SP, nextSize).apply()
    _uiState.update { it.copy(terminal = it.terminal.copy(fontSizeSp = nextSize)) }
  }

  fun setTerminalTheme(theme: TerminalColorTheme) {
    if (theme == _uiState.value.terminal.theme) return
    prefs.edit().putString(KEY_TERMINAL_THEME, theme.id).apply()
    _uiState.update { it.copy(terminal = it.terminal.copy(theme = theme)) }
  }

  fun resizeTerminal(cols: Int, rows: Int) {
    lastCols = cols
    lastRows = rows
    val tab = activeTab()
    if (cols == tab.emulator.cols && rows == tab.emulator.rows) return
    tab.emulator.resize(cols, rows)
    tab.ptySession?.resize(cols, rows)
    publishActiveTerminal()
  }

  fun clearTerminal() {
    val tab = activeTab()
    tab.emulator.clear()
    tab.capsules.clear()
    tab.activeCapsuleId = null
    tab.activeCapsuleSettleJob?.cancel()
    publishActiveTerminal()
  }

  private fun stopTabSession(tab: ManagedTerminalTab) {
    tab.readerJob?.cancel()
    tab.readerJob = null
    tab.xrayPollJob?.cancel()
    tab.xrayPollJob = null
    tab.activeCapsuleSettleJob?.cancel()
    tab.activeCapsuleSettleJob = null
    tab.ptySession?.close()
    tab.ptySession = null
    tab.isRunning = false
    tab.isStarting = false
    tab.packageJob?.cancel()
    tab.packageJob = null
    tab.packageSession?.close()
    tab.packageSession = null
    tab.packageTask = null
  }

  fun stopTerminalSession() {
    stopTabSession(activeTab())
    publishActiveTerminal()
  }

  // --- Files (COW) ---

  fun refreshFiles(dir: String = _uiState.value.files.currentDir) {
    val active = _uiState.value.activeCartridge ?: return
    val norm = "/" + CartridgeRepository.normalizeVirtualPath(dir)
    val entries = repository.listMergedDir(active, norm)
    _uiState.update {
      it.copy(
        files = it.files.copy(
          currentDir = norm,
          entries = entries,
          statusMessage = null,
        )
      )
    }
  }

  fun openFile(entry: VirtualFileEntry) {
    if (entry.isDirectory) {
      refreshFiles(entry.virtualPath)
      return
    }
    val active = _uiState.value.activeCartridge ?: return
    when (val res = repository.readMergedFile(active, entry.virtualPath)) {
      is VirtualReadResult.Text -> {
        _uiState.update {
          it.copy(
            files = it.files.copy(
              openFile = OpenFileEditorState(
                virtualPath = entry.virtualPath,
                content = res.content,
                origin = res.origin,
                physicalPath = res.physicalPath,
              ),
              statusMessage = null,
            )
          )
        }
      }
      is VirtualReadResult.BinaryOrError -> {
        _uiState.update {
          it.copy(files = it.files.copy(statusMessage = res.message))
        }
      }
    }
  }

  fun closeOpenFile() {
    _uiState.update { it.copy(files = it.files.copy(openFile = null)) }
  }

  fun saveOpenFile(newContent: String) {
    val active = _uiState.value.activeCartridge ?: return
    val open = _uiState.value.files.openFile ?: return
    repository.writeFile(active, open.virtualPath, newContent)
    refreshCartridges()
    closeOpenFile()
  }

  fun createEntry(name: String, isDir: Boolean) {
    val active = _uiState.value.activeCartridge ?: return
    val clean = name.trim().replace('/', '_')
    if (clean.isEmpty()) return
    val vPath = CartridgeRepository.joinVirtualPath(
      CartridgeRepository.normalizeVirtualPath(_uiState.value.files.currentDir),
      clean,
    )
    if (isDir) {
      repository.createDirectory(active, vPath)
    } else {
      repository.writeFile(active, vPath, "")
    }
    refreshCartridges()
  }

  fun deleteFileEntry(entry: VirtualFileEntry) {
    val active = _uiState.value.activeCartridge ?: return
    repository.deleteEntry(active, entry.virtualPath)
    refreshCartridges()
  }

  fun importHostUri(uri: Uri) {
    val active = _uiState.value.activeCartridge ?: return
    val currentDir = CartridgeRepository.normalizeVirtualPath(_uiState.value.files.currentDir)
    viewModelScope.launch {
      val result = runCatching {
        withContext(Dispatchers.IO) {
          val resolver = getApplication<Application>().contentResolver
          var displayName: String? = null
          resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
              val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
              if (idx >= 0) displayName = cursor.getString(idx)
            }
          }
          val safeName = (displayName ?: "archivo_${System.currentTimeMillis() % 10000}")
            .trim()
            .replace('/', '_')
            .replace('\\', '_')
            .ifEmpty { "importado.bin" }
          val bytes = resolver.openInputStream(uri)?.use { input ->
            val maxBytes = 32 * 1024 * 1024
            val raw = input.readBytes()
            require(raw.size <= maxBytes) { "Archivo supera el límite de 32 MB" }
            raw
          } ?: error("No se pudo abrir el archivo seleccionado")
          val vPath = CartridgeRepository.joinVirtualPath(currentDir, safeName)
          repository.writeBytes(active, vPath, bytes)
          vPath to bytes.size
        }
      }
      result.onSuccess { (vPath, sizeBytes) ->
        refreshCartridges()
        _uiState.update {
          it.copy(
            files = it.files.copy(
              statusMessage = "Importado $vPath ($sizeBytes B)",
            )
          )
        }
      }.onFailure { err ->
        _uiState.update {
          it.copy(
            files = it.files.copy(
              statusMessage = "Error al importar: ${err.message ?: "desconocido"}",
            )
          )
        }
      }
    }
  }

  // --- Packages (Fase 6: apk / apt / pacman over COW) ---

  private data class LoadedPackageSnapshot(
    val packageManagerReady: Boolean,
    val ecosystem: PackageEcosystem,
    val libcFlavor: LibcFlavor,
    val installed: List<InstalledApkPackage>,
    val cachedCatalog: List<CatalogApkPackage>,
    val activeRepoFilePath: String,
    val reposText: String,
    val worldText: String,
  )

  fun openPackages(cartridge: CartridgeInfo? = _uiState.value.activeCartridge) {
    val target = cartridge ?: return
    _uiState.update {
      it.copy(
        packages = it.packages.copy(
          isOpen = true,
          cartridge = target,
          isAlpineInstalled = repository.isAlpineInstalled() ||
            repository.detectPackageEcosystem(target) != PackageEcosystem.NONE,
          statusMessage = null,
        )
      )
    }
    refreshPackages(target)
  }

  fun refreshPackages(cartridge: CartridgeInfo? = _uiState.value.packages.cartridge) {
    val target = cartridge ?: return
    viewModelScope.launch {
      val snap = withContext(Dispatchers.IO) {
        val ecosystem = repository.detectPackageEcosystem(target)
        val libcFlavor = repository.detectLibcFlavor(target)
        val ready = repository.isAlpineInstalled() || ecosystem != PackageEcosystem.NONE
        val installed = repository.listInstalledPackages(target)
        val cachedCatalog = repository.listCachedCatalogPackages(target)
        val activeRepoFilePath = repository.resolveActiveRepoConfigPath(target, ecosystem)
        val reposText = repository.readRepoConfigText(target, ecosystem)
        val worldText = repository.readApkWorldRaw(target)
        LoadedPackageSnapshot(
          packageManagerReady = ready,
          ecosystem = ecosystem,
          libcFlavor = libcFlavor,
          installed = installed,
          cachedCatalog = cachedCatalog,
          activeRepoFilePath = activeRepoFilePath,
          reposText = reposText,
          worldText = worldText,
        )
      }
      _uiState.update {
        it.copy(
          packages = it.packages.copy(
            cartridge = target,
            isAlpineInstalled = snap.packageManagerReady,
            ecosystem = snap.ecosystem,
            libcFlavor = snap.libcFlavor,
            installedPackages = snap.installed,
            cachedCatalogPackages = snap.cachedCatalog,
            communityRepoEnabled = AlpinePackageParser.isCommunityRepoEnabled(snap.reposText),
            edgeTestingEnabled = AlpinePackageParser.isEdgeTestingRepoEnabled(snap.reposText),
            currentMirrorHost = AlpinePackageParser.currentMirrorHost(snap.reposText),
            activeRepoFilePath = snap.activeRepoFilePath,
            repositoriesText = snap.reposText,
            worldText = snap.worldText,
          )
        )
      }
    }
  }

  fun toggleCommunityRepo(enable: Boolean) {
    updateApkRepositories(
      transform = { current -> AlpinePackageParser.toggleCommunityRepo(current, enable) },
      notice = if (enable) "Repositorio community habilitado en el cartucho." else "Repositorio community desactivado.",
    )
  }

  fun toggleEdgeTestingRepo(enable: Boolean) {
    updateApkRepositories(
      transform = { current -> AlpinePackageParser.toggleEdgeTestingRepo(current, enable) },
      notice = if (enable) "Canal @testing (edge) habilitado." else "Canal @testing desactivado.",
    )
  }

  fun selectApkMirror(mirrorBaseUrl: String) {
    val ecosystem = _uiState.value.packages.ecosystem
    updateRepoConfig(
      transform = { current ->
        when (ecosystem) {
          PackageEcosystem.PACMAN -> AlpinePackageParser.setPacmanMirror(current, mirrorBaseUrl)
          else -> AlpinePackageParser.setApkMirror(current, mirrorBaseUrl)
        }
      },
      notice = "Mirror actualizado a ${mirrorBaseUrl.substringAfter("://").substringBefore("/")}.",
    )
  }

  fun saveRepositoriesText(rawContent: String) {
    val target = _uiState.value.packages.cartridge ?: return
    val ecosystem = _uiState.value.packages.ecosystem
    viewModelScope.launch {
      val (repoPath, updated) = withContext(Dispatchers.IO) {
        repository.saveRepoConfigText(target, ecosystem, rawContent)
        val path = repository.resolveActiveRepoConfigPath(target, ecosystem)
        path to repository.readRepoConfigText(target, ecosystem)
      }
      refreshCartridges()
      _uiState.update { state ->
        val freshCartridge = state.cartridges.firstOrNull { it.id == target.id } ?: target
        state.copy(
          packages = state.packages.copy(
            cartridge = freshCartridge,
            activeRepoFilePath = repoPath,
            repositoriesText = updated,
            communityRepoEnabled = AlpinePackageParser.isCommunityRepoEnabled(updated),
            edgeTestingEnabled = AlpinePackageParser.isEdgeTestingRepoEnabled(updated),
            currentMirrorHost = AlpinePackageParser.currentMirrorHost(updated),
            statusMessage = "Configuración guardada en $repoPath (capa COW).",
          )
        )
      }
    }
  }

  fun cleanPackageCache() {
    val target = _uiState.value.packages.cartridge ?: return
    viewModelScope.launch {
      val (ecosystem, removedCount) = withContext(Dispatchers.IO) {
        val eco = repository.detectPackageEcosystem(target)
        eco to repository.clearPackageCache(target)
      }
      val cachePath = when (ecosystem) {
        PackageEcosystem.APT -> "/var/cache/apt/archives"
        PackageEcosystem.PACMAN -> "/var/cache/pacman/pkg"
        PackageEcosystem.APK, PackageEcosystem.NONE -> "/var/cache/apk"
      }
      refreshCartridges()
      refreshPackages(target)
      _uiState.update { state ->
        state.copy(
          packages = state.packages.copy(
            statusMessage = if (removedCount > 0) {
              "Se limpiaron $removedCount archivo(s) de caché en $cachePath."
            } else {
              "No había paquetes o índices en $cachePath."
            },
          )
        )
      }
    }
  }

  private fun updateApkRepositories(
    transform: (String) -> String,
    notice: String,
  ) = updateRepoConfig(transform, notice)

  private fun updateRepoConfig(
    transform: (String) -> String,
    notice: String,
  ) {
    val target = _uiState.value.packages.cartridge ?: return
    val ecosystem = _uiState.value.packages.ecosystem
    viewModelScope.launch {
      val (repoPath, updated) = withContext(Dispatchers.IO) {
        val path = repository.resolveActiveRepoConfigPath(target, ecosystem)
        val current = repository.readRepoConfigText(target, ecosystem)
        val next = transform(current)
        repository.saveRepoConfigText(target, ecosystem, next)
        path to next
      }
      refreshCartridges()
      _uiState.update { state ->
        val freshCartridge = state.cartridges.firstOrNull { it.id == target.id } ?: target
        state.copy(
          packages = state.packages.copy(
            cartridge = freshCartridge,
            activeRepoFilePath = repoPath,
            repositoriesText = updated,
            communityRepoEnabled = AlpinePackageParser.isCommunityRepoEnabled(updated),
            edgeTestingEnabled = AlpinePackageParser.isEdgeTestingRepoEnabled(updated),
            currentMirrorHost = AlpinePackageParser.currentMirrorHost(updated),
            statusMessage = notice,
          )
        )
      }
    }
  }

  fun closePackages() {
    _uiState.update { it.copy(packages = it.packages.copy(isOpen = false, statusMessage = null)) }
  }

  fun sanitizeApkPackageTokens(raw: String): String =
    raw.trim()
      .split(Regex("\\s+"))
      .map { it.replace(Regex("[^a-zA-Z0-9._+\\-]"), "") }
      .filter { it.isNotEmpty() }
      .joinToString(" ")

  // --- COW Changes Inspector ---

  fun openCowChanges(cartridge: CartridgeInfo) {
    if (cartridge.isBase) return
    _uiState.update {
      it.copy(
        cowChanges = CowChangesUiState(
          isOpen = true,
          cartridge = cartridge,
          entries = emptyList(),
        )
      )
    }
    viewModelScope.launch {
      val entries = withContext(Dispatchers.IO) {
        repository.listUpperChanges(cartridge)
      }
      _uiState.update {
        if (!it.cowChanges.isOpen || it.cowChanges.cartridge?.id != cartridge.id) {
          it
        } else {
          it.copy(
            cowChanges = it.cowChanges.copy(
              cartridge = cartridge,
              entries = entries,
            )
          )
        }
      }
    }
  }

  fun revertCowEntry(entry: CowChangeEntry) {
    val target = _uiState.value.cowChanges.cartridge ?: return
    viewModelScope.launch {
      val updated = withContext(Dispatchers.IO) {
        repository.revertUpperEntry(target, entry.virtualPath)
        repository.listUpperChanges(target)
      }
      refreshCartridges()
      _uiState.update { state ->
        val freshCartridge = state.cartridges.firstOrNull { it.id == target.id } ?: target
        state.copy(
          cowChanges = state.cowChanges.copy(
            cartridge = freshCartridge,
            entries = updated,
          )
        )
      }
    }
  }

  fun closeCowChanges() {
    _uiState.update { it.copy(cowChanges = it.cowChanges.copy(isOpen = false)) }
  }

  // --- Fase 8: Entorno Gráfico (Display / RFB-VNC) ---

  fun refreshDisplayReadiness(cartridge: CartridgeInfo? = _uiState.value.activeCartridge) {
    val active = cartridge ?: return
    viewModelScope.launch(Dispatchers.IO) {
      val ecosystem = repository.detectPackageEcosystem(active)
      val vnc = repository.findFirstVirtualBinary(
        active,
        listOf("/usr/bin/Xvnc", "/usr/bin/Xtigervnc", "/usr/bin/x11vnc", "/usr/bin/wayvnc"),
      )
      val wm = repository.findFirstVirtualBinary(
        active,
        listOf("/usr/bin/fluxbox", "/usr/bin/openbox", "/usr/bin/xfce4-session", "/usr/bin/jwm"),
      )
      val xterm = repository.findFirstVirtualBinary(
        active,
        listOf("/usr/bin/xterm", "/usr/bin/xclock", "/usr/bin/xfce4-terminal"),
      )
      val readiness = CartridgeDisplayReadiness(
        vncServerPath = vnc,
        windowManagerPath = wm,
        xtermPath = xterm,
        plan = buildDisplayBootstrapPlan(ecosystem),
      )
      _uiState.update { it.copy(display = it.display.copy(readiness = readiness)) }
    }
  }

  fun updateDisplayConnectionConfig(host: String, port: Int, password: String) {
    _uiState.update {
      it.copy(
        display = it.display.copy(
          host = host.trim(),
          port = port.coerceIn(1, 65535),
          password = password,
        )
      )
    }
  }

  fun toggleDisplayRightClick() {
    _uiState.update {
      it.copy(display = it.display.copy(rightClickArmed = !it.display.rightClickArmed))
    }
  }

  fun connectDisplay(
    host: String = _uiState.value.display.host,
    port: Int = _uiState.value.display.port,
    password: String = _uiState.value.display.password,
  ) {
    val cleanHost = host.trim().ifEmpty { "127.0.0.1" }
    val safePort = port.coerceIn(1, 65535)
    disconnectDisplay()
    _uiState.update {
      it.copy(
        display = it.display.copy(
          host = cleanHost,
          port = safePort,
          password = password,
          status = DisplayConnectionStatus.CONNECTING,
          errorMessage = null,
          statusNote = "Conectando a $cleanHost:$safePort...",
        )
      )
    }

    val client = RfbClient(
      onFramebufferUpdate = { w, h, pixels, deltaBytes ->
        displayFramebufferPixels = pixels
        _uiState.update { state ->
          state.copy(
            display = state.display.copy(
              status = DisplayConnectionStatus.CONNECTED,
              width = w,
              height = h,
              framebufferRevision = state.display.framebufferRevision + 1L,
              bytesReceived = state.display.bytesReceived + deltaBytes,
              errorMessage = null,
            )
          )
        }
      },
      onDisconnected = { reason ->
        _uiState.update { state ->
          if (state.display.status == DisplayConnectionStatus.DISCONNECTED) {
            state
          } else {
            state.copy(
              display = state.display.copy(
                status = if (reason != null) DisplayConnectionStatus.ERROR else DisplayConnectionStatus.DISCONNECTED,
                errorMessage = reason,
                statusNote = reason ?: "Sesión gráfica cerrada",
              )
            )
          }
        }
      },
    )
    rfbClient = client

    displayReadJob = viewModelScope.launch(Dispatchers.IO) {
      val connResult = runCatching { client.connect(cleanHost, safePort, password) }
      connResult.onSuccess { info ->
        _uiState.update { state ->
          state.copy(
            display = state.display.copy(
              status = DisplayConnectionStatus.CONNECTED,
              desktopName = info.desktopName,
              width = info.width,
              height = info.height,
              errorMessage = null,
              statusNote = "Conectado a ${info.desktopName} (${info.width}×${info.height})",
            )
          )
        }
        client.runReadLoop()
      }.onFailure { err ->
        client.close()
        _uiState.update { state ->
          state.copy(
            display = state.display.copy(
              status = DisplayConnectionStatus.ERROR,
              errorMessage = err.message ?: "No se pudo conectar al servidor VNC/Xvnc",
              statusNote = null,
            )
          )
        }
      }
    }
  }

  fun disconnectDisplay() {
    displayReadJob?.cancel()
    displayReadJob = null
    rfbClient?.close()
    rfbClient = null
    _uiState.update {
      it.copy(
        display = it.display.copy(
          status = DisplayConnectionStatus.DISCONNECTED,
          errorMessage = null,
          statusNote = "Desconectado",
        )
      )
    }
  }

  fun sendDisplayPointer(buttonMask: Int, x: Int, y: Int) {
    val client = rfbClient ?: return
    val useRight = _uiState.value.display.rightClickArmed && (buttonMask and 0x01) != 0
    val effectiveMask = if (useRight) (buttonMask and 0x01.inv()) or 0x04 else buttonMask
    viewModelScope.launch(displayInputDispatcher) {
      client.sendPointerEvent(effectiveMask, x, y)
    }
    if (useRight && (buttonMask and 0x01) == 0) {
      _uiState.update { it.copy(display = it.display.copy(rightClickArmed = false)) }
    }
  }

  fun sendDisplayKeySym(keySym: Int, ctrlModified: Boolean = false) {
    val client = rfbClient ?: return
    viewModelScope.launch(displayInputDispatcher) {
      if (ctrlModified) client.sendKeyEvent(true, RfbKeySyms.XK_CONTROL_L)
      client.sendKeyEvent(true, keySym)
      client.sendKeyEvent(false, keySym)
      if (ctrlModified) client.sendKeyEvent(false, RfbKeySyms.XK_CONTROL_L)
    }
  }

  fun sendDisplayText(raw: String) {
    val client = rfbClient ?: return
    if (raw.isEmpty()) return
    viewModelScope.launch(displayInputDispatcher) {
      for (ch in raw) {
        val sym = RfbKeySyms.charToKeySym(ch)
        client.sendKeyEvent(true, sym)
        client.sendKeyEvent(false, sym)
      }
    }
  }

  fun launchCartridgeXvncAndConnect(cartridge: CartridgeInfo? = _uiState.value.activeCartridge) {
    val target = cartridge ?: return
    val plan = buildDisplayBootstrapPlan(repository.detectPackageEcosystem(target))
    runCommandInTerminal(target, plan.launchCommand)
    _uiState.update {
      it.copy(
        display = it.display.copy(
          status = DisplayConnectionStatus.CONNECTING,
          statusNote = "Lanzando Xvnc :1 en ${target.id}...",
          errorMessage = null,
        )
      )
    }
    viewModelScope.launch {
      delay(1500)
      connectDisplay(host = "127.0.0.1", port = 5901, password = _uiState.value.display.password)
    }
  }

  // --- Diagnostics ---

  fun runDiagnostics() {
    if (_uiState.value.isProbing) return
    _uiState.update { it.copy(isProbing = true) }
    viewModelScope.launch {
      val report = withContext(Dispatchers.IO) {
        DeviceDiagnostics.collect(getApplication(), repository.busyboxPathInRootfs())
      }
      _uiState.update {
        it.copy(diagnosticReport = report, isProbing = false)
      }
    }
  }

  override fun onCleared() {
    super.onCleared()
    rfbClient?.close()
    terminalTabs.forEach { stopTabSession(it) }
  }

  companion object {
    const val MIN_TERMINAL_FONT_SP = 10
    const val DEFAULT_TERMINAL_FONT_SP = 13
    const val MAX_TERMINAL_FONT_SP = 18
    private const val PREFS_NAME = "kernelia_prefs"
    private const val KEY_TERMINAL_FONT_SP = "terminal_font_sp"
    private const val KEY_TERMINAL_THEME = "terminal_theme"
  }
}
