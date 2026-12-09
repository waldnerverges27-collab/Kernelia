package com.example.terminal

import com.example.cartridge.PackageEcosystem

enum class PackageTaskStatus {
  RUNNING,
  SUCCEEDED,
  FAILED,
}

data class PackageMilestone(
  val label: String,
  val detail: String = "",
  val completed: Boolean = true,
)

data class PackageTaskUiState(
  val taskId: String,
  val title: String,
  val ecosystem: PackageEcosystem,
  val command: String,
  val stageLabel: String = "Preparando operación...",
  val currentPackage: String? = null,
  val progress: Float? = null,
  val currentStep: Int = 0,
  val totalSteps: Int = 0,
  val status: PackageTaskStatus = PackageTaskStatus.RUNNING,
  val milestones: List<PackageMilestone> = emptyList(),
  val technicalLogLines: List<String> = emptyList(),
  val partialLineBuffer: String = "",
  val errorSummary: String? = null,
  val showRawLog: Boolean = false,
  val exitCode: Int? = null,
  val startedAtMs: Long = System.currentTimeMillis(),
)

object PackageProgressParser {
  private val ansiEscapeRegex = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]|\u001B\][^\u0007]*\u0007""")
  private val doneMarkerRegex = Regex("""__KERNELIA_PKG_DONE:(\d+)__""")
  private val apkStepRegex = Regex("""^\((\d+)/(\d+)\)\s+(Installing|Purging|Upgrading|Downgrading|Replacing)\s+(.+)$""")
  private val pacmanStepRegex = Regex("""^\((\d+)/(\d+)\)\s+(installing|upgrading|removing|reinstalling)\s+([^\s.]+).*$""", RegexOption.IGNORE_CASE)
  private val aptProgressRegex = Regex("""Progress:\s*\[\s*(\d+)%\]""")
  private val trailingPercentRegex = Regex("""(\d{1,3})%""")
  private val aptGetLineRegex = Regex("""^(?:Get|Hit|Ign):\d+\s+\S+\s+(.+)$""")
  private val aptPrepareRegex = Regex("""^Preparing to unpack \.\.\./([^/\s]+)\.deb.*$""")
  private val aptUnpackRegex = Regex("""^Unpacking\s+([^\s]+)\s+\(([^)]+)\).*$""")
  private val aptSetupRegex = Regex("""^Setting up\s+([^\s]+)\s+\(([^)]+)\).*$""")
  private val aptRemoveRegex = Regex("""^(?:Removing|Purging)\s+([^\s]+).*$""")

  fun stripAnsi(raw: String): String = ansiEscapeRegex.replace(raw, "")

  fun wrapCommandWithSentinel(command: String): String =
    "($command); echo \"__KERNELIA_PKG_DONE:\$?__\""

  fun finalizeOnEof(state: PackageTaskUiState): PackageTaskUiState {
    if (state.status != PackageTaskStatus.RUNNING) return state
    val hasExplicitError = state.errorSummary != null
    return if (hasExplicitError) {
      state.copy(
        status = PackageTaskStatus.FAILED,
        stageLabel = "Error en la operación",
        partialLineBuffer = "",
      )
    } else {
      state.copy(
        status = PackageTaskStatus.SUCCEEDED,
        stageLabel = "Operación completada",
        progress = 1f,
        exitCode = 0,
        partialLineBuffer = "",
      )
    }
  }

  fun consumeChunk(
    state: PackageTaskUiState,
    rawChunk: String,
  ): PackageTaskUiState {
    if (state.status != PackageTaskStatus.RUNNING || rawChunk.isEmpty()) return state

    val clean = stripAnsi(rawChunk)
      .replace("\r\n", "\n")
      .replace('\r', '\n')
    val combined = state.partialLineBuffer + clean
    val endsWithNewline = combined.endsWith("\n")
    val splitLines = combined.split('\n')
    val completeLines = if (endsWithNewline) splitLines else splitLines.dropLast(1)
    val nextPartial = if (endsWithNewline) "" else splitLines.last()

    var updated = state.copy(partialLineBuffer = nextPartial)
    for (rawLine in completeLines) {
      val line = rawLine.trim()
      if (line.isNotEmpty()) {
        updated = processLine(updated, line)
        if (updated.status != PackageTaskStatus.RUNNING) break
      }
    }

    // Also inspect partial line for live carriage-return progress updates like "Progress: [ 68%]"
    val partialTrim = nextPartial.trim()
    if (updated.status == PackageTaskStatus.RUNNING && partialTrim.isNotEmpty()) {
      val doneMatch = doneMarkerRegex.find(partialTrim)
      if (doneMatch != null) {
        val code = doneMatch.groupValues[1].toIntOrNull() ?: 1
        updated = finalizeWithExitCode(updated, code)
      } else {
        aptProgressRegex.find(partialTrim)?.let { m ->
          val pct = (m.groupValues[1].toIntOrNull() ?: 0).coerceIn(0, 100)
          updated = updated.copy(progress = pct / 100f)
        }
      }
    }

    return updated
  }

  private fun processLine(state: PackageTaskUiState, line: String): PackageTaskUiState {
    // Ignore our echoed wrapper shell command line
    if (line.contains("echo \"__KERNELIA_PKG_DONE:")) {
      return state
    }

    doneMarkerRegex.find(line)?.let { match ->
      val code = match.groupValues[1].toIntOrNull() ?: 1
      return finalizeWithExitCode(state, code)
    }

    val withLog = state.copy(
      technicalLogLines = (state.technicalLogLines + line).takeLast(500)
    )

    // APK step lines: "(1/4) Installing nano (8.3-r0)"
    apkStepRegex.find(line)?.let { match ->
      val cur = match.groupValues[1].toIntOrNull() ?: withLog.currentStep
      val total = match.groupValues[2].toIntOrNull() ?: withLog.totalSteps
      val verb = when (match.groupValues[3]) {
        "Installing" -> "Instalando"
        "Purging" -> "Eliminando"
        "Upgrading" -> "Actualizando"
        "Downgrading" -> "Revirtiendo"
        else -> "Procesando"
      }
      val pkg = match.groupValues[4].trim()
      val frac = if (total > 0) (cur.toFloat() / total.toFloat()).coerceIn(0.05f, 0.94f) else withLog.progress
      return withLog.copy(
        stageLabel = "$verb paquetes",
        currentPackage = pkg,
        currentStep = cur,
        totalSteps = total,
        progress = frac,
        milestones = appendMilestone(withLog.milestones, "$verb $pkg", completed = true),
      )
    }

    // Pacman step lines: "(2/5) installing git"
    pacmanStepRegex.find(line)?.let { match ->
      val cur = match.groupValues[1].toIntOrNull() ?: withLog.currentStep
      val total = match.groupValues[2].toIntOrNull() ?: withLog.totalSteps
      val verb = when (match.groupValues[3].lowercase()) {
        "installing", "reinstalling" -> "Instalando"
        "upgrading" -> "Actualizando"
        "removing" -> "Eliminando"
        else -> "Procesando"
      }
      val pkg = match.groupValues[4].trim()
      val frac = if (total > 0) (cur.toFloat() / total.toFloat()).coerceIn(0.05f, 0.95f) else withLog.progress
      return withLog.copy(
        stageLabel = "$verb paquetes",
        currentPackage = pkg,
        currentStep = cur,
        totalSteps = total,
        progress = frac,
        milestones = appendMilestone(withLog.milestones, "$verb $pkg", completed = true),
      )
    }

    // APT progress / dpkg phases
    aptProgressRegex.find(line)?.let { match ->
      val pct = (match.groupValues[1].toIntOrNull() ?: 0).coerceIn(0, 100)
      return withLog.copy(progress = pct / 100f)
    }

    aptPrepareRegex.find(line)?.let { match ->
      val pkg = match.groupValues[1]
      return withLog.copy(
        stageLabel = "Preparando paquete",
        currentPackage = pkg,
        milestones = appendMilestone(withLog.milestones, "Preparando $pkg", completed = false),
      )
    }

    aptUnpackRegex.find(line)?.let { match ->
      val pkg = "${match.groupValues[1]} (${match.groupValues[2]})"
      return withLog.copy(
        stageLabel = "Desempaquetando",
        currentPackage = pkg,
        milestones = appendMilestone(withLog.milestones, "Desempaquetado $pkg", completed = true),
      )
    }

    aptSetupRegex.find(line)?.let { match ->
      val pkg = "${match.groupValues[1]} (${match.groupValues[2]})"
      return withLog.copy(
        stageLabel = "Configurando paquetes",
        currentPackage = pkg,
        milestones = appendMilestone(withLog.milestones, "Configurado $pkg", completed = true),
      )
    }

    aptRemoveRegex.find(line)?.let { match ->
      val pkg = match.groupValues[1]
      return withLog.copy(
        stageLabel = "Eliminando paquetes",
        currentPackage = pkg,
        milestones = appendMilestone(withLog.milestones, "Eliminado $pkg", completed = true),
      )
    }

    aptGetLineRegex.find(line)?.let { match ->
      val detail = match.groupValues[1].take(56)
      return withLog.copy(
        stageLabel = "Descargando índices / paquetes",
        currentPackage = detail,
        milestones = appendMilestone(withLog.milestones, "Descarga: $detail", completed = true),
      )
    }

    // Repository / trigger / completion cues across APK / APT / Pacman
    return when {
      line.startsWith("fetch https://", ignoreCase = true) ||
        line.startsWith("fetch http://", ignoreCase = true) -> {
        val repoUrl = line.removePrefix("fetch ").trim()
        withLog.copy(
          stageLabel = "Sincronizando repositorios",
          currentPackage = repoUrl.substringAfter("://").substringBefore("/"),
          progress = withLog.progress ?: 0.12f,
          milestones = appendMilestone(withLog.milestones, "Índice: ${repoUrl.substringAfterLast('/')}", completed = true),
        )
      }
      line.startsWith(":: Synchronizing package databases") -> {
        withLog.copy(
          stageLabel = "Sincronizando bases Pacman",
          progress = withLog.progress ?: 0.15f,
          milestones = appendMilestone(withLog.milestones, "Sincronizando bases de datos"),
        )
      }
      line.startsWith("Reading package lists") || line.startsWith("Building dependency tree") -> {
        val pct = trailingPercentRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
        withLog.copy(
          stageLabel = "Analizando dependencias",
          progress = pct?.let { (it / 100f).coerceIn(0.05f, 0.35f) } ?: withLog.progress,
        )
      }
      line.startsWith("Executing ") -> {
        withLog.copy(
          stageLabel = "Ejecutando triggers del sistema",
          progress = maxOf(withLog.progress ?: 0f, 0.92f),
          milestones = appendMilestone(withLog.milestones, "Triggers finales del sistema"),
        )
      }
      line.startsWith("Processing triggers for ") -> {
        val trg = line.removePrefix("Processing triggers for ").trimEnd('.')
        withLog.copy(
          stageLabel = "Procesando triggers",
          currentPackage = trg,
          progress = maxOf(withLog.progress ?: 0f, 0.92f),
          milestones = appendMilestone(withLog.milestones, "Trigger: $trg"),
        )
      }
      line.startsWith("OK:") -> {
        withLog.copy(
          stageLabel = "Verificando integridad",
          currentPackage = line.removePrefix("OK:").trim(),
          progress = 0.98f,
          milestones = appendMilestone(withLog.milestones, line),
        )
      }
      line.startsWith("ERROR:", ignoreCase = true) ||
        line.startsWith("E: ") ||
        line.startsWith("error:", ignoreCase = true) -> {
        withLog.copy(
          errorSummary = line,
          milestones = appendMilestone(withLog.milestones, line, completed = false),
        )
      }
      else -> withLog
    }
  }

  private fun finalizeWithExitCode(state: PackageTaskUiState, exitCode: Int): PackageTaskUiState {
    return if (exitCode == 0) {
      state.copy(
        status = PackageTaskStatus.SUCCEEDED,
        stageLabel = "Operación completada",
        progress = 1f,
        exitCode = 0,
        partialLineBuffer = "",
      )
    } else {
      state.copy(
        status = PackageTaskStatus.FAILED,
        stageLabel = "Error en la operación (código $exitCode)",
        errorSummary = state.errorSummary ?: "El gestor devolvió código de salida $exitCode. Revisa el log técnico para más detalle.",
        exitCode = exitCode,
        partialLineBuffer = "",
      )
    }
  }

  private fun appendMilestone(
    current: List<PackageMilestone>,
    label: String,
    completed: Boolean = true,
  ): List<PackageMilestone> {
    if (current.lastOrNull()?.label == label) return current
    return (current + PackageMilestone(label = label, completed = completed)).takeLast(12)
  }
}
