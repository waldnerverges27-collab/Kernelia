package com.example.pty

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

interface PtySession {
  val mode: ShellEngineMode
  val launchReport: LaunchReport?
  val exePath: String
  val isAlive: Boolean

  fun readChunk(maxBytes: Int = 4096): ByteArray?
  fun writeBytes(data: ByteArray): Int
  fun resize(cols: Int, rows: Int)
  fun close()
}

class NativeKptySession(
  override val mode: ShellEngineMode,
  override val launchReport: LaunchReport,
  override val exePath: String,
) : PtySession {
  private val closed = AtomicBoolean(false)
  private val fd = launchReport.masterFd
  private val pid = launchReport.pid

  override val isAlive: Boolean
    get() = !closed.get() && fd >= 0

  override fun readChunk(maxBytes: Int): ByteArray? {
    if (closed.get() || fd < 0) return null
    return KptyNative.nativeReadPty(fd, maxBytes)
  }

  override fun writeBytes(data: ByteArray): Int {
    if (closed.get() || fd < 0) return -1
    return KptyNative.nativeWritePty(fd, data)
  }

  override fun resize(cols: Int, rows: Int) {
    if (!closed.get() && fd >= 0) {
      KptyNative.nativeResizePty(fd, cols, rows)
    }
  }

  override fun close() {
    if (closed.compareAndSet(false, true)) {
      KptyNative.nativeClosePty(fd, pid)
    }
  }
}

class FallbackProcessSession(
  private val process: Process,
  override val exePath: String,
  override val launchReport: LaunchReport?,
) : PtySession {
  private val closed = AtomicBoolean(false)
  private val input: InputStream = process.inputStream
  private val output: OutputStream = process.outputStream

  override val mode: ShellEngineMode = ShellEngineMode.PROCESS_FALLBACK

  override val isAlive: Boolean
    get() = !closed.get() && runCatching { process.isAlive }.getOrDefault(false)

  override fun readChunk(maxBytes: Int): ByteArray? {
    if (closed.get()) return null
    return try {
      val buf = ByteArray(maxBytes)
      val n = input.read(buf)
      if (n <= 0) null else buf.copyOf(n)
    } catch (_: Exception) {
      null
    }
  }

  override fun writeBytes(data: ByteArray): Int {
    if (closed.get()) return -1
    return try {
      output.write(data)
      output.flush()
      data.size
    } catch (_: Exception) {
      -1
    }
  }

  override fun resize(cols: Int, rows: Int) {
    // Pipes do not have TIOCSWINSZ; best-effort stty/env update is avoided to not pollute input.
  }

  override fun close() {
    if (closed.compareAndSet(false, true)) {
      runCatching { output.close() }
      runCatching { input.close() }
      runCatching { process.destroy() }
    }
  }
}

interface ShellLauncher {
  fun launch(
    preferredExecutable: String,
    cwd: String,
    env: Map<String, String>,
    cols: Int,
    rows: Int,
    allowFallbackShell: Boolean = true,
    extraArgs: List<String> = emptyList(),
    asInteractiveShell: Boolean = true,
    virtualExePath: String? = null,
  ): ShellLaunchOutcome
}

sealed interface ShellLaunchOutcome {
  data class Connected(
    val session: PtySession,
    val primaryAttemptReport: LaunchReport?,
    val notice: String? = null,
  ) : ShellLaunchOutcome

  data class Failed(
    val reason: String,
    val report: LaunchReport?,
  ) : ShellLaunchOutcome
}

