package com.example.ui.screens

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.terminal.TerminalCell
import com.example.terminal.TerminalSnapshot

internal const val TERMINAL_INPUT_SENTINEL = "  "
internal val TerminalDefaultFgColor = Color(0xFFE2E8F0)
private val TerminalCursorBgColor = Color(0xFF00E5A3)
private val TerminalCursorFgColor = Color(0xFF070B10)

internal data class TerminalBufferEdit(
  val nextFieldValue: TextFieldValue,
  val nextSentTail: String,
  val emittedChunks: List<String>,
)

internal fun computeTerminalBufferEdit(
  previousSentTail: String,
  newValue: TextFieldValue,
  sentinel: String = TERMINAL_INPUT_SENTINEL,
): TerminalBufferEdit {
  val newText = newValue.text
  if (newText.length < sentinel.length && sentinel.startsWith(newText)) {
    val bsCount = previousSentTail.length + (sentinel.length - newText.length)
    return TerminalBufferEdit(
      nextFieldValue = TextFieldValue(sentinel, TextRange(sentinel.length)),
      nextSentTail = "",
      emittedChunks = if (bsCount > 0) listOf("\u007F".repeat(bsCount)) else emptyList(),
    )
  }

  val tail = if (newText.startsWith(sentinel)) {
    newText.substring(sentinel.length)
  } else {
    newText
  }

  val common = commonPrefixLen(previousSentTail, tail)
  val bsCount = previousSentTail.length - common
  val added = tail.substring(common).replace("\r\n", "\r").replace("\n", "\r")
  val chunks = buildList {
    if (bsCount > 0) add("\u007F".repeat(bsCount))
    if (added.isNotEmpty()) add(added)
  }

  return if (newValue.composition != null) {
    TerminalBufferEdit(
      nextFieldValue = newValue,
      nextSentTail = tail,
      emittedChunks = chunks,
    )
  } else {
    TerminalBufferEdit(
      nextFieldValue = TextFieldValue(sentinel, TextRange(sentinel.length)),
      nextSentTail = "",
      emittedChunks = chunks,
    )
  }
}

private fun commonPrefixLen(a: String, b: String): Int {
  val max = minOf(a.length, b.length)
  var idx = 0
  while (idx < max && a[idx] == b[idx]) {
    idx++
  }
  return idx
}

@Composable
internal fun TerminalInputBridge(
  focusRequester: FocusRequester,
  resetTrigger: Int,
  applicationCursorKeys: Boolean = false,
  onFocusChanged: (Boolean) -> Unit,
  onSend: (String) -> Unit,
  onPaste: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var inputBuffer by remember {
    mutableStateOf(
      TextFieldValue(
        text = TERMINAL_INPUT_SENTINEL,
        selection = TextRange(TERMINAL_INPUT_SENTINEL.length),
      )
    )
  }
  var lastComposedTail by remember { mutableStateOf("") }

  LaunchedEffect(resetTrigger) {
    if (resetTrigger > 0) {
      inputBuffer = TextFieldValue(
        text = TERMINAL_INPUT_SENTINEL,
        selection = TextRange(TERMINAL_INPUT_SENTINEL.length),
      )
      lastComposedTail = ""
    }
  }

  BasicTextField(
    value = inputBuffer,
    onValueChange = { newValue ->
      val edit = computeTerminalBufferEdit(lastComposedTail, newValue)
      inputBuffer = edit.nextFieldValue
      lastComposedTail = edit.nextSentTail
      edit.emittedChunks.forEach(onSend)
    },
    cursorBrush = SolidColor(Color.Transparent),
    keyboardOptions = KeyboardOptions(
      capitalization = KeyboardCapitalization.None,
      autoCorrectEnabled = false,
      keyboardType = KeyboardType.Ascii,
      imeAction = ImeAction.None,
    ),
    modifier = modifier
      .size(1.dp)
      .alpha(0.01f)
      .focusRequester(focusRequester)
      .onFocusChanged { focusState -> onFocusChanged(focusState.isFocused) }
      .onPreviewKeyEvent { keyEvent ->
        handleTerminalHardwareKey(
          event = keyEvent,
          applicationCursorKeys = applicationCursorKeys,
          onSend = onSend,
          onPaste = onPaste,
        )
      }
      .testTag("terminal_direct_input"),
  )
}

