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
  val underline: Boolean = false,
) {
  companion object {
    const val DEFAULT_FG = -1
    const val DEFAULT_BG = -1
    val BLANK = TerminalCell()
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
  val scrollbackRevision: Long = 0L,
  val isAltScreen: Boolean = false,
  val cursorVisible: Boolean = true,
  val applicationCursorKeys: Boolean = false,
) {
  fun toPlainText(): String {
    val combined = if (isAltScreen) visibleLines else (scrollbackLines + visibleLines)
    val allLines = combined.map { row ->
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
  private var savedCol = 0
  private var savedRow = 0
  private var fgIndex = TerminalCell.DEFAULT_FG
  private var bgIndex = TerminalCell.DEFAULT_BG
  private var bold = false
  private var inverse = false
  private var underline = false
  private var cursorVisible = true
  private var applicationCursorKeys = false
  private var revision = 0L
  private var scrollbackRevision = 0L

  private var scrollTop = 0
  private var scrollBottom = rows - 1

  private val scrollback = ArrayDeque<List<TerminalCell>>()
  private var cachedScrollback: List<List<TerminalCell>> = emptyList()
  private var screen = MutableList(rows) { blankLine(cols) }

  private var inAltScreen = false
  private var primaryScreenBackup: MutableList<MutableList<TerminalCell>>? = null
  private var primaryCursorCol = 0
  private var primaryCursorRow = 0

  private enum class ParseState { GROUND, ESC, CSI, OSC, OSC_ESC }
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

    screen = resizeMatrix(screen, targetCols, targetRows)
    primaryScreenBackup = primaryScreenBackup?.let { resizeMatrix(it, targetCols, targetRows) }
    cols = targetCols
    rows = targetRows
    scrollTop = 0
    scrollBottom = rows - 1
    cursorCol = cursorCol.coerceIn(0, cols - 1)
    cursorRow = cursorRow.coerceIn(0, rows - 1)
    primaryCursorCol = primaryCursorCol.coerceIn(0, cols - 1)
    primaryCursorRow = primaryCursorRow.coerceIn(0, rows - 1)
    revision++
  }

  private fun resizeMatrix(
    matrix: MutableList<MutableList<TerminalCell>>,
    targetCols: Int,
    targetRows: Int,
  ): MutableList<MutableList<TerminalCell>> = MutableList(targetRows) { r ->
    val oldLine = matrix.getOrNull(r)
    MutableList(targetCols) { c ->
      oldLine?.getOrNull(c) ?: TerminalCell.BLANK
    }
  }

  @Synchronized
  fun clear() {
    scrollback.clear()
    cachedScrollback = emptyList()
    scrollbackRevision++
    inAltScreen = false
    primaryScreenBackup = null
    cursorVisible = true
    applicationCursorKeys = false
    screen = MutableList(rows) { blankLine(cols) }
    scrollTop = 0
    scrollBottom = rows - 1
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
    scrollbackCount = if (inAltScreen) 0 else cachedScrollback.size,
    revision = revision,
    scrollbackLines = if (inAltScreen) emptyList() else cachedScrollback,
    scrollbackRevision = if (inAltScreen) -1L else scrollbackRevision,
    isAltScreen = inAltScreen,
    cursorVisible = cursorVisible,
    applicationCursorKeys = applicationCursorKeys,
  )

  private fun processChar(ch: Char) {
    when (parseState) {
      ParseState.GROUND -> when (ch) {
        '\u001b' -> parseState = ParseState.ESC
        '\r' -> cursorCol = 0
        '\n', '\u000b', '\u000c' -> lineFeed()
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
        ']' -> {
          parseState = ParseState.OSC
        }
        '7' -> {
          savedCol = cursorCol
          savedRow = cursorRow
          parseState = ParseState.GROUND
        }
        '8' -> {
          cursorCol = savedCol.coerceIn(0, cols - 1)
          cursorRow = savedRow.coerceIn(0, rows - 1)
          parseState = ParseState.GROUND
        }
        'M' -> {
          reverseIndex()
          parseState = ParseState.GROUND
        }
        'D' -> {
          lineFeed()
          parseState = ParseState.GROUND
        }
        'E' -> {
          cursorCol = 0
          lineFeed()
          parseState = ParseState.GROUND
        }
        'c' -> {
          resetAttrs()
          clear()
          parseState = ParseState.GROUND
        }
        '(', ')', '*', '+' -> {
          // Character set designation; ignore next single char safely by staying grounded on common ASCII
          parseState = ParseState.GROUND
        }
        else -> parseState = ParseState.GROUND
      }
      ParseState.OSC -> when (ch) {
        '\u0007' -> parseState = ParseState.GROUND
        '\u001b' -> parseState = ParseState.OSC_ESC
        else -> Unit
      }
      ParseState.OSC_ESC -> {
        parseState = if (ch == '\\') ParseState.GROUND else ParseState.OSC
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
      underline = underline,
    )
    cursorCol++
  }

  private fun lineFeed() {
    if (cursorRow == scrollBottom) {
      val evicted = screen.removeAt(scrollTop)
      if (!inAltScreen && scrollTop == 0) {
        scrollback.addLast(evicted.toList())
        while (scrollback.size > maxScrollback) {
          scrollback.removeFirst()
        }
        cachedScrollback = scrollback.toList()
        scrollbackRevision++
      }
      screen.add(scrollBottom, blankLine(cols))
    } else if (cursorRow < rows - 1) {
      cursorRow++
    }
  }

  private fun reverseIndex() {
    if (cursorRow == scrollTop) {
      screen.removeAt(scrollBottom)
      screen.add(scrollTop, blankLine(cols))
    } else if (cursorRow > 0) {
      cursorRow--
    }
  }

  private fun enterAltScreen() {
    if (inAltScreen) return
    primaryScreenBackup = screen
    primaryCursorCol = cursorCol
    primaryCursorRow = cursorRow
    screen = MutableList(rows) { blankLine(cols) }
    scrollTop = 0
    scrollBottom = rows - 1
    cursorCol = 0
    cursorRow = 0
    inAltScreen = true
    scrollbackRevision++
  }

  private fun exitAltScreen() {
    if (!inAltScreen) return
    screen = primaryScreenBackup ?: MutableList(rows) { blankLine(cols) }
    primaryScreenBackup = null
    scrollTop = 0
    scrollBottom = rows - 1
    cursorCol = primaryCursorCol.coerceIn(0, cols - 1)
    cursorRow = primaryCursorRow.coerceIn(0, rows - 1)
    inAltScreen = false
    scrollbackRevision++
  }

  private fun handleCsi(rawParams: String, cmd: Char) {
    val isPrivate = rawParams.startsWith("?")
    val clean = rawParams.removePrefix("?").removePrefix(">")
    val params = if (clean.isEmpty()) emptyList() else clean.split(';').map { it.toIntOrNull() ?: 0 }
    fun p(idx: Int, default: Int = 1): Int = params.getOrNull(idx)?.takeIf { it > 0 } ?: default

    if (isPrivate && (cmd == 'h' || cmd == 'l')) {
      val enable = (cmd == 'h')
      for (mode in params) {
        when (mode) {
          1 -> applicationCursorKeys = enable
          25 -> cursorVisible = enable
          47, 1047, 1049 -> if (enable) enterAltScreen() else exitAltScreen()
        }
      }
      return
    }

    when (cmd) {
      'A' -> cursorRow = (cursorRow - p(0)).coerceAtLeast(scrollTop)
      'B' -> cursorRow = (cursorRow + p(0)).coerceAtMost(scrollBottom)
      'C' -> cursorCol = (cursorCol + p(0)).coerceAtMost(cols - 1)
      'D' -> cursorCol = (cursorCol - p(0)).coerceAtLeast(0)
      'E' -> {
        cursorRow = (cursorRow + p(0)).coerceAtMost(scrollBottom)
        cursorCol = 0
      }
      'F' -> {
        cursorRow = (cursorRow - p(0)).coerceAtLeast(scrollTop)
        cursorCol = 0
      }
      'G' -> cursorCol = (p(0) - 1).coerceIn(0, cols - 1)
      'd' -> cursorRow = (p(0) - 1).coerceIn(0, rows - 1)
      'H', 'f' -> {
        cursorRow = (p(0) - 1).coerceIn(0, rows - 1)
        cursorCol = (p(1) - 1).coerceIn(0, cols - 1)
      }
      's' -> {
        savedCol = cursorCol
        savedRow = cursorRow
      }
      'u' -> {
        cursorCol = savedCol.coerceIn(0, cols - 1)
        cursorRow = savedRow.coerceIn(0, rows - 1)
      }
      'r' -> {
        val top = (p(0, 1) - 1).coerceIn(0, rows - 1)
        val bottom = (p(1, rows) - 1).coerceIn(0, rows - 1)
        if (top < bottom) {
          scrollTop = top
          scrollBottom = bottom
        } else {
          scrollTop = 0
          scrollBottom = rows - 1
        }
        cursorCol = 0
        cursorRow = 0
      }
      'L' -> {
        if (cursorRow in scrollTop..scrollBottom) {
          val n = p(0).coerceAtMost(scrollBottom - cursorRow + 1)
          repeat(n) {
            screen.removeAt(scrollBottom)
            screen.add(cursorRow, blankLine(cols))
          }
        }
      }
      'M' -> {
        if (cursorRow in scrollTop..scrollBottom) {
          val n = p(0).coerceAtMost(scrollBottom - cursorRow + 1)
          repeat(n) {
            screen.removeAt(cursorRow)
            screen.add(scrollBottom, blankLine(cols))
          }
        }
      }
      '@' -> {
        val line = screen[cursorRow]
        val n = p(0).coerceAtMost(cols - cursorCol)
        if (n > 0 && cursorCol < cols) {
          for (c in (cols - 1) downTo (cursorCol + n)) {
            line[c] = line[c - n]
          }
          for (c in cursorCol until (cursorCol + n).coerceAtMost(cols)) {
            line[c] = TerminalCell.BLANK
          }
        }
      }
      'P' -> {
        val line = screen[cursorRow]
        val n = p(0).coerceAtMost(cols - cursorCol)
        if (n > 0 && cursorCol < cols) {
          for (c in cursorCol until (cols - n)) {
            line[c] = line[c + n]
          }
          for (c in (cols - n) until cols) {
            line[c] = TerminalCell.BLANK
          }
        }
      }
      'X' -> {
        clearLineRange(cursorRow, cursorCol, (cursorCol + p(0)).coerceAtMost(cols))
      }
      'J' -> {
        when (params.firstOrNull() ?: 0) {
          0 -> {
            val clearAllFromTop = !inAltScreen && cursorRow == 0 && cursorCol == 0
            clearLineRange(cursorRow, cursorCol, cols)
            for (r in (cursorRow + 1) until rows) screen[r] = blankLine(cols)
            if (clearAllFromTop && scrollback.isNotEmpty()) {
              scrollback.clear()
              cachedScrollback = emptyList()
              scrollbackRevision++
            }
          }
          1 -> {
            for (r in 0 until cursorRow) screen[r] = blankLine(cols)
            clearLineRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
          }
          2, 3 -> {
            for (r in 0 until rows) screen[r] = blankLine(cols)
            cursorCol = 0
            cursorRow = 0
            if (!inAltScreen && scrollback.isNotEmpty()) {
              scrollback.clear()
              cachedScrollback = emptyList()
              scrollbackRevision++
            }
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
      'S' -> {
        val n = p(0).coerceAtMost(scrollBottom - scrollTop + 1)
        repeat(n) {
          val evicted = screen.removeAt(scrollTop)
          if (!inAltScreen && scrollTop == 0) {
            scrollback.addLast(evicted.toList())
            while (scrollback.size > maxScrollback) {
              scrollback.removeFirst()
            }
            cachedScrollback = scrollback.toList()
            scrollbackRevision++
          }
          screen.add(scrollBottom, blankLine(cols))
        }
      }
      'T' -> {
        val n = p(0).coerceAtMost(scrollBottom - scrollTop + 1)
        repeat(n) {
          screen.removeAt(scrollBottom)
          screen.add(scrollTop, blankLine(cols))
        }
      }
      'm' -> applySgr(if (params.isEmpty()) listOf(0) else params)
    }
  }

  private fun applySgr(codes: List<Int>) {
    var i = 0
    while (i < codes.size) {
      when (val code = codes[i]) {
        0 -> resetAttrs()
        1 -> bold = true
        4 -> underline = true
        7 -> inverse = true
        22 -> bold = false
        24 -> underline = false
        27 -> inverse = false
        in 30..37 -> fgIndex = code - 30
        38 -> {
          if (i + 2 < codes.size && codes[i + 1] == 5) {
            fgIndex = codes[i + 2].coerceIn(0, 255)
            i += 2
          } else if (i + 4 < codes.size && codes[i + 1] == 2) {
            fgIndex = rgbToXterm256(codes[i + 2], codes[i + 3], codes[i + 4])
            i += 4
          }
        }
        39 -> fgIndex = TerminalCell.DEFAULT_FG
        in 40..47 -> bgIndex = code - 40
        48 -> {
          if (i + 2 < codes.size && codes[i + 1] == 5) {
            bgIndex = codes[i + 2].coerceIn(0, 255)
            i += 2
          } else if (i + 4 < codes.size && codes[i + 1] == 2) {
            bgIndex = rgbToXterm256(codes[i + 2], codes[i + 3], codes[i + 4])
            i += 4
          }
        }
        49 -> bgIndex = TerminalCell.DEFAULT_BG
        in 90..97 -> fgIndex = (code - 90) + 8
        in 100..107 -> bgIndex = (code - 100) + 8
      }
      i++
    }
  }

  private fun rgbToXterm256(r: Int, g: Int, b: Int): Int {
    val rr = r.coerceIn(0, 255)
    val gg = g.coerceIn(0, 255)
    val bb = b.coerceIn(0, 255)
    val r6 = (rr * 5 + 127) / 255
    val g6 = (gg * 5 + 127) / 255
    val b6 = (bb * 5 + 127) / 255
    return 16 + (36 * r6) + (6 * g6) + b6
  }

  private fun resetAttrs() {
    fgIndex = TerminalCell.DEFAULT_FG
    bgIndex = TerminalCell.DEFAULT_BG
    bold = false
    inverse = false
    underline = false
  }

  private fun clearLineRange(row: Int, startCol: Int, endCol: Int) {
    val line = screen[row]
    for (c in startCol.coerceAtLeast(0) until endCol.coerceAtMost(cols)) {
      line[c] = TerminalCell.BLANK
    }
  }

  private fun blankLine(width: Int): MutableList<TerminalCell> =
    MutableList(width) { TerminalCell.BLANK }
}