class AndroidShellLauncher(
  private val nativeLibDir: String? = null,
) : ShellLauncher {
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
    val workDir = File(cwd).takeIf { it.exists() && it.isDirectory } ?: File("/")
    val envArray = env.entries.map { "${it.key}=${it.value}" }.toTypedArray()
    val kexecExePath = nativeLibDir?.let { File(it, "libkexec.so").absolutePath }

    var primaryReport: LaunchReport? = null

    if (KptyNative.isLoaded && File(preferredExecutable).exists()) {
      val prefFile = File(preferredExecutable)
      val resolvedPref = runCatching { prefFile.canonicalFile }.getOrDefault(prefFile)
      val isBusyboxNativeLib = preferredExecutable.endsWith("libbusybox.so")
      val isCartridgeElf = !preferredExecutable.startsWith("/system/") &&
        !isBusyboxNativeLib &&
        Arm64ElfBuilder.isElf64Aarch64(resolvedPref)

      val launchExe: String
      val argv: Array<String>
      val mode: ShellEngineMode

      if (isCartridgeElf && kexecExePath != null && File(kexecExePath).exists()) {
        launchExe = kexecExePath
        val prefixArgs = if (!virtualExePath.isNullOrBlank()) {
          arrayOf(kexecExePath, "--kexec-bin", resolvedPref.absolutePath, "--kexec-vpath", virtualExePath, "--")
        } else {
          arrayOf(kexecExePath, resolvedPref.absolutePath)
        }
        val guestArgs = when {
          extraArgs.isNotEmpty() -> {
            if (!virtualExePath.isNullOrBlank()) arrayOf(virtualExePath) + extraArgs.toTypedArray()
            else extraArgs.toTypedArray()
          }
          !asInteractiveShell -> {
            if (!virtualExePath.isNullOrBlank()) arrayOf(virtualExePath)
            else emptyArray()
          }
          resolvedPref.name.contains("busybox", ignoreCase = true) ->
            arrayOf("sh", "-il")
          else -> {
            if (!virtualExePath.isNullOrBlank()) arrayOf(virtualExePath, "-il")
            else arrayOf("-il")
          }
        }
        argv = prefixArgs + guestArgs
        mode = ShellEngineMode.KPTY_KEXEC_USERLAND
      } else {
        launchExe = preferredExecutable
        argv = if (isBusyboxNativeLib) arrayOf("/bin/sh", "-il") else arrayOf(preferredExecutable, "-i")
        mode = if (isBusyboxNativeLib) ShellEngineMode.KPTY_BUSYBOX else ShellEngineMode.KPTY_SYSTEM_SH
      }

      val json = KptyNative.nativeLaunchPty(
        exePath = launchExe,
        cwd = workDir.absolutePath,
        argv = argv,
        envp = envArray,
        cols = cols,
        rows = rows,
      )
      val rep = LaunchReport.fromJson(json)
      primaryReport = rep
      if (rep.isSuccess) {
        return ShellLaunchOutcome.Connected(
          session = NativeKptySession(mode, rep, launchExe),
          primaryAttemptReport = rep,
        )
      }
    }

    if (!allowFallbackShell) {
      return ShellLaunchOutcome.Failed(
        reason = primaryReport?.summaryError() ?: (KptyNative.loadError ?: "Ejecutable no disponible: $preferredExecutable"),
        report = primaryReport,
      )
    }

    // Try native PTY with /system/bin/sh if preferred executable was missing or failed
    val systemSh = "/system/bin/sh"
    if (KptyNative.isLoaded && preferredExecutable != systemSh && File(systemSh).exists()) {
      val json = KptyNative.nativeLaunchPty(
        exePath = systemSh,
        cwd = workDir.absolutePath,
        argv = arrayOf(systemSh, "-i"),
        envp = envArray,
        cols = cols,
        rows = rows,
      )
      val rep = LaunchReport.fromJson(json)
      if (rep.isSuccess) {
        val notice = if (primaryReport != null) {
          "BusyBox nativo falló (${primaryReport.summaryError()}); ejecutando /system/bin/sh en PTY."
        } else {
          "libbusybox.so no está empaquetado; ejecutando /system/bin/sh en PTY nativo."
        }
        return ShellLaunchOutcome.Connected(
          session = NativeKptySession(ShellEngineMode.KPTY_SYSTEM_SH, rep, systemSh),
          primaryAttemptReport = primaryReport ?: rep,
          notice = notice,
        )
      }
      if (primaryReport == null) primaryReport = rep
    }

    // Final fallback: ProcessBuilder /system/bin/sh (works on Android & JVM hosts)
    return try {
      val pb = ProcessBuilder(systemSh)
      pb.directory(workDir)
      pb.redirectErrorStream(true)
      pb.environment().putAll(env)
      val proc = pb.start()
      val notice = primaryReport?.let {
        "KPTY devolvió ${it.summaryError()}; conectado vía ProcessBuilder (/system/bin/sh)."
      } ?: "Ejecutando vía ProcessBuilder (/system/bin/sh)."
      ShellLaunchOutcome.Connected(
        session = FallbackProcessSession(proc, systemSh, primaryReport),
        primaryAttemptReport = primaryReport,
        notice = notice,
      )
    } catch (e: Exception) {
      ShellLaunchOutcome.Failed(
        reason = primaryReport?.summaryError() ?: (e.message ?: "No se pudo abrir shell"),
        report = primaryReport,
      )
    }
  }
}