internal fun handleTerminalHardwareKey(
  event: KeyEvent,
  applicationCursorKeys: Boolean = false,
  onSend: (String) -> Unit,
  onPaste: () -> Unit,
): Boolean {
  if (event.type != KeyEventType.KeyDown) return false

  if (event.isCtrlPressed && event.isShiftPressed && event.key == Key.V) {
    onPaste()
    return true
  }

  if (event.isCtrlPressed && !event.isShiftPressed) {
    val ctrlChar = when (event.key) {
      Key.A -> "\u0001"
      Key.B -> "\u0002"
      Key.C -> "\u0003"
      Key.D -> "\u0004"
      Key.E -> "\u0005"
      Key.F -> "\u0006"
      Key.K -> "\u000B"
      Key.L -> "\u000C"
      Key.N -> "\u000E"
      Key.P -> "\u0010"
      Key.R -> "\u0012"
      Key.U -> "\u0015"
      Key.W -> "\u0017"
      Key.X -> "\u0018"
      Key.Z -> "\u001A"
      else -> null
    }
    if (ctrlChar != null) {
      onSend(ctrlChar)
      return true
    }
  }

  val arrowPrefix = if (applicationCursorKeys) "\u001bO" else "\u001b["
  return when (event.key) {
    Key.Enter, Key.NumPadEnter -> {
      onSend("\r")
      true
    }
    Key.Backspace -> {
      onSend("\u007F")
      true
    }
    Key.Delete -> {
      onSend("\u001b[3~")
      true
    }
    Key.Tab -> {
      onSend("\t")
      true
    }
    Key.Escape -> {
      onSend("\u001b")
      true
    }
    Key.MoveHome -> {
      onSend("${arrowPrefix}H")
      true
    }
    Key.MoveEnd -> {
      onSend("${arrowPrefix}F")
      true
    }
    Key.PageUp -> {
      onSend("\u001b[5~")
      true
    }
    Key.PageDown -> {
      onSend("\u001b[6~")
      true
    }
    Key.DirectionUp -> {
      onSend("${arrowPrefix}A")
      true
    }
    Key.DirectionDown -> {
      onSend("${arrowPrefix}B")
      true
    }
    Key.DirectionRight -> {
      onSend("${arrowPrefix}C")
      true
    }
    Key.DirectionLeft -> {
      onSend("${arrowPrefix}D")
      true
    }
    else -> false
  }
}

private val ansiPalette = listOf(
  Color(0xFF1E293B), // 0 black
  Color(0xFFFF5C6C), // 1 red
  Color(0xFF00E5A3), // 2 green
  Color(0xFFFFB020), // 3 yellow
  Color(0xFF38BDF8), // 4 blue
  Color(0xFFC084FC), // 5 magenta
  Color(0xFF2DD4BF), // 6 cyan
  Color(0xFFE2E8F0), // 7 white
  Color(0xFF64748B), // 8 bright black
  Color(0xFFFDA4AF), // 9 bright red
  Color(0xFF6EE7B7), // 10 bright green
  Color(0xFFFDE68A), // 11 bright yellow
  Color(0xFF7DD3FC), // 12 bright blue
  Color(0xFFD8B4FE), // 13 bright magenta
  Color(0xFF5EEAD4), // 14 bright cyan
  Color(0xFFFFFFFF), // 15 bright white
)

