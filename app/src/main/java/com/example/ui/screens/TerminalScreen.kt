package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.TerminalUiState
import com.example.cartridge.CartridgeInfo
import com.example.terminal.TerminalCell
import com.example.terminal.TerminalSnapshot
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val TERMINAL_INPUT_SENTINEL = "  "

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
fun TerminalScreen(
  activeCartridge: CartridgeInfo?,
  terminalState: TerminalUiState,
  onStartTerminal: () -> Unit,
  onSendInput: (String) -> Unit,
  onToggleCtrl: () -> Unit,
  onToggleAlt: () -> Unit,
  onResize: (Int, Int) -> Unit,
  onClear: () -> Unit,
  onOpenDiagnostics: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val clipboardManager = LocalClipboardManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val focusRequester = remember { FocusRequester() }
  val scrollState = rememberScrollState()
  val coroutineScope = rememberCoroutineScope()

  var inputBuffer by remember {
    mutableStateOf(
      TextFieldValue(
        text = TERMINAL_INPUT_SENTINEL,
        selection = TextRange(TERMINAL_INPUT_SENTINEL.length),
      )
    )
  }
  var lastComposedTail by remember { mutableStateOf("") }
  var isInputFocused by remember { mutableStateOf(false) }
  var feedbackToast by remember { mutableStateOf<String?>(null) }

  fun showTransientToast(msg: String) {
    feedbackToast = msg
  }

  LaunchedEffect(feedbackToast) {
    if (feedbackToast != null) {
      delay(1800)
      feedbackToast = null
    }
  }

  fun focusTerminalKeyboard(showIme: Boolean = true) {
    runCatching { focusRequester.requestFocus() }
    if (showIme) {
      keyboardController?.show()
    }
  }

  fun sendToTerminal(raw: String) {
    if (raw.isEmpty()) return
    if (!terminalState.isRunning && !terminalState.isStarting) {
      onStartTerminal()
    }
    onSendInput(raw)
    coroutineScope.launch {
      scrollState.scrollTo(scrollState.maxValue)
    }
  }

  fun copyAllTerminalText() {
    val plain = terminalState.snapshot.toPlainText()
    if (plain.isEmpty()) {
      showTransientToast("Terminal vacía")
    } else {
      clipboardManager.setText(AnnotatedString(plain))
      showTransientToast("Texto copiado")
    }
  }

  fun pasteFromClipboard() {
    val clipText = clipboardManager.getText()?.text
    if (clipText.isNullOrEmpty()) {
      showTransientToast("Portapapeles vacío")
    } else {
      val normalized = clipText.replace("\r\n", "\r").replace("\n", "\r")
      sendToTerminal(normalized)
      focusTerminalKeyboard(showIme = true)
      showTransientToast("Pegado (${clipText.length} car.)")
    }
  }

  LaunchedEffect(terminalState.isRunning) {
    if (terminalState.isRunning) {
      focusTerminalKeyboard(showIme = false)
    }
  }

  Column(
    modifier = modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    // Top Session Bar
    Surface(
      shape = RoundedCornerShape(14.dp),
      color = MaterialTheme.colorScheme.surfaceContainer,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = activeCartridge?.name ?: "Sin cartucho",
            style = MaterialTheme.typography.titleMedium,
          )
          val statusLabel = when {
            terminalState.isStarting -> "Iniciando shell..."
            terminalState.isRunning && isInputFocused -> "${terminalState.mode?.label ?: "Conectado"} · Teclado activo"
            terminalState.isRunning -> "${terminalState.mode?.label ?: "Conectado"} · Toca para escribir"
            terminalState.errorReason != null -> "Error de lanzamiento"
            else -> "Detenida"
          }
          Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelSmall,
            color = when {
              terminalState.isRunning -> MaterialTheme.colorScheme.primary
              terminalState.errorReason != null -> MaterialTheme.colorScheme.error
              else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
          )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(
            onClick = { focusTerminalKeyboard(showIme = true) },
            modifier = Modifier.testTag("terminal_keyboard_button"),
          ) {
            Icon(
              Icons.Filled.Keyboard,
              contentDescription = "Abrir teclado",
              tint = if (isInputFocused) {
                MaterialTheme.colorScheme.primary
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
            )
          }
          IconButton(
            onClick = onClear,
            modifier = Modifier.testTag("terminal_clear_button"),
          ) {
            Icon(Icons.Filled.ClearAll, contentDescription = "Limpiar terminal")
          }
          IconButton(
            onClick = onOpenDiagnostics,
            modifier = Modifier.testTag("terminal_diag_shortcut"),
          ) {
            Icon(
              Icons.Filled.BugReport,
              contentDescription = "Ver diagnóstico",
              tint = MaterialTheme.colorScheme.secondary,
            )
          }
          IconButton(
            onClick = {
              onStartTerminal()
              focusTerminalKeyboard(showIme = true)
            },
            modifier = Modifier.testTag("terminal_restart_button"),
          ) {
            Icon(
              if (terminalState.isRunning) Icons.Filled.Refresh else Icons.Filled.PlayArrow,
              contentDescription = "Iniciar o reiniciar terminal",
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }
    }

    if (terminalState.errorReason != null) {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("terminal_error_banner"),
      ) {
        Column(
          modifier = Modifier.padding(12.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = terminalState.errorReason,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
          )
          OutlinedButton(onClick = onOpenDiagnostics) {
            Text("Inspeccionar syscalls en Diagnóstico")
          }
        }
      }
    }

    // Direct-Interactive VT100 Viewport (Tap to type, Long-press to select/copy)
    val viewportBorderColor = if (isInputFocused && terminalState.isRunning) {
      Color(0xFF00E5A3).copy(alpha = 0.55f)
    } else {
      MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    }

    BoxWithConstraints(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .background(Color(0xFF070B10), RoundedCornerShape(14.dp))
        .border(1.dp, viewportBorderColor, RoundedCornerShape(14.dp))
        .pointerInput(terminalState.isRunning, terminalState.isStarting) {
          detectTapGestures(
            onTap = {
              if (!terminalState.isRunning && !terminalState.isStarting && terminalState.errorReason == null) {
                onStartTerminal()
              }
              focusTerminalKeyboard(showIme = true)
            }
          )
        }
        .padding(10.dp)
        .testTag("terminal_viewport"),
    ) {
      val textMeasurer = rememberTextMeasurer()
      val monoStyle = remember {
        TextStyle(
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = 13.sp,
          lineHeight = 17.sp,
        )
      }
      val charSize = remember(textMeasurer, monoStyle) {
        textMeasurer.measure("M", style = monoStyle).size
      }
      val density = LocalDensity.current
      val maxWidthPx = with(density) { maxWidth.toPx() }
      val maxHeightPx = with(density) { maxHeight.toPx() }

      val measuredCols = if (charSize.width > 0) (maxWidthPx / charSize.width).toInt().coerceIn(24, 140) else 52
      val measuredRows = if (charSize.height > 0) (maxHeightPx / charSize.height).toInt().coerceIn(8, 60) else 24

      LaunchedEffect(measuredCols, measuredRows) {
        onResize(measuredCols, measuredRows)
      }

      // Transparent direct-input bridge bound to the Android IME & hardware keyboard
      BasicTextField(
        value = inputBuffer,
        onValueChange = { newValue ->
          val edit = computeTerminalBufferEdit(lastComposedTail, newValue)
          inputBuffer = edit.nextFieldValue
          lastComposedTail = edit.nextSentTail
          edit.emittedChunks.forEach { chunk -> sendToTerminal(chunk) }
        },
        cursorBrush = SolidColor(Color.Transparent),
        keyboardOptions = KeyboardOptions(
          capitalization = KeyboardCapitalization.None,
          autoCorrectEnabled = false,
          keyboardType = KeyboardType.Ascii,
          imeAction = ImeAction.None,
        ),
        modifier = Modifier
          .align(Alignment.BottomStart)
          .size(1.dp)
          .alpha(0.01f)
          .focusRequester(focusRequester)
          .onFocusChanged { focusState ->
            isInputFocused = focusState.isFocused
          }
          .onPreviewKeyEvent { keyEvent ->
            handleTerminalHardwareKey(
              event = keyEvent,
              onSend = ::sendToTerminal,
              onPaste = ::pasteFromClipboard,
            )
          }
          .testTag("terminal_direct_input"),
      )

      if (terminalState.isStarting) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
      } else {
        val isNearBottom by remember {
          derivedStateOf { (scrollState.maxValue - scrollState.value) <= 120 }
        }
        val showScrollToBottom by remember {
          derivedStateOf { (scrollState.maxValue - scrollState.value) > 180 }
        }
        val rendered = remember(terminalState.snapshot.revision) {
          renderSnapshotText(terminalState.snapshot)
        }
        LaunchedEffect(terminalState.snapshot.revision) {
          if (isNearBottom) {
            scrollState.scrollTo(scrollState.maxValue)
          }
        }

        Column(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState),
        ) {
          SelectionContainer {
            Text(
              text = rendered,
              style = monoStyle,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("terminal_output_text"),
            )
          }
        }

        if (!terminalState.isRunning && terminalState.errorReason == null) {
          Surface(
            color = Color(0xFF0F172A).copy(alpha = 0.88f),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
          ) {
            Text(
              text = "Toca la terminal o ▶ para iniciar el shell",
              style = MaterialTheme.typography.labelMedium,
              color = Color(0xFF94A3B8),
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
          }
        }

        if (showScrollToBottom) {
          SmallFloatingActionButton(
            onClick = {
              coroutineScope.launch { scrollState.animateScrollTo(scrollState.maxValue) }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier
              .align(Alignment.BottomEnd)
              .padding(4.dp)
              .size(48.dp),
          ) {
            Icon(
              Icons.Filled.KeyboardArrowDown,
              contentDescription = "Ir al final de la terminal",
            )
          }
        }

        androidx.compose.animation.AnimatedVisibility(
          visible = feedbackToast != null,
          enter = fadeIn(),
          exit = fadeOut(),
          modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
        ) {
          Surface(
            color = Color(0xFF00E5A3),
            shape = RoundedCornerShape(8.dp),
          ) {
            Text(
              text = feedbackToast.orEmpty(),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = Color(0xFF070B10),
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
          }
        }
      }
    }

    // Quick Clipboard, Linux Commands & Special Keys Bar
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      val runQuick: (String) -> Unit = { cmd ->
        sendToTerminal("$cmd\r")
        focusTerminalKeyboard(showIme = true)
      }

      OutlinedButton(
        onClick = ::pasteFromClipboard,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.heightIn(min = 48.dp).testTag("terminal_paste_button"),
      ) {
        Icon(
          Icons.Filled.ContentPaste,
          contentDescription = "Pegar en la terminal",
          modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text("Pegar", style = MaterialTheme.typography.labelSmall)
      }

      OutlinedButton(
        onClick = ::copyAllTerminalText,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.heightIn(min = 48.dp).testTag("terminal_copy_button"),
      ) {
        Icon(
          Icons.Filled.ContentCopy,
          contentDescription = "Copiar contenido de la terminal",
          modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text("Copiar", style = MaterialTheme.typography.labelSmall)
      }

      SpecialKeyChip("TAB") { sendToTerminal("\t") }
      SpecialKeyChip("ESC") { sendToTerminal("\u001b") }
      FilterChip(
        selected = terminalState.ctrlArmed,
        onClick = {
          inputBuffer = TextFieldValue(TERMINAL_INPUT_SENTINEL, TextRange(TERMINAL_INPUT_SENTINEL.length))
          lastComposedTail = ""
          onToggleCtrl()
          focusTerminalKeyboard(showIme = true)
        },
        label = { Text("CTRL", style = MaterialTheme.typography.labelSmall) },
        modifier = Modifier.heightIn(min = 48.dp),
      )
      FilterChip(
        selected = terminalState.altArmed,
        onClick = {
          inputBuffer = TextFieldValue(TERMINAL_INPUT_SENTINEL, TextRange(TERMINAL_INPUT_SENTINEL.length))
          lastComposedTail = ""
          onToggleAlt()
          focusTerminalKeyboard(showIme = true)
        },
        label = { Text("ALT", style = MaterialTheme.typography.labelSmall) },
        modifier = Modifier.heightIn(min = 48.dp),
      )
      SpecialKeyChip("↑") { sendToTerminal("\u001b[A") }
      SpecialKeyChip("↓") { sendToTerminal("\u001b[B") }
      SpecialKeyChip("←") { sendToTerminal("\u001b[D") }
      SpecialKeyChip("→") { sendToTerminal("\u001b[C") }
      SpecialKeyChip("|") { sendToTerminal("|") }
      SpecialKeyChip("/") { sendToTerminal("/") }
      SpecialKeyChip("-") { sendToTerminal("-") }
      SpecialKeyChip("~") { sendToTerminal("~") }
      SpecialKeyChip("ls /") { runQuick("ls -la /") }
      SpecialKeyChip("alpine") { runQuick("cat /etc/alpine-release && uname -a && id") }
      SpecialKeyChip("apk ver") { runQuick("apk --version") }
      SpecialKeyChip("apk upd") { runQuick("apk update") }
    }
  }
}

private fun handleTerminalHardwareKey(
  event: KeyEvent,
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

  return when (event.key) {
    Key.Enter, Key.NumPadEnter -> {
      onSend("\r")
      true
    }
    Key.Backspace -> {
      onSend("\u007F")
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
    Key.DirectionUp -> {
      onSend("\u001b[A")
      true
    }
    Key.DirectionDown -> {
      onSend("\u001b[B")
      true
    }
    Key.DirectionRight -> {
      onSend("\u001b[C")
      true
    }
    Key.DirectionLeft -> {
      onSend("\u001b[D")
      true
    }
    else -> false
  }
}

@Composable
private fun SpecialKeyChip(label: String, onClick: () -> Unit) {
  OutlinedButton(
    onClick = onClick,
    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    shape = RoundedCornerShape(8.dp),
    modifier = Modifier.heightIn(min = 48.dp),
  ) {
    Text(label, style = MaterialTheme.typography.labelSmall)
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

private fun renderSnapshotText(snapshot: TerminalSnapshot): AnnotatedString = buildAnnotatedString {
  val defaultFg = Color(0xFFE2E8F0)
  val defaultBg = Color.Transparent

  snapshot.scrollbackLines.forEach { line ->
    val lastNonSpace = line.indexOfLast { it.ch != ' ' || it.bgColorIndex != TerminalCell.DEFAULT_BG }
    val renderLimit = (lastNonSpace + 1).coerceAtLeast(0)
    for (colIdx in 0 until renderLimit) {
      val cell = line[colIdx]
      val fg = ansiPalette.getOrNull(cell.fgColorIndex) ?: defaultFg
      val bg = ansiPalette.getOrNull(cell.bgColorIndex) ?: defaultBg
      val effectiveFg = if (cell.inverse) Color(0xFF070B10) else fg
      val effectiveBg = if (cell.inverse) fg else bg
      pushStyle(
        SpanStyle(
          color = effectiveFg,
          background = effectiveBg,
          fontWeight = if (cell.bold) FontWeight.Bold else FontWeight.Normal,
        )
      )
      append(cell.ch)
      pop()
    }
    append('\n')
  }

  snapshot.visibleLines.forEachIndexed { rowIdx, line ->
    val lastNonSpace = line.indexOfLast { it.ch != ' ' || it.bgColorIndex != TerminalCell.DEFAULT_BG }
    val renderLimit = if (rowIdx == snapshot.cursorRow) {
      maxOf(lastNonSpace + 1, snapshot.cursorCol + 1).coerceAtMost(line.size)
    } else {
      (lastNonSpace + 1).coerceAtLeast(0)
    }

    for (colIdx in 0 until renderLimit) {
      val cell = line[colIdx]
      val isCursor = rowIdx == snapshot.cursorRow && colIdx == snapshot.cursorCol
      val fg = ansiPalette.getOrNull(cell.fgColorIndex) ?: defaultFg
      val bg = ansiPalette.getOrNull(cell.bgColorIndex) ?: defaultBg

      val effectiveFg = if (isCursor || cell.inverse) Color(0xFF070B10) else fg
      val effectiveBg = when {
        isCursor -> Color(0xFF00E5A3)
        cell.inverse -> fg
        else -> bg
      }

      pushStyle(
        SpanStyle(
          color = effectiveFg,
          background = effectiveBg,
          fontWeight = if (cell.bold) FontWeight.Bold else FontWeight.Normal,
        )
      )
      append(cell.ch)
      pop()
    }
    if (rowIdx < snapshot.visibleLines.lastIndex) {
      append('\n')
    }
  }
}
