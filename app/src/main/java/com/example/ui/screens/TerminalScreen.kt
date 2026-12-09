package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.TerminalUiState
import com.example.cartridge.CartridgeInfo
import com.example.cartridge.PackageEcosystem
import com.example.terminal.PackageTaskStatus
import com.example.terminal.TerminalColorTheme
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TerminalScreen(
  activeCartridge: CartridgeInfo?,
  terminalState: TerminalUiState,
  onStartTerminal: () -> Unit,
  onSendInput: (String) -> Unit,
  onToggleCtrl: () -> Unit,
  onToggleAlt: () -> Unit,
  onToggleShell: () -> Unit,
  onResize: (Int, Int) -> Unit,
  onClear: () -> Unit,
  onOpenPackages: () -> Unit,
  onOpenDiagnostics: () -> Unit,
  modifier: Modifier = Modifier,
  onZoomOut: () -> Unit = {},
  onZoomIn: () -> Unit = {},
  onNewTab: () -> Unit = {},
  onSelectTab: (String) -> Unit = {},
  onCloseTab: (String) -> Unit = {},
  onSelectTheme: (TerminalColorTheme) -> Unit = {},
  onRunPackageOperation: (title: String, command: String, ecosystem: PackageEcosystem) -> Unit = { _, _, _ -> },
  onTogglePackageRawLog: () -> Unit = {},
  onCancelPackageTask: () -> Unit = {},
  onDismissPackageTask: () -> Unit = {},
) {
  val clipboardManager = LocalClipboardManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val focusRequester = remember { FocusRequester() }
  val scrollState = rememberScrollState()
  val coroutineScope = rememberCoroutineScope()

  var resetInputCounter by remember { mutableIntStateOf(0) }
  var isInputFocused by remember { mutableStateOf(false) }
  var feedbackToast by remember { mutableStateOf<String?>(null) }
  var showThemeMenu by remember { mutableStateOf(false) }

  val theme = terminalState.terminalThemeOrDefault()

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

  val isNearBottom by remember {
    derivedStateOf { (scrollState.maxValue - scrollState.value) <= 120 }
  }
  val showScrollToBottom by remember {
    derivedStateOf { (scrollState.maxValue - scrollState.value) > 180 }
  }

  fun sendToTerminal(raw: String) {
    if (raw.isEmpty()) return
    if (!terminalState.isRunning && !terminalState.isStarting) {
      onStartTerminal()
    }
    onSendInput(raw)
    if (!isNearBottom) {
      coroutineScope.launch { scrollState.scrollTo(scrollState.maxValue) }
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

  val distroLower = activeCartridge?.distroSummary.orEmpty().lowercase()
  val activeEcosystem = remember(distroLower) {
    when {
      "debian" in distroLower || "ubuntu" in distroLower -> PackageEcosystem.APT
      "arch" in distroLower -> PackageEcosystem.PACMAN
      else -> PackageEcosystem.APK
    }
  }

  Column(
    modifier = modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    // Session Tabs Strip (Multi-PTY concurrency)
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      terminalState.sessions.forEach { tab ->
        val selected = tab.sessionId == terminalState.activeSessionId
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          FilterChip(
            selected = selected,
            onClick = { onSelectTab(tab.sessionId) },
            leadingIcon = {
              Box(
                modifier = Modifier
                  .size(8.dp)
                  .clip(CircleShape)
                  .background(
                    if (tab.isRunning) theme.accent else MaterialTheme.colorScheme.outline
                  )
              )
            },
            label = { Text(tab.title, style = MaterialTheme.typography.labelSmall) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("terminal_tab_${tab.sessionId}"),
          )
          if (selected && terminalState.sessions.size > 1) {
            IconButton(
              onClick = { onCloseTab(tab.sessionId) },
              modifier = Modifier.testTag("terminal_close_tab_${tab.sessionId}"),
            ) {
              Icon(
                Icons.Filled.Close,
                contentDescription = "Cerrar sesión ${tab.title}",
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }
      }
      AssistChip(
        onClick = {
          onNewTab()
          focusTerminalKeyboard(showIme = true)
        },
        leadingIcon = {
          Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
        },
        label = { Text("Nueva", style = MaterialTheme.typography.labelSmall) },
        modifier = Modifier.heightIn(min = 48.dp).testTag("terminal_new_tab_button"),
      )
    }

    // Modern Top Session Bar
    Surface(
      shape = RoundedCornerShape(16.dp),
      color = MaterialTheme.colorScheme.surfaceContainer,
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
      tonalElevation = 3.dp,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          val distroTag = activeCartridge?.distroSummary?.takeIf { it.isNotBlank() }
          Text(
            text = distroTag ?: activeCartridge?.name ?: "Sin cartucho",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          val dims = "${terminalState.snapshot.cols}×${terminalState.snapshot.rows}"
          val fontLabel = "${terminalState.fontSizeSp}sp"
          val statusLabel = when {
            terminalState.isStarting -> "Iniciando shell ($dims)..."
            terminalState.isRunning && isInputFocused -> "${terminalState.mode?.label ?: "Conectado"} · $dims · $fontLabel · Teclado"
            terminalState.isRunning -> "${terminalState.mode?.label ?: "Conectado"} · $dims · $fontLabel"
            terminalState.errorReason != null -> "Error de lanzamiento"
            else -> "Detenida · $dims · $fontLabel"
          }
          Text(
            text = statusLabel,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = when {
              terminalState.isRunning -> theme.accent
              terminalState.errorReason != null -> MaterialTheme.colorScheme.error
              else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
          )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
          Box {
            IconButton(
              onClick = { showThemeMenu = true },
              modifier = Modifier.testTag("terminal_theme_button"),
            ) {
              Icon(
                Icons.Filled.Palette,
                contentDescription = "Cambiar tema de terminal",
                tint = theme.accent,
              )
            }
            DropdownMenu(
              expanded = showThemeMenu,
              onDismissRequest = { showThemeMenu = false },
            ) {
              TerminalColorTheme.entries.forEach { candidate ->
                DropdownMenuItem(
                  text = { Text(candidate.label) },
                  leadingIcon = {
                    Box(
                      modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(candidate.accent)
                        .border(1.dp, candidate.bgTop, CircleShape)
                    )
                  },
                  trailingIcon = {
                    if (candidate == theme) {
                      Icon(Icons.Filled.Check, contentDescription = null, tint = candidate.accent)
                    }
                  },
                  onClick = {
                    showThemeMenu = false
                    onSelectTheme(candidate)
                    showTransientToast("Tema: ${candidate.label}")
                  },
                  modifier = Modifier.testTag("terminal_theme_${candidate.id}"),
                )
              }
            }
          }

          IconButton(
            onClick = { focusTerminalKeyboard(showIme = true) },
            modifier = Modifier.testTag("terminal_keyboard_button"),
          ) {
            Icon(
              Icons.Filled.Keyboard,
              contentDescription = "Abrir teclado",
              tint = if (isInputFocused) {
                theme.accent
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
            )
          }
          IconButton(
            onClick = onOpenPackages,
            modifier = Modifier.testTag("terminal_packages_button"),
          ) {
            Icon(
              Icons.Filled.Inventory2,
              contentDescription = "Gestionar paquetes",
              tint = MaterialTheme.colorScheme.secondary,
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
        shape = RoundedCornerShape(14.dp),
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

    // Modern Atmospheric VT100 Viewport + Console Window Chrome + Live Package Progress Overlay
    val viewportBorderColor by animateColorAsState(
      targetValue = if (isInputFocused && terminalState.isRunning) {
        theme.accent.copy(alpha = 0.7f)
      } else {
        theme.borderUnfocused
      },
      label = "viewport_border",
    )

    Column(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .clip(RoundedCornerShape(18.dp))
        .background(
          Brush.verticalGradient(
            colors = listOf(theme.bgTop, theme.bgBottom)
          )
        )
        .border(1.2.dp, viewportBorderColor, RoundedCornerShape(18.dp))
        .testTag("terminal_viewport"),
    ) {
      // Sleek Window-Chrome Header inside Terminal Frame
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(theme.headerBg)
          .padding(horizontal = 12.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val statusDotColor = when {
            terminalState.isRunning -> theme.accent
            terminalState.isStarting -> Color(0xFFFBBF24)
            terminalState.errorReason != null -> Color(0xFFEF4444)
            else -> theme.defaultFg.copy(alpha = 0.35f)
          }
          Box(Modifier.size(8.dp).clip(CircleShape).background(statusDotColor))
          Box(Modifier.size(8.dp).clip(CircleShape).background(theme.defaultFg.copy(alpha = 0.2f)))
          Box(Modifier.size(8.dp).clip(CircleShape).background(theme.defaultFg.copy(alpha = 0.14f)))
          Spacer(Modifier.width(4.dp))
          Text(
            text = "${activeCartridge?.id ?: "kernelia"} · ${if (terminalState.preferBash) "bash" else "sh"}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = theme.defaultFg.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        Surface(
          shape = RoundedCornerShape(6.dp),
          color = theme.accent.copy(alpha = 0.14f),
        ) {
          Text(
            text = theme.label,
            style = MaterialTheme.typography.labelSmall,
            color = theme.accent,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
          )
        }
      }
      HorizontalDivider(color = theme.borderUnfocused.copy(alpha = 0.8f))

      val activeTask = terminalState.packageTask

      BoxWithConstraints(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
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
          .padding(10.dp),
      ) {
        val textMeasurer = rememberTextMeasurer()
        val fontSizeSp = terminalState.fontSizeSp.coerceIn(10, 18)
        val monoStyle = remember(fontSizeSp) {
          TextStyle(
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp + 4).sp,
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
          if (measuredCols != terminalState.snapshot.cols || measuredRows != terminalState.snapshot.rows) {
            delay(70)
            onResize(measuredCols, measuredRows)
          }
        }

        // Isolated IME & hardware keyboard input bridge so composing updates never recompose the viewport
        TerminalInputBridge(
          focusRequester = focusRequester,
          resetTrigger = resetInputCounter,
          applicationCursorKeys = terminalState.snapshot.applicationCursorKeys,
          onFocusChanged = { focused -> isInputFocused = focused },
          onSend = ::sendToTerminal,
          onPaste = ::pasteFromClipboard,
          modifier = Modifier.align(Alignment.BottomStart),
        )

        if (terminalState.isStarting && activeTask == null) {
          Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = theme.accent)
          }
        } else {
          val scrollbackRendered = remember(terminalState.snapshot.scrollbackRevision, theme) {
            if (terminalState.snapshot.scrollbackCount > 0) {
              renderScrollbackText(terminalState.snapshot.scrollbackLines, theme = theme)
            } else {
              AnnotatedString("")
            }
          }
          val visibleRendered = remember(terminalState.snapshot.revision, theme) {
            renderVisibleText(terminalState.snapshot, theme = theme)
          }

          LaunchedEffect(terminalState.snapshot.revision) {
            if (terminalState.snapshot.scrollbackCount == 0 && scrollState.value > 0) {
              scrollState.scrollTo(0)
            } else if (isNearBottom) {
              scrollState.scrollTo(scrollState.maxValue)
            }
          }
          LaunchedEffect(measuredRows, isInputFocused) {
            if (isInputFocused) {
              scrollState.scrollTo(scrollState.maxValue)
            }
          }

          Column(
            modifier = Modifier
              .fillMaxSize()
              .verticalScroll(scrollState),
          ) {
            SelectionContainer {
              Column(modifier = Modifier.fillMaxWidth()) {
                if (terminalState.snapshot.scrollbackCount > 0) {
                  Text(
                    text = scrollbackRendered,
                    style = monoStyle,
                    color = theme.defaultFg,
                    modifier = Modifier.fillMaxWidth(),
                  )
                }
                Text(
                  text = visibleRendered,
                  style = monoStyle,
                  color = theme.defaultFg,
                  modifier = Modifier
                    .fillMaxWidth()
                    .testTag("terminal_output_text"),
                )
              }
            }
          }

          if (!terminalState.isRunning && terminalState.errorReason == null && activeTask == null) {
            Surface(
              color = theme.headerBg.copy(alpha = 0.92f),
              shape = RoundedCornerShape(12.dp),
              border = BorderStroke(1.dp, theme.borderUnfocused),
              modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
            ) {
              Text(
                text = "Toca la terminal o ▶ para iniciar el shell",
                style = MaterialTheme.typography.labelMedium,
                color = theme.defaultFg.copy(alpha = 0.8f),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
              )
            }
          }

          if (showScrollToBottom && activeTask == null) {
            SmallFloatingActionButton(
              onClick = {
                coroutineScope.launch { scrollState.animateScrollTo(scrollState.maxValue) }
              },
              containerColor = theme.headerBg,
              contentColor = theme.accent,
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
        }

        // Compose Package Installer Visual Overlay (keeps raw technical output completely out of the terminal)
        androidx.compose.animation.AnimatedVisibility(
          visible = activeTask != null,
          enter = fadeIn(),
          exit = fadeOut(),
          modifier = Modifier.fillMaxSize(),
        ) {
          if (activeTask != null) {
            PackageInstallOverlay(
              task = activeTask,
              theme = theme,
              onToggleRawLog = onTogglePackageRawLog,
              onCancel = onCancelPackageTask,
              onDismiss = onDismissPackageTask,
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
            color = theme.accent,
            shape = RoundedCornerShape(10.dp),
          ) {
            Text(
              text = feedbackToast.orEmpty(),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
              color = theme.cursorFg,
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
        shape = RoundedCornerShape(10.dp),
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
        shape = RoundedCornerShape(10.dp),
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
      SpecialKeyChip("^C") { sendToTerminal("\u0003") }
      SpecialKeyChip("^D") { sendToTerminal("\u0004") }
      FilterChip(
        selected = terminalState.ctrlArmed,
        onClick = {
          resetInputCounter++
          onToggleCtrl()
          focusTerminalKeyboard(showIme = true)
        },
        label = { Text("CTRL", style = MaterialTheme.typography.labelSmall) },
        modifier = Modifier.heightIn(min = 48.dp),
      )
      FilterChip(
        selected = terminalState.altArmed,
        onClick = {
          resetInputCounter++
          onToggleAlt()
          focusTerminalKeyboard(showIme = true)
        },
        label = { Text("ALT", style = MaterialTheme.typography.labelSmall) },
        modifier = Modifier.heightIn(min = 48.dp),
      )
      val arrowPrefix = if (terminalState.snapshot.applicationCursorKeys) "\u001bO" else "\u001b["
      SpecialKeyChip("↑") { sendToTerminal("${arrowPrefix}A") }
      SpecialKeyChip("↓") { sendToTerminal("${arrowPrefix}B") }
      SpecialKeyChip("←") { sendToTerminal("${arrowPrefix}D") }
      SpecialKeyChip("→") { sendToTerminal("${arrowPrefix}C") }
      SpecialKeyChip("HOME", Modifier.testTag("terminal_home_key")) { sendToTerminal("${arrowPrefix}H") }
      SpecialKeyChip("END", Modifier.testTag("terminal_end_key")) { sendToTerminal("${arrowPrefix}F") }
      SpecialKeyChip("PGUP", Modifier.testTag("terminal_pgup_key")) { sendToTerminal("\u001b[5~") }
      SpecialKeyChip("PGDN", Modifier.testTag("terminal_pgdn_key")) { sendToTerminal("\u001b[6~") }
      OutlinedButton(
        onClick = onZoomOut,
        enabled = terminalState.fontSizeSp > 10,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.heightIn(min = 48.dp).testTag("terminal_zoom_out_button"),
      ) {
        Text("A-", style = MaterialTheme.typography.labelSmall)
      }
      OutlinedButton(
        onClick = onZoomIn,
        enabled = terminalState.fontSizeSp < 18,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.heightIn(min = 48.dp).testTag("terminal_zoom_in_button"),
      ) {
        Text("A+", style = MaterialTheme.typography.labelSmall)
      }
      SpecialKeyChip("|") { sendToTerminal("|") }
      SpecialKeyChip("/") { sendToTerminal("/") }
      SpecialKeyChip("-") { sendToTerminal("-") }
      SpecialKeyChip("~") { sendToTerminal("~") }
      SpecialKeyChip(":") { sendToTerminal(":") }
      SpecialKeyChip(">") { sendToTerminal(">") }
      SpecialKeyChip("ls /") { runQuick("ls -la /") }
      SpecialKeyChip("sistema") { runQuick("cat /etc/os-release 2>/dev/null; uname -a && id") }
      if (terminalState.hasBashAvailable) {
        FilterChip(
          selected = terminalState.preferBash,
          onClick = {
            onToggleShell()
            focusTerminalKeyboard(showIme = true)
          },
          label = {
            Text(
              text = if (terminalState.preferBash) "shell: bash" else "shell: sh",
              style = MaterialTheme.typography.labelSmall,
            )
          },
          modifier = Modifier.heightIn(min = 48.dp).testTag("terminal_shell_chip"),
        )
      }
      SpecialKeyChip("${activeEcosystem.cliName} upd") {
        onRunPackageOperation(
          "Actualizando índices (${activeEcosystem.cliName})",
          activeEcosystem.updateCommand(),
          activeEcosystem,
        )
      }
      SpecialKeyChip("${activeEcosystem.cliName} upg") {
        onRunPackageOperation(
          "Actualizando sistema (${activeEcosystem.cliName})",
          activeEcosystem.upgradeCommand(),
          activeEcosystem,
        )
      }
      SpecialKeyChip("${activeEcosystem.cliName} nano") {
        onRunPackageOperation(
          "Instalando nano",
          activeEcosystem.installCommand("nano"),
          activeEcosystem,
        )
      }
    }
  }
}

private fun TerminalUiState.terminalThemeOrDefault(): TerminalColorTheme = theme

@Composable
private fun SpecialKeyChip(
  label: String,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  OutlinedButton(
    onClick = onClick,
    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    shape = RoundedCornerShape(10.dp),
    modifier = modifier.heightIn(min = 48.dp),
  ) {
    Text(label, style = MaterialTheme.typography.labelSmall)
  }
}
