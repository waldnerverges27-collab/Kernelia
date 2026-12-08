package com.example.pty

object KptyNative {
  val isLoaded: Boolean
  val loadError: String?

  init {
    var loaded = false
    var err: String? = null
    try {
      System.loadLibrary("kpty")
      loaded = true
    } catch (t: UnsatisfiedLinkError) {
      err = t.message ?: "No se pudo cargar libkpty.so"
    } catch (t: SecurityException) {
      err = t.message ?: "Seguridad bloqueó libkpty.so"
    }
    isLoaded = loaded
    loadError = err
  }

  external fun nativeLaunchPty(
    exePath: String,
    cwd: String,
    argv: Array<String>,
    envp: Array<String>,
    cols: Int,
    rows: Int,
  ): String

  external fun nativeReadPty(fd: Int, maxBytes: Int): ByteArray?

  external fun nativeWritePty(fd: Int, data: ByteArray): Int

  external fun nativeResizePty(fd: Int, cols: Int, rows: Int): Int

  external fun nativeClosePty(fd: Int, pid: Int)

  external fun nativeWaitPidStatus(pid: Int): String

  external fun nativeProbeExec(targetPath: String): String

  external fun nativeProbeMemExec(filesDir: String): String
}
