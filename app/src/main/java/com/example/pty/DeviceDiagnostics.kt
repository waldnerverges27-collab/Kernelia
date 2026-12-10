package com.example.pty

import android.content.Context
import android.os.Build
import android.system.Os
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DeviceDiagnostics {

  fun collect(context: Context, busyboxSymlinkPath: File? = null): DeviceDiagnosticReport {
    val appInfo = context.applicationInfo
    val nativeLibDir = appInfo.nativeLibraryDir ?: context.filesDir.absolutePath
    val filesDir = context.filesDir.absolutePath

    val binaries = mutableListOf<BinaryInspection>()
    val candidates = buildList {
      add("libkpty.so" to File(nativeLibDir, "libkpty.so"))
      add("libkexec.so (nativeLibraryDir)" to File(nativeLibDir, "libkexec.so"))
      add("libkprobe_exec.so (nativeLibraryDir)" to File(nativeLibDir, "libkprobe_exec.so"))
      add("libbusybox.so (nativeLibraryDir)" to File(nativeLibDir, "libbusybox.so"))
      if (busyboxSymlinkPath != null) {
        add("rootfs/bin/busybox" to busyboxSymlinkPath)
        val rootfsDir = busyboxSymlinkPath.parentFile?.parentFile
        if (rootfsDir != null) {
          add("rootfs/lib/ld-musl-aarch64.so.1" to File(rootfsDir, "lib/ld-musl-aarch64.so.1"))
        }
      }
      add("/system/bin/sh" to File("/system/bin/sh"))
    }
    candidates.forEach { (label, file) ->
      binaries.add(inspectBinary(label, file))
    }

    val probes = mutableListOf<ProbeTargetResult>()
    var memExecProbes: List<MemExecProbeEntry> = emptyList()
    var ptyRoundtrip = "No disponible (libkpty.so no cargada)"
    var nativeBinRoundtrip = "No disponible (libkpty.so no cargada)"
    var userlandElfRoundtrip = "No disponible (libkpty.so no cargada)"
    var alpineBusyboxPtInterp = "Alpine no instalado"
    var alpineCowAndApk = "Alpine no instalado"
    if (KptyNative.isLoaded) {
      probes.add(runProbe("1. /system/bin/sh", "/system/bin/sh"))

      val kprobeFile = File(nativeLibDir, "libkprobe_exec.so")
      if (kprobeFile.exists()) {
        probes.add(runProbe("2a. libkprobe_exec.so (nativeLibraryDir)", kprobeFile.absolutePath))
        nativeBinRoundtrip = runNativeBinaryRoundtripProbe(kprobeFile.absolutePath, filesDir)
      } else {
        probes.add(
          ProbeTargetResult(
            label = "2a. libkprobe_exec.so (nativeLibraryDir)",
            path = kprobeFile.absolutePath,
            report = null,
            note = "No encontrado en nativeLibraryDir.",
          )
        )
        nativeBinRoundtrip = "libkprobe_exec.so ausente"
      }

      val busyboxFile = File(nativeLibDir, "libbusybox.so")
      if (busyboxFile.exists()) {
        probes.add(runProbe("2b. libbusybox.so (nativeLibraryDir)", busyboxFile.absolutePath))
      } else {
        probes.add(
          ProbeTargetResult(
            label = "2b. libbusybox.so (nativeLibraryDir)",
            path = busyboxFile.absolutePath,
            report = null,
            note = "No encontrado en nativeLibraryDir (APK actual sin libbusybox.so precompilado).",
          )
        )
      }

      // Probe executing a script/binary in filesDir to directly demonstrate app_data_file noexec/SELinux
      val probeFile = File(context.filesDir, "kernelia_exec_probe.sh")
      runCatching {
        probeFile.writeText("#!/system/bin/sh\nexit 0\n")
        probeFile.setExecutable(true, false)
      }
      probes.add(runProbe("3. Probe en filesDir (app_data_file)", probeFile.absolutePath))
      ptyRoundtrip = runPtyRoundtripProbe(filesDir)
      memExecProbes = runCatching {
        MemExecProbeEntry.listFromJson(KptyNative.nativeProbeMemExec(filesDir))
      }.getOrDefault(emptyList())

      val kexecFile = File(nativeLibDir, "libkexec.so")
      userlandElfRoundtrip = if (kexecFile.exists() && Build.SUPPORTED_ABIS.contains("arm64-v8a")) {
        runUserlandElfProbe(kexecFile.absolutePath, context.filesDir)
      } else if (!kexecFile.exists()) {
        "libkexec.so no encontrado en nativeLibraryDir"
      } else {
        "Requiere ABI arm64-v8a"
      }

      val rootfsDir = busyboxSymlinkPath?.parentFile?.parentFile
      val muslFile = rootfsDir?.let { File(it, "lib/ld-musl-aarch64.so.1") }
      if (kexecFile.exists() &&
        Build.SUPPORTED_ABIS.contains("arm64-v8a") &&
        busyboxSymlinkPath != null &&
        busyboxSymlinkPath.exists() &&
        muslFile != null &&
        muslFile.exists() &&
        Arm64ElfBuilder.isElf64Aarch64(busyboxSymlinkPath)
      ) {
        alpineBusyboxPtInterp = runAlpineBusyboxPtInterpProbe(
          kexecPath = kexecFile.absolutePath,
          busyboxPath = busyboxSymlinkPath.absolutePath,
          rootfsDir = rootfsDir,
        )
        alpineCowAndApk = runAlpineCowAndApkProbe(
          kexecPath = kexecFile.absolutePath,
          busyboxPath = busyboxSymlinkPath.absolutePath,
          rootfsDir = rootfsDir,
          filesDir = context.filesDir,
        )
      }
    } else {
      probes.add(
        ProbeTargetResult(
          label = "Motor nativo kpty",
          path = "$nativeLibDir/libkpty.so",
          report = null,
          note = "No cargado: ${KptyNative.loadError ?: "entorno JVM/emulador sin JNI"}",
        )
      )
    }

    val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
    return DeviceDiagnosticReport(
      timestampIso = fmt.format(Date()),
      deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
      androidRelease = Build.VERSION.RELEASE ?: "?",
      sdkInt = Build.VERSION.SDK_INT,
      targetSdk = appInfo.targetSdkVersion,
      abis = Build.SUPPORTED_ABIS.toList(),
      nativeLibLoaded = KptyNative.isLoaded,
      nativeLibError = KptyNative.loadError,
      nativeLibDir = nativeLibDir,
      filesDir = filesDir,
      selinuxDomain = readFirstLine("/proc/self/attr/current") ?: "no legible",
      selinuxEnforce = readFirstLine("/sys/fs/selinux/enforce") ?: "no legible",
      dataMountFlags = readDataMountFlags(),
      binaries = binaries,
      probes = probes,
      memExecProbes = memExecProbes,
      ptyRoundtripResult = ptyRoundtrip,
      nativeBinRoundtripResult = nativeBinRoundtrip,
      userlandElfRoundtripResult = userlandElfRoundtrip,
      alpineBusyboxPtInterpResult = alpineBusyboxPtInterp,
      alpineCowAndApkProbeResult = alpineCowAndApk,
    )
  }

  private fun runAlpineBusyboxPtInterpProbe(
    kexecPath: String,
    busyboxPath: String,
    rootfsDir: File,
  ): String {
    return try {
      val json = KptyNative.nativeLaunchPty(
        exePath = kexecPath,
        cwd = rootfsDir.absolutePath,
        argv = arrayOf(
          kexecPath,
          busyboxPath,
          "sh",
          "-c",
          "cat /etc/alpine-release && (apk --version 2>&1 || true) && /bin/echo KERNELIA_ALPINE_PT_INTERP_OK",
        ),
        envp = arrayOf(
          "TERM=xterm-256color",
          "HOME=/root",
          "KERNELIA_ROOT=${rootfsDir.absolutePath}",
          "KERNELIA_FAKE_ROOT=1",
          "KERNELIA_KEXEC_TRACE=1",
          "PATH=/bin:/usr/bin:/sbin:/usr/sbin:/system/bin",
        ),
        cols = 80,
        rows = 24,
      )
      val report = LaunchReport.fromJson(json)
      if (!report.isSuccess) {
        return "Fallo al lanzar Alpine busybox vía kexec: ${report.summaryError()}"
      }
      val sb = StringBuilder()
      var chunks = 0
      while (chunks < 16) {
        val data = KptyNative.nativeReadPty(report.masterFd, 2048) ?: break
        sb.append(data.decodeToString())
        chunks++
        if (sb.contains("KERNELIA_ALPINE_PT_INTERP_OK")) break
      }
      val waitStatus = KptyNative.nativeWaitPidStatus(report.pid)
      KptyNative.nativeClosePty(report.masterFd, report.pid)
      val out = sb.toString().replace("\r", "").trim().replace("\n", " | ")
      if (sb.contains("KERNELIA_ALPINE_PT_INTERP_OK")) {
        "OK -> $out"
      } else if (out.isEmpty()) {
        "PTY abierto (pid=${report.pid}, $waitStatus) sin salida"
      } else {
        "Salida sin OK (pid=${report.pid}, $waitStatus) -> $out"
      }
    } catch (t: Throwable) {
      "Excepción Alpine kexec: ${t.message}"
    }
  }

  private fun runAlpineCowAndApkProbe(
    kexecPath: String,
    busyboxPath: String,
    rootfsDir: File,
    filesDir: File,
  ): String {
    val tempUpper = File(filesDir, "kernelia_diag_cow_upper")
    tempUpper.deleteRecursively()
    tempUpper.mkdirs()
    val probeScript = """
      set -e
      test "${'$'}(id -u)" = "0"
      test "${'$'}(id -un 2>/dev/null || echo root)" = "root"
      if command -v stat >/dev/null 2>&1; then
        test "${'$'}(stat -c %u /etc)" = "0"
      fi
      test -n "${'$'}(readlink /proc/self/exe 2>/dev/null || true)"
      cd /etc && test "${'$'}(pwd)" = "/etc"
      cd /etc/apk/.. && test "${'$'}(pwd)" = "/etc"
      cd /etc/. && test "${'$'}(pwd)" = "/etc"
      if command -v realpath >/dev/null 2>&1; then
        test "${'$'}(realpath /bin/sh)" = "/bin/busybox"
      fi
      echo "cow-test" > /tmp/k_cow_probe
      ln /tmp/k_cow_probe /tmp/k_cow_hardlink
      test "${'$'}(cat /tmp/k_cow_hardlink)" = "cow-test"
      rm -f /tmp/k_cow_hardlink /tmp/k_cow_probe
      echo "clon-diag" > /etc/hostname
      test "${'$'}(uname -n)" = "clon-diag"
      grep -q '^cpu ' /proc/stat
      grep -q '^MemTotal:' /proc/meminfo
      grep -qi 'processor' /proc/cpuinfo
      grep -q 'rootfs' /proc/mounts
      test -r /proc/uptime
      if command -v stat >/dev/null 2>&1; then
        stat /proc/uptime >/dev/null
      fi
      mkdir -p /tmp/k_rmdir_test && echo x > /tmp/k_rmdir_test/f && rm -rf /tmp/k_rmdir_test
      mkdir -p /etc/apk_opq_test && touch /etc/apk_opq_test/a && rm -rf /etc/apk_opq_test && mkdir -p /etc/apk_opq_test
      ! ls -a /etc/apk_opq_test | grep -q '\.wh\.'
      rm -rf /etc/apk_opq_test
      (cd /tmp && echo live > k_live_ls && ls -a | grep -q k_live_ls && rm -f k_live_ls)
      chroot / true
      rm -f /etc/hosts
      apk --version >/dev/null
      apk info busybox >/dev/null 2>&1 || true
      test -f /etc/apk/repositories
      test -f /etc/resolv.conf
      echo "KERNELIA_COW_APK_READY_OK"
    """.trimIndent()
    return try {
      val json = KptyNative.nativeLaunchPty(
        exePath = kexecPath,
        cwd = rootfsDir.absolutePath,
        argv = arrayOf(kexecPath, busyboxPath, "sh", "-c", probeScript),
        envp = arrayOf(
          "TERM=xterm-256color",
          "HOME=/root",
          "KERNELIA_LOWER=${rootfsDir.absolutePath}",
          "KERNELIA_UPPER=${tempUpper.absolutePath}",
          "KERNELIA_ROOT=${tempUpper.absolutePath}",
          "KERNELIA_FAKE_ROOT=1",
          "KERNELIA_KEXEC_TRACE=1",
          "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin",
        ),
        cols = 80,
        rows = 24,
      )
      val report = LaunchReport.fromJson(json)
      if (!report.isSuccess) {
        return "Fallo al lanzar sonda COW/apk: ${report.summaryError()}"
      }
      val sb = StringBuilder()
      var chunks = 0
      while (chunks < 24) {
        val data = KptyNative.nativeReadPty(report.masterFd, 2048) ?: break
        sb.append(data.decodeToString())
        chunks++
        if (sb.contains("KERNELIA_COW_APK_READY_OK")) break
      }
      val waitStatus = KptyNative.nativeWaitPidStatus(report.pid)
      KptyNative.nativeClosePty(report.masterFd, report.pid)
      val out = sb.toString().replace("\r", "").trim().replace("\n", " | ")
      val copyUpOk = File(tempUpper, "etc/hostname").takeIf { it.isFile }?.readText()?.trim() == "clon-diag"
      val whiteoutOk = File(tempUpper, "etc/.wh.hosts").exists()
      val baseUntouched = File(rootfsDir, "etc/hosts").exists()
      if (sb.contains("KERNELIA_COW_APK_READY_OK") && copyUpOk && whiteoutOk && baseUntouched) {
        "OK -> copy-up + .wh.* + ./.. + apk listos"
      } else {
        "Incompleto (ok=${sb.contains("KERNELIA_COW_APK_READY_OK")}, copyUp=$copyUpOk, wh=$whiteoutOk, base=$baseUntouched, $waitStatus) -> $out"
      }
    } catch (t: Throwable) {
      "Excepción sonda COW/apk: ${t.message}"
    } finally {
      tempUpper.deleteRecursively()
    }
  }

  private fun runUserlandElfProbe(kexecPath: String, filesDir: File): String {
    return try {
      val helloElf = File(filesDir, "kernelia_userland_hello.elf")
      helloElf.writeBytes(Arm64ElfBuilder.buildHelloWorldElf())
      helloElf.setReadable(true, false)

      val json = KptyNative.nativeLaunchPty(
        exePath = kexecPath,
        cwd = filesDir.absolutePath,
        argv = arrayOf(kexecPath, helloElf.absolutePath),
        envp = arrayOf("TERM=xterm-256color"),
        cols = 80,
        rows = 24,
      )
      val report = LaunchReport.fromJson(json)
      if (!report.isSuccess) {
        return "Fallo al lanzar libkexec.so: ${report.summaryError()}"
      }
      val sb = StringBuilder()
      var chunks = 0
      while (chunks < 6) {
        val data = KptyNative.nativeReadPty(report.masterFd, 512) ?: break
        sb.append(data.decodeToString())
        chunks++
        if (sb.contains("KERNELIA_USERLAND_ELF_OK")) break
      }
      KptyNative.nativeClosePty(report.masterFd, report.pid)
      val out = sb.toString().replace("\r", "").trim()
      if (out.isEmpty()) "PTY abierto (pid=${report.pid}) pero sin salida" else "OK -> ${out.replace("\n", " | ")}"
    } catch (t: Throwable) {
      "Excepción en kexec: ${t.message}"
    }
  }

  private fun runNativeBinaryRoundtripProbe(exePath: String, cwd: String): String {
    return try {
      val json = KptyNative.nativeLaunchPty(
        exePath = exePath,
        cwd = cwd,
        argv = arrayOf(exePath),
        envp = arrayOf("TERM=xterm-256color"),
        cols = 80,
        rows = 24,
      )
      val report = LaunchReport.fromJson(json)
      if (!report.isSuccess) {
        return "Fallo al abrir PTY: ${report.summaryError()}"
      }
      val sb = StringBuilder()
      var chunks = 0
      while (chunks < 4) {
        val data = KptyNative.nativeReadPty(report.masterFd, 512) ?: break
        sb.append(data.decodeToString())
        chunks++
        if (sb.contains("KERNELIA_NATIVE_LIB_EXEC_OK")) break
      }
      KptyNative.nativeClosePty(report.masterFd, report.pid)
      val out = sb.toString().replace("\r", "").trim()
      if (out.isEmpty()) "PTY abierto (pid=${report.pid}) pero sin salida" else "OK -> $out"
    } catch (t: Throwable) {
      "Excepción: ${t.message}"
    }
  }

  private fun runPtyRoundtripProbe(cwd: String): String {
    return try {
      val json = KptyNative.nativeLaunchPty(
        exePath = "/system/bin/sh",
        cwd = cwd,
        argv = arrayOf("/system/bin/sh", "-c", "echo KERNELIA_PTY_OK; id"),
        envp = arrayOf("PATH=/system/bin:/system/xbin", "TERM=xterm-256color"),
        cols = 80,
        rows = 24,
      )
      val report = LaunchReport.fromJson(json)
      if (!report.isSuccess) {
        return "Fallo al abrir PTY: ${report.summaryError()}"
      }
      val sb = StringBuilder()
      var chunks = 0
      while (chunks < 8) {
        val data = KptyNative.nativeReadPty(report.masterFd, 1024) ?: break
        sb.append(data.decodeToString())
        chunks++
        if (sb.contains("KERNELIA_PTY_OK") && sb.contains("uid=")) break
      }
      KptyNative.nativeClosePty(report.masterFd, report.pid)
      val out = sb.toString().replace("\r", "").trim()
      if (out.isEmpty()) "PTY abierto (pid=${report.pid}) pero sin salida" else "OK -> ${out.replace("\n", " | ")}"
    } catch (t: Throwable) {
      "Excepción en PTY roundtrip: ${t.message}"
    }
  }

  private fun runProbe(label: String, path: String): ProbeTargetResult {
    return try {
      val json = KptyNative.nativeProbeExec(path)
      val report = LaunchReport.fromJson(json)
      val note = if (report.isProbeSuccess) {
        "Ejecución permitida (errno 0)"
      } else {
        report.summaryError()
      }
      ProbeTargetResult(label = label, path = path, report = report, note = note)
    } catch (t: Throwable) {
      ProbeTargetResult(label = label, path = path, report = null, note = t.message ?: "Error en probe")
    }
  }

  internal fun inspectBinary(label: String, file: File): BinaryInspection {
    var exists = file.exists()
    var modeOctal = "---"
    var size = 0L
    var isSymlink = false
    var symlinkTarget: String? = null
    var canExec = file.canExecute()

    try {
      val lstat = Os.lstat(file.absolutePath)
      val mode = lstat.st_mode
      modeOctal = "0" + (mode and 0b111_111_111).toString(8)
      isSymlink = (mode and 0xF000) == 0xA000 // S_IFLNK
      if (isSymlink) {
        symlinkTarget = runCatching { Os.readlink(file.absolutePath) }.getOrNull()
      }
      val stat = Os.stat(file.absolutePath)
      exists = true
      size = stat.st_size
      canExec = (stat.st_mode and 0b001_000_000) != 0
    } catch (_: Throwable) {
      if (exists) {
        size = file.length()
      }
    }

    val elf = if (exists) readElfSummary(file) else "no existe"
    return BinaryInspection(
      name = label,
      path = file.absolutePath,
      exists = exists,
      sizeBytes = size,
      modeOctal = modeOctal,
      canExecuteBit = canExec,
      isSymlink = isSymlink,
      symlinkTarget = symlinkTarget,
      elfSummary = elf,
    )
  }

  internal fun readElfSummary(file: File): String {
    return try {
      RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 20) return "archivo demasiado pequeño (${raf.length()} B)"
        val hdr = ByteArray(20)
        raf.readFully(hdr)
        if (hdr[0] != 0x7F.toByte() || hdr[1] != 'E'.code.toByte() ||
          hdr[2] != 'L'.code.toByte() || hdr[3] != 'F'.code.toByte()
        ) {
          val prefix = hdr.take(2).toByteArray().decodeToString()
          return if (prefix == "#!") "script shebang (#!)" else "no-ELF"
        }
        val eiClass = when (hdr[4].toInt() and 0xFF) {
          1 -> "ELF32"
          2 -> "ELF64"
          else -> "ELF?"
        }
        val eType = (hdr[16].toInt() and 0xFF) or ((hdr[17].toInt() and 0xFF) shl 8)
        val typeName = when (eType) {
          2 -> "ET_EXEC (fijo)"
          3 -> "ET_DYN (PIE/shared)"
          else -> "type=$eType"
        }
        val eMachine = (hdr[18].toInt() and 0xFF) or ((hdr[19].toInt() and 0xFF) shl 8)
        val arch = when (eMachine) {
          0xB7 -> "aarch64"
          0x3E -> "x86_64"
          0x28 -> "arm32"
          0x03 -> "x86"
          else -> "mach=0x${eMachine.toString(16)}"
        }
        "$eiClass $arch $typeName"
      }
    } catch (e: Exception) {
      "error leyendo ELF: ${e.message}"
    }
  }

  private fun readFirstLine(path: String): String? =
    runCatching { File(path).readText().trim().trimEnd('\u0000') }.getOrNull()

  private fun readDataMountFlags(): String = runCatching {
    val lines = File("/proc/self/mountinfo").readLines()
    val dataLines = lines.filter { line ->
      val parts = line.split(" ")
      parts.size > 4 && (parts[4] == "/data" || parts[4] == "/")
    }
    if (dataLines.isEmpty()) "no encontrado"
    else dataLines.joinToString(" | ") { line ->
      val parts = line.split(" ")
      val mountPoint = parts.getOrNull(4) ?: "?"
      val opts = parts.getOrNull(5) ?: "?"
      "$mountPoint: [$opts]"
    }
  }.getOrElse { "no legible (${it.message})" }
}