internal fun xterm256Color(index: Int): Color? {
  if (index < 0 || index > 255) return null
  if (index < 16) return ansiPalette[index]
  if (index < 232) {
    val cube = index - 16
    val r6 = cube / 36
    val g6 = (cube % 36) / 6
    val b6 = cube % 6
    fun level(v: Int): Int = if (v == 0) 0 else 55 + v * 40
    return Color(red = level(r6), green = level(g6), blue = level(b6))
  }
  val gray = 8 + (index - 232) * 10
  return Color(red = gray, green = gray, blue = gray)
}

internal fun renderScrollbackText(lines: List<List<TerminalCell>>): AnnotatedString =
  renderLinesToAnnotatedString(
    lines = lines,
    cursorRow = -1,
    cursorCol = -1,
    appendTrailingNewline = false,
  )

internal fun renderVisibleText(snapshot: TerminalSnapshot): AnnotatedString =
  renderLinesToAnnotatedString(
    lines = snapshot.visibleLines,
    cursorRow = if (snapshot.cursorVisible) snapshot.cursorRow else -1,
    cursorCol = if (snapshot.cursorVisible) snapshot.cursorCol else -1,
    appendTrailingNewline = false,
  )

/**
 * Coalesces adjacent cells sharing identical attributes into single SpanStyle runs and omits
 * spans completely for default-styled text, cutting Compose layout cost dramatically on keystrokes.
 */
internal fun renderLinesToAnnotatedString(
  lines: List<List<TerminalCell>>,
  cursorRow: Int,
  cursorCol: Int,
  appendTrailingNewline: Boolean,
): AnnotatedString = buildAnnotatedString {
  lines.forEachIndexed { rowIdx, line ->
    val lastNonSpace = line.indexOfLast {
      it.ch != ' ' || it.bgColorIndex != TerminalCell.DEFAULT_BG || it.underline
    }
    val renderLimit = if (rowIdx == cursorRow) {
      maxOf(lastNonSpace + 1, cursorCol + 1).coerceAtMost(line.size)
    } else {
      (lastNonSpace + 1).coerceAtLeast(0)
    }

    var runStart = 0
    while (runStart < renderLimit) {
      val firstCell = line[runStart]
      val firstCursor = rowIdx == cursorRow && runStart == cursorCol
      val fgIdx = firstCell.fgColorIndex
      val bgIdx = firstCell.bgColorIndex
      val bold = firstCell.bold
      val inverse = firstCell.inverse
      val underline = firstCell.underline

      var runEnd = runStart + 1
      if (!firstCursor) {
        while (runEnd < renderLimit) {
          if (rowIdx == cursorRow && runEnd == cursorCol) break
          val next = line[runEnd]
          if (next.fgColorIndex != fgIdx ||
            next.bgColorIndex != bgIdx ||
            next.bold != bold ||
            next.inverse != inverse ||
            next.underline != underline
          ) {
            break
          }
          runEnd++
        }
      }

      val isDefaultRun = !firstCursor &&
        fgIdx == TerminalCell.DEFAULT_FG &&
        bgIdx == TerminalCell.DEFAULT_BG &&
        !bold &&
        !inverse &&
        !underline

      if (isDefaultRun) {
        for (c in runStart until runEnd) append(line[c].ch)
      } else {
        val fg = xterm256Color(fgIdx) ?: TerminalDefaultFgColor
        val bg = xterm256Color(bgIdx) ?: Color.Transparent
        val effectiveFg = if (firstCursor || inverse) TerminalCursorFgColor else fg
        val effectiveBg = when {
          firstCursor -> TerminalCursorBgColor
          inverse -> fg
          else -> bg
        }
        pushStyle(
          SpanStyle(
            color = effectiveFg,
            background = effectiveBg,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            textDecoration = if (underline) TextDecoration.Underline else TextDecoration.None,
          )
        )
        for (c in runStart until runEnd) append(line[c].ch)
        pop()
      }
      runStart = runEnd
    }

    if (appendTrailingNewline || rowIdx < lines.lastIndex) {
      append('\n')
    }
  }
}
