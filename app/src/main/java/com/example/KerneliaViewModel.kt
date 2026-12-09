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
import com.example.pty.AndroidShellLauncher
import com.example.pty.DeviceDiagnosticReport
import com.example.pty.DeviceDiagnostics
import com.example.pty.LaunchReport
import com.example.pty.PtySession
import com.example.pty.ShellEngineMode
import com.example.pty.ShellLaunchOutcome
import com.example.pty.ShellLauncher
import com.example.terminal.TerminalSnapshot
import com.example.terminal.Vt100Emulator
import com.example.cartridge.AlpinePackageParser
import com.example.cartridge.InstalledApkPackage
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
import java.nio.charset.StandardCharsets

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
  val installedPackages: List<InstalledApkPackage> = emptyList(),
  val communityRepoEnabled: Boolean = false,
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
  val diagnosticReport: DeviceDiagnosticReport? = null,
  val isProbing: Boolean = false,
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

  private val emulator = Vt100Emulator(initialCols = 52, initialRows = 24)
  private val inputDispatcher = Dispatchers.IO.limitedParallelism(1)
  private var activeSession: PtySession? = null
  private var readerJob: Job? = null

  private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val _uiState = MutableStateFlow(
    KerneliaUiState(
      terminal = TerminalUiState(
        fontSizeSp = prefs.getInt(KEY_TERMINAL_FONT_SP, DEFAULT_TERMINAL_FONT_SP)
          .coerceIn(MIN_TERMINAL_FONT_SP, MAX_TERMINAL_FONT_SP),
      )
    )
  )
  val uiState: StateFlow<KerneliaUiState> = _uiState.asStateFlow()

  init {
    refreshCartridges()
    runDiagnostics()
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

  fun selectCartridge(id: String) {
    _uiState.update { state ->
      val target = state.cartridges.firstOrNull { it.id == id }
      val bashAvailable = target?.let { repository.hasBashInstalled(it) } ?: false
      state.copy(
        activeCartridgeId = id,
        terminal = state.terminal.copy(hasBashAvailable = bashAvailable),
      )
    }
    refreshFiles("/")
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
    repository.deleteClone(cartridge)
    refreshCartridges()
  }

  // --- Terminal ---

  fun startTerminal(
    cartridge: CartridgeInfo? = _uiState.value.activeCartridge,
    initialCommand: String? = null,
  ) {
    val target = cartridge ?: return
    if (target.id != _uiState.value.activeCartridgeId) {
      selectCartridge(target.id)
    }

    stopTerminalSession()
    emulator.clear()
    _uiState.update {
      it.copy(
        terminal = it.terminal.copy(
          isStarting = true,
          isRunning = false,
          errorReason = null,
          notice = null,
          snapshot = emulator.snapshot(),
        )
      )
    }

    viewModelScope.launch {
      val preferBash = _uiState.value.terminal.preferBash
      val preferred = repository.preferredShellExecutable(target, preferBash = preferBash)
      val bashSelected = preferBash && preferred.endsWith("/bash")
      val cwd = repository.resolveWorkingDir(target)
      val env = repository.buildEnvironment(target).toMutableMap().apply {
        put("SHELL", if (bashSelected) "/bin/bash" else "/bin/sh")
      }
      val cols = emulator.cols
      val rows = emulator.rows

      val outcome = withContext(Dispatchers.IO) {
        launcher.launch(
          preferredExecutable = preferred,
          cwd = cwd,
          env = env,
          cols = cols,
          rows = rows,
          allowFallbackShell = true,
          asInteractiveShell = true,
          virtualExePath = if (bashSelected) "/bin/bash" else null,
        )
      }

      when (outcome) {
        is ShellLaunchOutcome.Connected -> {
          activeSession = outcome.session
          val banner = buildString {
            append("\u001b[1;32mKernelia\u001b[0m · cartucho=\u001b[36m${target.id}\u001b[0m\r\n")
            append("Motor: ${outcome.session.mode.label}\r\n")
            if (outcome.notice != null) {
              append("\u001b[33mAviso: ${outcome.notice}\u001b[0m\r\n")
            }
            append("\r\n")
          }
          emulator.feedText(banner)
          _uiState.update {
            it.copy(
              terminal = it.terminal.copy(
                isStarting = false,
                isRunning = true,
                mode = outcome.session.mode,
                executablePath = outcome.session.exePath,
                notice = outcome.notice,
                errorReason = null,
                launchReport = outcome.primaryAttemptReport,
                snapshot = emulator.snapshot(),
              )
            )
          }
          startReaderLoop(outcome.session)
          if (!initialCommand.isNullOrBlank()) {
            sendInput("$initialCommand\r")
          }
        }
        is ShellLaunchOutcome.Failed -> {
          emulator.feedText("\u001b[1;31mError al iniciar terminal:\u001b[0m ${outcome.reason}\r\n")
          _uiState.update {
            it.copy(
              terminal = it.terminal.copy(
                isStarting = false,
                isRunning = false,
                errorReason = outcome.reason,
                launchReport = outcome.report,
                snapshot = emulator.snapshot(),
              )
            )
          }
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

    stopTerminalSession()
    emulator.clear()
    _uiState.update {
      it.copy(
        terminal = it.terminal.copy(
          isStarting = true,
          isRunning = false,
          errorReason = null,
          notice = "Ejecutando ${entry.virtualPath} vía libkexec.so",
          snapshot = emulator.snapshot(),
        )
      )
    }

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
          cols = emulator.cols,
          rows = emulator.rows,
          allowFallbackShell = false,
          extraArgs = args,
          asInteractiveShell = false,
          virtualExePath = entry.virtualPath,
        )
      }
      when (outcome) {
        is ShellLaunchOutcome.Connected -> {
          activeSession = outcome.session
          emulator.feedText("\u001b[1;36mkexec\u001b[0m -> ${entry.virtualPath}\r\n\r\n")
          _uiState.update {
            it.copy(
              terminal = it.terminal.copy(
                isStarting = false,
                isRunning = true,
                mode = outcome.session.mode,
                executablePath = outcome.session.exePath,
                notice = outcome.notice ?: "Ejecutado vía kexec (${entry.virtualPath})",
                errorReason = null,
                launchReport = outcome.primaryAttemptReport,
                snapshot = emulator.snapshot(),
              )
            )
          }
          startReaderLoop(outcome.session)
        }
        is ShellLaunchOutcome.Failed -> {
          emulator.feedText("\u001b[1;31mError kexec:\u001b[0m ${outcome.reason}\r\n")
          _uiState.update {
            it.copy(
              terminal = it.terminal.copy(
                isStarting = false,
                isRunning = false,
                errorReason = outcome.reason,
                launchReport = outcome.report,
                snapshot = emulator.snapshot(),
              )
            )
          }
        }
      }
    }
  }

  fun runScriptVirtualPath(virtualPath: String) {
    val target = _uiState.value.activeCartridge ?: return
    val quoted = "'" + virtualPath.replace("'", "'\"'\"'") + "'"
    runCommandInTerminal(target, "chmod +x $quoted 2>/dev/null; $quoted")
  }

  private fun startReaderLoop(session: PtySession) {
    val dirtySignal = Channel<Unit>(Channel.CONFLATED)
    readerJob = viewModelScope.launch(Dispatchers.IO) {
      val publisherJob = launch {
        for (ignored in dirtySignal) {
          val snap = emulator.snapshot()
          _uiState.update { it.copy(terminal = it.terminal.copy(snapshot = snap)) }
          delay(16)
        }
      }
      try {
        while (isActive && session.isAlive) {
          val chunk = session.readChunk(4096) ?: break
          emulator.feedBytes(chunk)
          dirtySignal.trySend(Unit)
        }
      } finally {
        dirtySignal.close()
        publisherJob.join()
      }
      emulator.feedText("\r\n\u001b[33m[Sesión finalizada]\u001b[0m\r\n")
      val snap = emulator.snapshot()
      _uiState.update {
        it.copy(terminal = it.terminal.copy(isRunning = false, snapshot = snap))
      }
      refreshCartridges()
    }
  }

  fun runCommandInTerminal(
    cartridge: CartridgeInfo? = _uiState.value.activeCartridge,
    command: String,
  ) {
    val target = cartridge ?: return
    val currentActive = _uiState.value.activeCartridgeId
    val running = _uiState.value.terminal.isRunning && activeSession != null && target.id == currentActive
    if (running) {
      sendInput("$command\r")
    } else {
      startTerminal(target, initialCommand = command)
    }
  }

  fun sendInput(raw: String) {
    val session = activeSession ?: return
    val state = _uiState.value.terminal
    val bytes = if (state.ctrlArmed && raw.length == 1) {
      val ch = raw[0].uppercaseChar()
      if (ch in '@'..'_' || ch in 'A'..'Z') {
        byteArrayOf((ch.code and 0x1F).toByte())
      } else {
        raw.toByteArray(StandardCharsets.UTF_8)
      }
    } else if (state.altArmed) {
      byteArrayOf(0x1B) + raw.toByteArray(StandardCharsets.UTF_8)
    } else {
      raw.toByteArray(StandardCharsets.UTF_8)
    }

    if (state.ctrlArmed || state.altArmed) {
      _uiState.update { it.copy(terminal = it.terminal.copy(ctrlArmed = false, altArmed = false)) }
    }

    viewModelScope.launch(inputDispatcher) {
      session.writeBytes(bytes)
    }
  }

  fun toggleCtrl() {
    _uiState.update { it.copy(terminal = it.terminal.copy(ctrlArmed = !it.terminal.ctrlArmed)) }
  }

  fun toggleAlt() {
    _uiState.update { it.copy(terminal = it.terminal.copy(altArmed = !it.terminal.altArmed)) }
  }

  fun toggleShellFlavor() {
    val nextPreferBash = !_uiState.value.terminal.preferBash
    _uiState.update { it.copy(terminal = it.terminal.copy(preferBash = nextPreferBash)) }
    if (_uiState.value.terminal.isRunning || _uiState.value.terminal.isStarting) {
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

  fun resizeTerminal(cols: Int, rows: Int) {
    if (cols == emulator.cols && rows == emulator.rows) return
    emulator.resize(cols, rows)
    activeSession?.resize(cols, rows)
    _uiState.update {
      it.copy(terminal = it.terminal.copy(snapshot = emulator.snapshot()))
    }
  }

  fun clearTerminal() {
    emulator.clear()
    _uiState.update {
      it.copy(terminal = it.terminal.copy(snapshot = emulator.snapshot()))
    }
  }

  fun stopTerminalSession() {
    readerJob?.cancel()
    readerJob = null
    activeSession?.close()
    activeSession = null
    _uiState.update { it.copy(terminal = it.terminal.copy(isRunning = false, isStarting = false)) }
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

  // --- Packages (Fase 6: apk-tools over COW) ---

  fun openPackages(cartridge: CartridgeInfo? = _uiState.value.activeCartridge) {
    val target = cartridge ?: return
    _uiState.update {
      it.copy(
        packages = it.packages.copy(
          isOpen = true,
          cartridge = target,
          isAlpineInstalled = repository.isAlpineInstalled(),
        )
      )
    }
    refreshPackages(target)
  }

  fun refreshPackages(cartridge: CartridgeInfo? = _uiState.value.packages.cartridge) {
    val target = cartridge ?: return
    viewModelScope.launch {
      val (installedReady, pkgs, communityEnabled) = withContext(Dispatchers.IO) {
        val ready = repository.isAlpineInstalled()
        val installed = repository.listInstalledPackages(target)
        val reposText = repository.readApkRepositories(target)
        Triple(ready, installed, AlpinePackageParser.isCommunityRepoEnabled(reposText))
      }
      _uiState.update {
        it.copy(
          packages = it.packages.copy(
            cartridge = target,
            isAlpineInstalled = installedReady,
            installedPackages = pkgs,
            communityRepoEnabled = communityEnabled,
          )
        )
      }
    }
  }

  fun toggleCommunityRepo(enable: Boolean) {
    val target = _uiState.value.packages.cartridge ?: return
    viewModelScope.launch {
      val communityEnabled = withContext(Dispatchers.IO) {
        val current = repository.readApkRepositories(target)
        val updated = AlpinePackageParser.toggleCommunityRepo(current, enable)
        repository.saveApkRepositories(target, updated)
        AlpinePackageParser.isCommunityRepoEnabled(updated)
      }
      refreshCartridges()
      _uiState.update { state ->
        val freshCartridge = state.cartridges.firstOrNull { it.id == target.id } ?: target
        state.copy(
          packages = state.packages.copy(
            cartridge = freshCartridge,
            communityRepoEnabled = communityEnabled,
          )
        )
      }
    }
  }

  fun closePackages() {
    _uiState.update { it.copy(packages = it.packages.copy(isOpen = false)) }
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
    viewModelScope.launch {
      val entries = withContext(Dispatchers.IO) {
        repository.listUpperChanges(cartridge)
      }
      _uiState.update {
        it.copy(
          cowChanges = CowChangesUiState(
            isOpen = true,
            cartridge = cartridge,
            entries = entries,
          )
        )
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
    stopTerminalSession()
  }

  companion object {
    const val MIN_TERMINAL_FONT_SP = 10
    const val DEFAULT_TERMINAL_FONT_SP = 13
    const val MAX_TERMINAL_FONT_SP = 18
    private const val PREFS_NAME = "kernelia_prefs"
    private const val KEY_TERMINAL_FONT_SP = "terminal_font_sp"
  }
}
