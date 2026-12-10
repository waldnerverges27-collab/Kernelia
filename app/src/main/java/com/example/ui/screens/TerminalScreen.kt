package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.example.terminal.TerminalColorTheme
import com.example.terminal.TerminalCommandCapsule
import com.example.terminal.TerminalViewMode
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
  onInspectCowChanges: () -> Unit = {},
  onToggleViewMode: () -> Unit = {},
  onToggleXRay: () -> Unit = {},
  onSaveCapsuleAsScript: (TerminalCommandCapsule) -> String? = { null },
  cartridges: List<CartridgeInfo> = emptyList(),
  onToggleSplit: () -> Unit = {},
  onToggleBroadcast: () -> Unit = {},
  onSetSplitFocusSecondary: (Boolean) -> Unit = {},
  onSelectSecondaryCartridge: (CartridgeInfo) -> Unit = {},
  onResizeSecondary: (Int, Int) -> Unit = { _, _ -> },
  isImeVisible: Boolean = false,
) {
  val clipboardManager = LocalClipboardManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val focusRequester = remember { FocusRequester() }
  val scrollState = rememberScrollState()
  val coroutineScope = rememberCoroutineScope()

  var resetInputCounter by remember { mutableIntStateOf(0) }
  var isInputFocused by remember { mutableStateOf(false) }
  var feedbackToast by remember { mutableStateOf<String?>(null) }
  var trackpadEnabled by remember { mutableStateOf(false) }
  var showCommandPalette by remember { mutableStateOf(false) }
  var zenFocusEnabled by remember { mutableStateOf(false) }
  var splitSideBySideOverride by remember { mutableStateOf<Boolean?>(null) }
  var isWideViewport by remember { mutableStateOf(false) }
  var puckAnchorTopOverride by remember { mutableStateOf<Boolean?>(null) }

  val isCompactChrome = isImeVisible || zenFocusEnabled

  val theme = terminalState.theme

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
    modifier = modifier
      .fillMaxSize()
      .padding(
        horizontal = if (isCompactChrome) 6.dp else 10.dp,
        vertical = if (isCompactChrome) 4.dp else 6.dp,
      ),
    verticalArrangement = Arrangement.spacedBy(if (isCompactChrome) 4.dp else 6.dp),
  ) {
    AnimatedVisibility(
      visible = !zenFocusEnabled,
      enter = fadeIn() + expandVertically(),
      exit = fadeOut() + shrinkVertically(),
    ) {
      TerminalUnifiedTopBar(
        activeCartridge = activeCartridge,
        terminalState = terminalState,
        theme = theme,
        isInputFocused = isInputFocused,
        isImeVisible = isImeVisible,
        trackpadEnabled = trackpadEnabled,
        zenFocusEnabled = zenFocusEnabled,
        onStartOrRestart = {
          onStartTerminal()
          focusTerminalKeyboard(showIme = true)
        },
        onToggleKeyboard = {
          if (isImeVisible) {
            keyboardController?.hide()
          } else {
            focusTerminalKeyboard(showIme = true)
          }
        },
        onSelectTab = onSelectTab,
        onCloseTab = onCloseTab,
        onNewTab = {
          onNewTab()
          focusTerminalKeyboard(showIme = true)
        },
        onInspectCowChanges = onInspectCowChanges,
        onOpenPackages = onOpenPackages,
        onToggleSplit = onToggleSplit,
        onToggleTrackpad = { trackpadEnabled = !trackpadEnabled },
        onOpenCommandPalette = { showCommandPalette = true },
        onToggleViewMode = onToggleViewMode,
        onToggleXRay = onToggleXRay,
        onToggleZenFocus = { zenFocusEnabled = !zenFocusEnabled },
        onToggleShell = onToggleShell,
        onSelectTheme = { candidate ->
          onSelectTheme(candidate)
          showTransientToast("Tema: ${candidate.label}")
        },
        onClear = onClear,
        onOpenDiagnostics = onOpenDiagnostics,
      )
    }

    AnimatedVisibility(
      visible = zenFocusEnabled,
      enter = fadeIn() + expandVertically(),
      exit = fadeOut() + shrinkVertically(),
    ) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = theme.headerBg.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, theme.accent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag("terminal_zen_bar"),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "${activeCartridge?.distroSummary?.takeIf { it.isNotBlank() } ?: activeCartridge?.name ?: "Kernelia"} · ${terminalState.snapshot.cols}×${terminalState.snapshot.rows}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = theme.defaultFg.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          OutlinedButton(
            onClick = { zenFocusEnabled = false },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.heightIn(min = 34.dp).testTag("terminal_zen_focus_exit"),
          ) {
            Icon(
              Icons.Filled.CloseFullscreen,
              contentDescription = "Salir de Modo Enfoque",
              tint = theme.accent,
              modifier = Modifier.size(14.dp),
            )
            Text(
              text = " Salir enfoque",
              style = MaterialTheme.typography.labelSmall,
              color = theme.accent,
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

    // Modern Atmospheric VT100 Viewport + Kernelia COW Telemetry Header + Radial Trackpad Puck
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
      AnimatedVisibility(visible = terminalState.xrayEnabled) {
        TerminalXRayBar(terminalState = terminalState, theme = theme)
      }

      val useSideBySideSplit = splitSideBySideOverride ?: isWideViewport
      AnimatedVisibility(
        visible = terminalState.splitEnabled && terminalState.secondaryPane != null && !terminalState.snapshot.isAltScreen
      ) {
        TerminalSplitControlsBar(
          terminalState = terminalState,
          cartridges = cartridges,
          theme = theme,
          isSideBySide = useSideBySideSplit,
          onToggleOrientation = { splitSideBySideOverride = !useSideBySideSplit },
          onToggleBroadcast = onToggleBroadcast,
          onSelectSecondaryCartridge = onSelectSecondaryCartridge,
        )
      }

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
          .padding(if (isCompactChrome) 6.dp else 8.dp),
      ) {
        LaunchedEffect(maxWidth) {
          isWideViewport = maxWidth >= 600.dp
        }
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
        } else if (
          terminalState.viewMode == TerminalViewMode.CAPSULES &&
            !terminalState.snapshot.isAltScreen &&
            !terminalState.splitEnabled
        ) {
          TerminalCapsulesView(
            capsules = terminalState.capsules,
            theme = theme,
            fontSizeSp = fontSizeSp,
            onRerunCommand = { cmd ->
              sendToTerminal("$cmd\r")
              focusTerminalKeyboard(showIme = true)
            },
            onCopyOutput = { capsule ->
              val textToCopy = capsule.outputText.ifBlank { capsule.command }
              clipboardManager.setText(AnnotatedString(textToCopy))
              showTransientToast("Cápsula copiada")
            },
            onSaveAsScript = { capsule ->
              val savedPath = onSaveCapsuleAsScript(capsule)
              if (savedPath != null) {
                showTransientToast("Guardado: $savedPath")
              } else {
                showTransientToast("Sin cartucho activo")
              }
            },
            onInspectCowChanges = onInspectCowChanges,
          )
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

          val secondaryPane = terminalState.secondaryPane
          val showSplit = terminalState.splitEnabled &&
            secondaryPane != null &&
            !terminalState.snapshot.isAltScreen

          if (showSplit && secondaryPane != null) {
            val useSideBySide = splitSideBySideOverride ?: (maxWidth >= 600.dp)
            val primaryFocused = !terminalState.splitFocusSecondary || terminalState.broadcastInput
            val targetPrimaryWeight = when {
              terminalState.broadcastInput -> 0.5f
              terminalState.splitFocusSecondary -> 0.36f
              else -> 0.64f
            }
            val animatedPrimaryWeight by animateFloatAsState(
              targetValue = targetPrimaryWeight,
              label = "split_primary_weight",
            )
            val primaryPaneContent: @Composable (Modifier) -> Unit = { paneModifier ->
              Column(
                modifier = paneModifier
                  .clip(RoundedCornerShape(10.dp))
                  .border(
                    1.2.dp,
                    if (primaryFocused) theme.accent.copy(alpha = 0.78f) else theme.borderUnfocused.copy(alpha = 0.85f),
                    RoundedCornerShape(10.dp),
                  )
                  .pointerInput(Unit) {
                    detectTapGestures(onTap = {
                      onSetSplitFocusSecondary(false)
                      focusTerminalKeyboard(showIme = true)
                    })
                  }
                  .padding(6.dp)
                  .verticalScroll(scrollState)
                  .testTag("terminal_primary_pane"),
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
            }

            if (useSideBySide) {
              Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                primaryPaneContent(Modifier.weight(1f).fillMaxSize())
                TerminalSecondaryPaneCard(
                  pane = secondaryPane,
                  theme = theme,
                  fontSizeSp = fontSizeSp,
                  isFocused = terminalState.splitFocusSecondary,
                  isBroadcastActive = terminalState.broadcastInput,
                  onFocusPane = {
                    onSetSplitFocusSecondary(true)
                    focusTerminalKeyboard(showIme = true)
                  },
                  onResizeSecondary = onResizeSecondary,
                  modifier = Modifier.weight(1f).fillMaxSize(),
                )
              }
            } else {
              Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                primaryPaneContent(Modifier.weight(animatedPrimaryWeight).fillMaxWidth())
                TerminalSecondaryPaneCard(
                  pane = secondaryPane,
                  theme = theme,
                  fontSizeSp = fontSizeSp,
                  isFocused = terminalState.splitFocusSecondary,
                  isBroadcastActive = terminalState.broadcastInput,
                  onFocusPane = {
                    onSetSplitFocusSecondary(true)
                    focusTerminalKeyboard(showIme = true)
                  },
                  onResizeSecondary = onResizeSecondary,
                  modifier = Modifier.weight((1f - animatedPrimaryWeight).coerceAtLeast(0.28f)).fillMaxWidth(),
                )
              }
            }
          } else {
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

          val puckAtTop = puckAnchorTopOverride ?: (isCompactChrome || showSplit)
          val compactPuck = isCompactChrome || showSplit || maxHeight < 290.dp

          androidx.compose.animation.AnimatedVisibility(
            visible = trackpadEnabled && activeTask == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
              .align(if (puckAtTop) Alignment.TopEnd else Alignment.BottomEnd)
              .padding(
                top = if (puckAtTop) 4.dp else 0.dp,
                bottom = if (!puckAtTop && showScrollToBottom) 56.dp else 4.dp,
                end = 4.dp,
              ),
          ) {
            TerminalTrackpadPuck(
              theme = theme,
              applicationCursorKeys = terminalState.snapshot.applicationCursorKeys,
              onSendSequence = ::sendToTerminal,
              compact = compactPuck,
              onToggleAnchorCorner = { puckAnchorTopOverride = !puckAtTop },
              onClosePuck = { trackpadEnabled = false },
            )
          }
        }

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

    // Uncluttered Bottom Extra-Keys Bar + Contextual Menu
    TerminalAdaptiveDeck(
      terminalState = terminalState,
      activeEcosystem = activeEcosystem,
      theme = theme,
      isImeVisible = isImeVisible,
      onSend = ::sendToTerminal,
      onRunQuick = { cmd ->
        sendToTerminal("$cmd\r")
        focusTerminalKeyboard(showIme = true)
      },
      onCopy = ::copyAllTerminalText,
      onPaste = ::pasteFromClipboard,
      onToggleCtrl = onToggleCtrl,
      onToggleAlt = onToggleAlt,
      onToggleShell = onToggleShell,
      onZoomOut = onZoomOut,
      onZoomIn = onZoomIn,
      onRunPackageOperation = onRunPackageOperation,
      onResetInputCounter = { resetInputCounter++ },
      onFocusKeyboard = { focusTerminalKeyboard(showIme = true) },
      onDismissKeyboard = { keyboardController?.hide() },
    )
  }

  if (showCommandPalette) {
    TerminalCommandPaletteDialog(
      cartridge = activeCartridge,
      ecosystem = activeEcosystem,
      theme = theme,
      onInjectCommand = { cmd ->
        showCommandPalette = false
        sendToTerminal(cmd)
        focusTerminalKeyboard(showIme = true)
        showTransientToast("Comando inyectado")
      },
      onRunCommand = { cmd ->
        showCommandPalette = false
        sendToTerminal("$cmd\r")
        focusTerminalKeyboard(showIme = true)
      },
      onDismiss = { showCommandPalette = false },
    )
  }
}
