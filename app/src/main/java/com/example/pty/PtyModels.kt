package com.example.pty

import org.json.JSONObject

data class PtyStepStatus(
  val step: String,
  val errno: Int,
  val message: String,
) {
  val isSuccess: Boolean get() = errno == 0
  val isSkipped: Boolean get() = errno < 0
}

data class LaunchReport(
  val masterFd: Int,
  val pid: Int,
  val ptyNum: Int,
  val failedStage: Int,
  val exePath: String,
  val steps: List<PtyStepStatus>,
  val rawJson: String = "",
) {
  val isSuccess: Boolean get() = masterFd >= 0 && pid > 0 && failedStage == 0
  val isProbeSuccess: Boolean
    get() = failedStage == 0 &&
      steps.filter { it.step in setOf("open_ptmx", "tiocsptlck", "tiocgptn", "open_slave", "fork", "execve_direct") }
        .all { it.errno == 0 }

  fun summaryError(): String {
    val failed = steps.firstOrNull { it.errno > 0 }
    return if (failed != null) {
      "Paso '${failed.step}' devolvió errno ${failed.errno} (${failed.message})"
    } else if (isProbeSuccess || isSuccess) {
      "Ejecución permitida (errno 0)"
    } else if (failedStage != 0) {
      "Fallo en etapa $failedStage"
    } else {
      "Error desconocido al lanzar PTY"
    }
  }

  companion object {
    fun fromJson(jsonStr: String): LaunchReport {
      val obj = JSONObject(jsonStr)
      val stepsArr = obj.optJSONArray("steps")
      val list = buildList {
        if (stepsArr != null) {
          for (i in 0 until stepsArr.length()) {
            val s = stepsArr.getJSONObject(i)
            add(
              PtyStepStatus(
                step = s.optString("step", "unknown"),
                errno = s.optInt("errno", -1),
                message = s.optString("msg", ""),
              )
            )
          }
        }
      }
      return LaunchReport(
        masterFd = obj.optInt("masterFd", -1),
        pid = obj.optInt("pid", -1),
        ptyNum = obj.optInt("ptyNum", -1),
        failedStage = obj.optInt("failedStage", -1),
        exePath = obj.optString("exePath", ""),
        steps = list,
        rawJson = jsonStr,
      )
    }
  }
}

enum class ShellEngineMode(val label: String) {
  KPTY_BUSYBOX("KPTY Nativo · BusyBox Kernelia"),
  KPTY_KEXEC_USERLAND("KPTY + kexec Userland ELF"),
  KPTY_SYSTEM_SH("KPTY Nativo · /system/bin/sh"),
  PROCESS_FALLBACK("Proceso Android · /system/bin/sh (Fallback)"),
}

data class BinaryInspection(
  val name: String,
  val path: String,
  val exists: Boolean,
  val sizeBytes: Long,
  val modeOctal: String,
  val canExecuteBit: Boolean,
  val isSymlink: Boolean,
  val symlinkTarget: String?,
  val elfSummary: String,
)

data class ProbeTargetResult(
  val label: String,
  val path: String,
  val report: LaunchReport?,
  val note: String,
)

data class MemExecProbeEntry(
  val mode: String,
  val ok: Boolean,
  val stage: String,
  val errno: Int,
  val signal: Int,
  val message: String,
) {
  companion object {
    fun listFromJson(jsonStr: String): List<MemExecProbeEntry> {
      val obj = JSONObject(jsonStr)
      val arr = obj.optJSONArray("probes") ?: return emptyList()
      return buildList {
        for (i in 0 until arr.length()) {
          val p = arr.getJSONObject(i)
          add(
            MemExecProbeEntry(
              mode = p.optString("mode", ""),
              ok = p.optBoolean("ok", false),
              stage = p.optString("stage", ""),
              errno = p.optInt("errno", 0),
              signal = p.optInt("signal", 0),
              message = p.optString("msg", ""),
            )
          )
        }
      }
    }
  }
}

data class DeviceDiagnosticReport(
  val timestampIso: String,
  val deviceModel: String,
  val androidRelease: String,
  val sdkInt: Int,
  val targetSdk: Int,
  val abis: List<String>,
  val nativeLibLoaded: Boolean,
  val nativeLibError: String?,
  val nativeLibDir: String,
  val filesDir: String,
  val selinuxDomain: String,
  val selinuxEnforce: String,
  val dataMountFlags: String,
  val binaries: List<BinaryInspection>,
  val probes: List<ProbeTargetResult>,
  val memExecProbes: List<MemExecProbeEntry> = emptyList(),
  val ptyRoundtripResult: String = "No ejecutado",
  val nativeBinRoundtripResult: String = "No ejecutado",
  val userlandElfRoundtripResult: String = "No ejecutado",
  val alpineBusyboxPtInterpResult: String = "Alpine no instalado",
  val alpineCowAndApkProbeResult: String = "Alpine no instalado",
) {
  fun toCopyableText(): String = buildString {
    appendLine("=== KERNELIA DIAGNOSTIC REPORT ===")
    appendLine("Fecha: $timestampIso")
    appendLine("Dispositivo: $deviceModel")
    appendLine("Android: $androidRelease (API $sdkInt) | targetSdk=$targetSdk")
    appendLine("ABIs: ${abis.joinToString(", ")}")
    appendLine("libkpty.so cargada: $nativeLibLoaded ${nativeLibError?.let { "($it)" } ?: ""}")
    appendLine("nativeLibraryDir: $nativeLibDir")
    appendLine("filesDir: $filesDir")
    appendLine("SELinux dominio: $selinuxDomain | enforcing: $selinuxEnforce")
    appendLine("Montaje /data: $dataMountFlags")
    appendLine("Prueba PTY I/O (/system/bin/sh): $ptyRoundtripResult")
    appendLine("Prueba PTY binaries/propio (libkprobe_exec.so): $nativeBinRoundtripResult")
    appendLine("Prueba Userland ELF (libkexec.so -> filesDir): $userlandElfRoundtripResult")
    appendLine("Prueba Alpine BusyBox (PT_INTERP ld-musl): $alpineBusyboxPtInterpResult")
    appendLine("Prueba COW + .wh.* + apk (Fase 6): $alpineCowAndApkProbeResult")
    if (memExecProbes.isNotEmpty()) {
      appendLine()
      appendLine("--- Pruebas de ejecución en memoria (Userland ELF / PROT_EXEC) ---")
      memExecProbes.forEach { m ->
        val status = if (m.ok) "OK (${m.message})" else "BLOQUEADO en ${m.stage}: errno=${m.errno} sig=${m.signal} (${m.message})"
        appendLine("  * ${m.mode}: $status")
      }
    }
    appendLine()
    appendLine("--- Binarios inspeccionados ---")
    binaries.forEach { b ->
      appendLine("* ${b.name}: exists=${b.exists}, mode=${b.modeOctal}, size=${b.sizeBytes}, elf=${b.elfSummary}")
      if (b.isSymlink) appendLine("  symlink -> ${b.symlinkTarget}")
      appendLine("  path=${b.path}")
    }
    appendLine()
    appendLine("--- Pruebas de syscalls paso a paso ---")
    probes.forEach { p ->
      appendLine("[${p.label}] ${p.path}")
      appendLine("  Nota: ${p.note}")
      p.report?.steps?.forEach { st ->
        val status = when {
          st.errno == 0 -> "OK (0)"
          st.errno < 0 -> "OMITIDO"
          else -> "ERRNO ${st.errno} (${st.message})"
        }
        appendLine("    - ${st.step}: $status")
      }
    }
  }
}
