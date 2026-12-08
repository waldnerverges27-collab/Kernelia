package com.example.terminal

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

data class TerminalCell(
  val ch: Char = ' ',
  val fgColorIndex: Int = DEFAULT_FG,
  val bgColorIndex: Int = DEFAULT_BG,
  val bold: Boolean = false,
  val inverse: Boolean = false,
) {
  companion object {
    const val DEFAULT_FG = -1
    const val DEFAULT_BG = -1
  }
}

data class TerminalSnapshot(
  val cols: Int,
  val rows: Int,
  val cursorCol: Int,
  val cursorRow: Int,
  val visibleLines: List<List<TerminalCell>>,
  val scrollbackCount: Int,
  val revision: Long,
  val scrollbackLines: List<List<TerminalCell>> = emptyList(),
) {
  fun toPlainText(): String {
    val allLines = (scrollbackLines + visibleLines).map { row ->
      val lastNonSpace = row.indexOfLast { it.ch != ' ' }
      if (lastNonSpace < 0) "" else buildString(lastNonSpace + 1) {
        for (i in 0..lastNonSpace) append(row[i].ch)
      }
    }
    val lastNonEmptyLine = allLines.indexOfLast { it.isNotEmpty() }
    if (lastNonEmptyLine < 0) return ""
    return allLines.subList(0, lastNonEmptyLine + 1).joinToString("\n")
  }
}

