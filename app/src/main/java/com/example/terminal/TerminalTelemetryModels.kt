package com.example.terminal

import com.example.cartridge.CowChangeEntry

enum class TerminalViewMode(val id: String, val label: String) {
  VT100("vt100", "VT100"),
  CAPSULES("capsules", "Cápsulas"),
}

data class TerminalXRaySnapshot(
  val syscalls: Long = 0L,
  val seccompEmulated: Long = 0L,
  val vfsOps: Long = 0L,
  val execChains: Long = 0L,
  val activeProcs: Int = 0,
  val lastSyscallNr: Long = -1L,
  val virtualExe: String = "",
  val supervisorAlive: Boolean = false,
) {
  companion object {
    private fun extractLong(raw: String, key: String, defaultValue: Long): Long {
      val match = Regex(""""$key"\s*:\s*(-?\d+)""").find(raw) ?: return defaultValue
      return match.groupValues[1].toLongOrNull() ?: defaultValue
    }

    private fun extractString(raw: String, key: String): String {
      val match = Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""").find(raw) ?: return ""
      val escaped = match.groupValues[1]
      val sb = StringBuilder(escaped.length)
      var i = 0
      while (i < escaped.length) {
        val c = escaped[i]
        if (c == '\\' && i + 1 < escaped.length) {
          when (val next = escaped[i + 1]) {
            '"', '\\', '/' -> sb.append(next)
            'n' -> sb.append('\n')
            'r' -> sb.append('\r')
            't' -> sb.append('\t')
            else -> sb.append(next)
          }
          i += 2
        } else {
          sb.append(c)
          i++
        }
      }
      return sb.toString()
    }

    fun fromJson(raw: String): TerminalXRaySnapshot? {
      val trimmed = raw.trim()
      if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
      return TerminalXRaySnapshot(
        syscalls = extractLong(trimmed, "syscalls", 0L),
        seccompEmulated = extractLong(trimmed, "seccomp", 0L),
        vfsOps = extractLong(trimmed, "vfs", 0L),
        execChains = extractLong(trimmed, "execs", 0L),
        activeProcs = extractLong(trimmed, "procs", 0L).toInt(),
        lastSyscallNr = extractLong(trimmed, "lastNr", -1L),
        virtualExe = extractString(trimmed, "exe"),
        supervisorAlive = extractLong(trimmed, "alive", 0L) == 1L,
      )
    }
  }
}

data class CowEntryFingerprint(
  val isWhiteout: Boolean,
  val sizeBytes: Long,
  val shadowsLower: Boolean,
)

data class CommandCowDelta(
  val added: List<String> = emptyList(),
  val modified: List<String> = emptyList(),
  val deleted: List<String> = emptyList(),
) {
  val totalChanges: Int
    get() = added.size + modified.size + deleted.size

  val isEmpty: Boolean
    get() = totalChanges == 0
}

data class TerminalCommandCapsule(
  val id: String,
  val command: String,
  val cartridgeId: String,
  val startedAtMs: Long,
  val completedAtMs: Long? = null,
  val outputText: String = "",
  val cowDelta: CommandCowDelta = CommandCowDelta(),
  val isRunning: Boolean = true,
)

internal fun snapshotCowFingerprints(entries: List<CowChangeEntry>): Map<String, CowEntryFingerprint> =
  entries.associate { entry ->
    val key = "${entry.isWhiteout}:${entry.virtualPath}"
    key to CowEntryFingerprint(
      isWhiteout = entry.isWhiteout,
      sizeBytes = entry.sizeBytes,
      shadowsLower = entry.shadowsLower,
    )
  }

internal fun computeCommandCowDelta(
  before: Map<String, CowEntryFingerprint>,
  after: List<CowChangeEntry>,
): CommandCowDelta {
  val added = mutableListOf<String>()
  val modified = mutableListOf<String>()
  val deleted = mutableListOf<String>()

  for (entry in after) {
    val key = "${entry.isWhiteout}:${entry.virtualPath}"
    val prev = before[key]
    when {
      entry.isWhiteout && prev == null -> deleted.add(entry.virtualPath)
      !entry.isWhiteout && prev == null -> {
        if (entry.shadowsLower) modified.add(entry.virtualPath) else added.add(entry.virtualPath)
      }
      !entry.isWhiteout && prev != null && prev.sizeBytes != entry.sizeBytes -> {
        modified.add(entry.virtualPath)
      }
    }
  }
  return CommandCowDelta(
    added = added.sorted(),
    modified = modified.sorted(),
    deleted = deleted.sorted(),
  )
}

private val ANSI_CSI_REGEX = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
private val ANSI_OSC_REGEX = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")
private val ANSI_ESC_SINGLE_REGEX = Regex("\u001B[@-Z\\\\-_]")

internal fun stripAnsiForCapsule(raw: String): String {
  if (raw.isEmpty()) return ""
  return raw
    .replace("\r\n", "\n")
    .replace('\r', '\n')
    .replace(ANSI_OSC_REGEX, "")
    .replace(ANSI_CSI_REGEX, "")
    .replace(ANSI_ESC_SINGLE_REGEX, "")
    .filter { ch -> ch == '\n' || ch == '\t' || !ch.isISOControl() }
}

data class TerminalSecondaryPaneState(
  val sessionId: String,
  val title: String,
  val cartridgeId: String,
  val distroLabel: String = "",
  val isRunning: Boolean = false,
  val isStarting: Boolean = false,
  val errorReason: String? = null,
  val snapshot: TerminalSnapshot = Vt100Emulator().snapshot(),
  val xray: TerminalXRaySnapshot? = null,
)

data class TerminalPaneDiffSummary(
  val primaryNonBlankLines: Int = 0,
  val secondaryNonBlankLines: Int = 0,
  val firstDiffLineNumber: Int? = null,
  val primarySample: String = "",
  val secondarySample: String = "",
  val isIdentical: Boolean = true,
)

internal fun computeTerminalPaneDiff(
  primaryPlainText: String,
  secondaryPlainText: String,
): TerminalPaneDiffSummary {
  val left = primaryPlainText.lines().map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
  val right = secondaryPlainText.lines().map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
  val maxLen = maxOf(left.size, right.size)
  var firstDiffIdx: Int? = null
  var leftSample = ""
  var rightSample = ""

  for (i in 0 until maxLen) {
    val l = left.getOrNull(i).orEmpty()
    val r = right.getOrNull(i).orEmpty()
    if (l != r) {
      firstDiffIdx = i + 1
      leftSample = l.take(42)
      rightSample = r.take(42)
      break
    }
  }

  return TerminalPaneDiffSummary(
    primaryNonBlankLines = left.count { it.isNotBlank() },
    secondaryNonBlankLines = right.count { it.isNotBlank() },
    firstDiffLineNumber = firstDiffIdx,
    primarySample = leftSample,
    secondarySample = rightSample,
    isIdentical = firstDiffIdx == null,
  )
}