class Vt100Emulator(
  initialCols: Int = 80,
  initialRows: Int = 24,
  private val maxScrollback: Int = 400,
) {
  var cols: Int = initialCols.coerceAtLeast(10)
    private set
  var rows: Int = initialRows.coerceAtLeast(4)
    private set

  private var cursorCol = 0
  private var cursorRow = 0
  private var fgIndex = TerminalCell.DEFAULT_FG
  private var bgIndex = TerminalCell.DEFAULT_BG
  private var bold = false
  private var inverse = false
  private var revision = 0L

  private val scrollback = ArrayDeque<MutableList<TerminalCell>>()
  private var screen = MutableList(rows) { blankLine(cols) }

  private enum class ParseState { GROUND, ESC, CSI }
  private var parseState = ParseState.GROUND
  private val csiBuffer = StringBuilder()

  private val utf8Decoder = StandardCharsets.UTF_8.newDecoder()
    .onMalformedInput(CodingErrorAction.REPLACE)
    .onUnmappableCharacter(CodingErrorAction.REPLACE)
  private var pendingBytes = ByteArray(0)

  @Synchronized
  fun feedBytes(bytes: ByteArray) {
    if (bytes.isEmpty()) return
    val combined = if (pendingBytes.isEmpty()) bytes else pendingBytes + bytes
    val inBuf = ByteBuffer.wrap(combined)
    val outBuf = CharBuffer.allocate(combined.size + 4)
    val result = utf8Decoder.decode(inBuf, outBuf, false)
    outBuf.flip()
    val decoded = CharArray(outBuf.remaining())
    outBuf.get(decoded)

    pendingBytes = if (inBuf.hasRemaining()) {
      val rem = ByteArray(inBuf.remaining())
      inBuf.get(rem)
      rem
    } else {
      ByteArray(0)
    }

    if (result.isError) {
      utf8Decoder.reset()
    }

    for (ch in decoded) {
      processChar(ch)
    }
    revision++
  }

  @Synchronized
  fun feedText(text: String) {
    feedBytes(text.toByteArray(StandardCharsets.UTF_8))
  }

  @Synchronized
  fun resize(newCols: Int, newRows: Int) {
    val targetCols = newCols.coerceIn(10, 240)
    val targetRows = newRows.coerceIn(4, 120)
    if (targetCols == cols && targetRows == rows) return

    val resizedScreen = MutableList(targetRows) { r ->
      val oldLine = screen.getOrNull(r)
      MutableList(targetCols) { c ->
        oldLine?.getOrNull(c) ?: TerminalCell()
      }
    }
    cols = targetCols
    rows = targetRows
    screen = resizedScreen
    cursorCol = cursorCol.coerceIn(0, cols - 1)
    cursorRow = cursorRow.coerceIn(0, rows - 1)
    revision++
  }

  @Synchronized
  fun clear() {
    scrollback.clear()
    screen = MutableList(rows) { blankLine(cols) }
    cursorCol = 0
    cursorRow = 0
    revision++
  }

  @Synchronized
  fun snapshot(): TerminalSnapshot = TerminalSnapshot(
    cols = cols,
    rows = rows,
    cursorCol = cursorCol,
    cursorRow = cursorRow,
    visibleLines = screen.map { it.toList() },
    scrollbackCount = scrollback.size,
    revision = revision,
    scrollbackLines = scrollback.map { it.toList() },
  )

  private fun processChar(ch: Char) {
    when (parseState) {
      ParseState.GROUND -> when (ch) {
        '\u001b' -> parseState = ParseState.ESC
        '\r' -> cursorCol = 0
        '\n' -> lineFeed()
        '\b' -> if (cursorCol > 0) cursorCol--
        '\t' -> {
          val nextStop = ((cursorCol / 8) + 1) * 8
          cursorCol = nextStop.coerceAtMost(cols - 1)
        }
        '\u0007' -> Unit // BEL ignored safely
        else -> if (!ch.isISOControl()) putChar(ch)
      }
      ParseState.ESC -> when (ch) {
        '[' -> {
          csiBuffer.clear()
          parseState = ParseState.CSI
        }
        'c' -> {
          resetAttrs()
          clear()
          parseState = ParseState.GROUND
        }
        else -> parseState = ParseState.GROUND
      }
      ParseState.CSI -> {
        if (ch.code in 0x40..0x7E) {
          handleCsi(csiBuffer.toString(), ch)
          parseState = ParseState.GROUND
        } else if (csiBuffer.length < 64) {
          csiBuffer.append(ch)
        } else {
          parseState = ParseState.GROUND
        }
      }
    }
  }

  private fun putChar(ch: Char) {
    if (cursorCol >= cols) {
      cursorCol = 0
      lineFeed()
    }
    screen[cursorRow][cursorCol] = TerminalCell(
      ch = ch,
      fgColorIndex = fgIndex,
      bgColorIndex = bgIndex,
      bold = bold,
      inverse = inverse,
    )
    cursorCol++
  }

  private fun lineFeed() {
    if (cursorRow < rows - 1) {
      cursorRow++
    } else {
      val evicted = screen.removeAt(0)
      scrollback.addLast(evicted)
      while (scrollback.size > maxScrollback) {
        scrollback.removeFirst()
      }
      screen.add(blankLine(cols))
    }
  }

  private fun handleCsi(rawParams: String, cmd: Char) {
    val clean = rawParams.removePrefix("?")
    val params = if (clean.isEmpty()) emptyList() else clean.split(';').map { it.toIntOrNull() ?: 0 }
    fun p(idx: Int, default: Int = 1): Int = params.getOrNull(idx)?.takeIf { it > 0 } ?: default

    when (cmd) {
      'A' -> cursorRow = (cursorRow - p(0)).coerceAtLeast(0)
      'B' -> cursorRow = (cursorRow + p(0)).coerceAtMost(rows - 1)
      'C' -> cursorCol = (cursorCol + p(0)).coerceAtMost(cols - 1)
      'D' -> cursorCol = (cursorCol - p(0)).coerceAtLeast(0)
      'G' -> cursorCol = (p(0) - 1).coerceIn(0, cols - 1)
      'H', 'f' -> {
        cursorRow = (p(0) - 1).coerceIn(0, rows - 1)
        cursorCol = (p(1) - 1).coerceIn(0, cols - 1)
      }
      'J' -> {
        when (params.firstOrNull() ?: 0) {
          0 -> {
            clearLineRange(cursorRow, cursorCol, cols)
            for (r in (cursorRow + 1) until rows) screen[r] = blankLine(cols)
          }
          1 -> {
            for (r in 0 until cursorRow) screen[r] = blankLine(cols)
            clearLineRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
          }
          2, 3 -> {
            for (r in 0 until rows) screen[r] = blankLine(cols)
            cursorCol = 0
            cursorRow = 0
          }
        }
      }
      'K' -> {
        when (params.firstOrNull() ?: 0) {
          0 -> clearLineRange(cursorRow, cursorCol, cols)
          1 -> clearLineRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
          2 -> screen[cursorRow] = blankLine(cols)
        }
      }
      'm' -> applySgr(if (params.isEmpty()) listOf(0) else params)
    }
  }

  private fun applySgr(codes: List<Int>) {
    for (code in codes) {
      when (code) {
        0 -> resetAttrs()
        1 -> bold = true
        7 -> inverse = true
        22 -> bold = false
        27 -> inverse = false
        in 30..37 -> fgIndex = code - 30
        39 -> fgIndex = TerminalCell.DEFAULT_FG
        in 40..47 -> bgIndex = code - 40
        49 -> bgIndex = TerminalCell.DEFAULT_BG
        in 90..97 -> fgIndex = (code - 90) + 8
        in 100..107 -> bgIndex = (code - 100) + 8
      }
    }
  }

  private fun resetAttrs() {
    fgIndex = TerminalCell.DEFAULT_FG
    bgIndex = TerminalCell.DEFAULT_BG
    bold = false
    inverse = false
  }

  private fun clearLineRange(row: Int, startCol: Int, endCol: Int) {
    val line = screen[row]
    for (c in startCol.coerceAtLeast(0) until endCol.coerceAtMost(cols)) {
      line[c] = TerminalCell()
    }
  }

  private fun blankLine(width: Int): MutableList<TerminalCell> =
    MutableList(width) { TerminalCell() }
}
