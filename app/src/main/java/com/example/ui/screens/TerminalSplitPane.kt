package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.TerminalUiState
import com.example.cartridge.CartridgeInfo
import com.example.terminal.TerminalColorTheme
import com.example.terminal.TerminalSecondaryPaneState
import com.example.terminal.computeTerminalPaneDiff
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.delay

/**
 * Dual-Cartridge Split toolbar featuring Broadcast Input synchronization,
 * live side-by-side output diff indicator, and secondary cartridge switcher.
 */
@Composable
internal fun TerminalSplitControlsBar(
  terminalState: TerminalUiState,
  cartridges: List<CartridgeInfo>,
  theme: TerminalColorTheme,
  isSideBySide: Boolean = false,
  onToggleOrientation: () -> Unit = {},
  onToggleBroadcast: () -> Unit,
  onSelectSecondaryCartridge: (CartridgeInfo) -> Unit,
  modifier: Modifier = Modifier,
) {
  val secondary = terminalState.secondaryPane ?: return
  var showDiffPreview by remember { mutableStateOf(false) }
  var showCartridgeMenu by remember { mutableStateOf(false) }

  val primaryText = remember(terminalState.snapshot.revision) {
    terminalState.snapshot.toPlainText()
  }
  val secondaryText = remember(secondary.snapshot.revision) {
    secondary.snapshot.toPlainText()
  }
  val diffSummary = remember(primaryText, secondaryText) {
    computeTerminalPaneDiff(primaryText, secondaryText)
  }

  Column(
    modifier = modifier
      .fillMaxWidth()
      .background(theme.headerBg.copy(alpha = 0.92f))
      .testTag("terminal_split_controls_bar"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 8.dp, vertical = 3.dp),
      horizontalArrangement = Arrangement.spacedBy(5.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      // Broadcast Input toggle (routes keystrokes to BOTH cartridges simultaneously)
      Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (terminalState.broadcastInput) theme.accent.copy(alpha = 0.22f) else theme.bgBottom.copy(alpha = 0.75f),
        border = BorderStroke(
          1.dp,
          if (terminalState.broadcastInput) theme.accent else theme.borderUnfocused,
        ),
        modifier = Modifier
          .heightIn(min = 32.dp)
          .clip(RoundedCornerShape(8.dp))
          .clickable(
            role = Role.Switch,
            onClickLabel = "Sincronizar teclado en ambos cartuchos",
            onClick = onToggleBroadcast,
          )
          .testTag("terminal_broadcast_toggle"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Filled.Sync,
            contentDescription = null,
            tint = if (terminalState.broadcastInput) theme.accent else theme.defaultFg.copy(alpha = 0.75f),
            modifier = Modifier.size(13.dp),
          )
          Text(
            text = if (terminalState.broadcastInput) "Broadcast ON" else "Broadcast",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = if (terminalState.broadcastInput) theme.accent else theme.defaultFg.copy(alpha = 0.85f),
          )
        }
      }

      // Live Side-by-Side Diff Badge
      val diffColor = if (diffSummary.isIdentical) Color(0xFF4ADE80) else Color(0xFFFBBF24)
      val diffText = if (diffSummary.isIdentical) {
        "✓ Igual (${diffSummary.primaryNonBlankLines}L)"
      } else {
        "≠ Dif L${diffSummary.firstDiffLineNumber}"
      }
      Surface(
        shape = RoundedCornerShape(8.dp),
        color = diffColor.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, diffColor.copy(alpha = 0.4f)),
        modifier = Modifier
          .heightIn(min = 32.dp)
          .clip(RoundedCornerShape(8.dp))
          .clickable { showDiffPreview = !showDiffPreview }
          .testTag("terminal_split_diff_pill"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Filled.CompareArrows,
            contentDescription = "Comparación en vivo",
            tint = diffColor,
            modifier = Modifier.size(13.dp),
          )
          Text(
            text = diffText,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = diffColor,
          )
        }
      }

      // Secondary Cartridge Selector
      Box {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = theme.bgBottom.copy(alpha = 0.8f),
          border = BorderStroke(1.dp, theme.borderUnfocused),
          modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { showCartridgeMenu = true }
            .testTag("terminal_secondary_cartridge_button"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "B: ${secondary.cartridgeId}",
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = theme.defaultFg,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Icon(
              imageVector = Icons.Filled.ArrowDropDown,
              contentDescription = "Cambiar cartucho del panel secundario",
              tint = theme.defaultFg.copy(alpha = 0.7f),
              modifier = Modifier.size(16.dp),
            )
          }
        }
        DropdownMenu(
          expanded = showCartridgeMenu,
          onDismissRequest = { showCartridgeMenu = false },
        ) {
          cartridges.forEach { c ->
            DropdownMenuItem(
              text = { Text("${c.name} (${c.id})") },
              trailingIcon = {
                if (c.id == secondary.cartridgeId) {
                  Icon(Icons.Filled.Check, contentDescription = null, tint = theme.accent)
                }
              },
              onClick = {
                showCartridgeMenu = false
                onSelectSecondaryCartridge(c)
              },
              modifier = Modifier.testTag("split_pick_cartridge_${c.id}"),
            )
          }
        }
      }

      // Split Orientation Switch: Side-by-side (A|B) vs Focus-Weighted Stack (A/B)
      Surface(
        shape = RoundedCornerShape(8.dp),
        color = theme.bgBottom.copy(alpha = 0.8f),
        border = BorderStroke(1.dp, theme.borderUnfocused),
        modifier = Modifier
          .heightIn(min = 28.dp)
          .clip(RoundedCornerShape(8.dp))
          .clickable(onClick = onToggleOrientation)
          .testTag("terminal_split_orientation_toggle"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = if (isSideBySide) Icons.Filled.ViewColumn else Icons.Filled.ViewStream,
            contentDescription = "Cambiar orientación Split A/B o A|B",
            tint = theme.accent,
            modifier = Modifier.size(13.dp),
          )
          Text(
            text = if (isSideBySide) "A|B" else "A/B",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = theme.defaultFg,
          )
        }
      }
    }

    if (showDiffPreview && !diffSummary.isIdentical) {
      Surface(
        color = theme.bgBottom.copy(alpha = 0.9f),
        border = BorderStroke(1.dp, Color(0xFFFBBF24).copy(alpha = 0.35f)),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = 10.dp, end = 10.dp, bottom = 6.dp)
          .testTag("terminal_split_diff_preview"),
      ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(
            text = "A (L${diffSummary.firstDiffLineNumber}): ${diffSummary.primarySample.ifBlank { "<vacío>" }}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = theme.accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Text(
            text = "B (L${diffSummary.firstDiffLineNumber}): ${diffSummary.secondarySample.ifBlank { "<vacío>" }}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = Color(0xFFFBBF24),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
    HorizontalDivider(color = theme.borderUnfocused.copy(alpha = 0.7f))
  }
}

/**
 * Secondary PTY Viewport used inside Dual-Cartridge Split mode.
 */
@Composable
internal fun TerminalSecondaryPaneCard(
  pane: TerminalSecondaryPaneState,
  theme: TerminalColorTheme,
  fontSizeSp: Int,
  isFocused: Boolean,
  isBroadcastActive: Boolean,
  onFocusPane: () -> Unit,
  onResizeSecondary: (Int, Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val scrollState = rememberScrollState()
  val borderColor = if (isFocused || isBroadcastActive) {
    theme.accent.copy(alpha = 0.78f)
  } else {
    theme.borderUnfocused.copy(alpha = 0.85f)
  }

  Column(
    modifier = modifier
      .clip(RoundedCornerShape(12.dp))
      .background(theme.bgBottom.copy(alpha = 0.65f))
      .border(1.2.dp, borderColor, RoundedCornerShape(12.dp))
      .clickable(onClick = onFocusPane)
      .testTag("terminal_secondary_pane"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .background(theme.headerBg.copy(alpha = 0.9f))
        .padding(horizontal = 8.dp, vertical = 2.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(
        modifier = Modifier.weight(1f),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(
              when {
                pane.isRunning -> theme.accent
                pane.isStarting -> Color(0xFFFBBF24)
                else -> theme.defaultFg.copy(alpha = 0.35f)
              }
            )
        )
        Text(
          text = "B · ${pane.distroLabel.ifBlank { pane.cartridgeId }}",
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
          color = theme.defaultFg.copy(alpha = 0.9f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(Modifier.width(6.dp))
      Text(
        text = when {
          isBroadcastActive -> "SYNC · ${pane.snapshot.cols}×${pane.snapshot.rows}"
          isFocused -> "FOCO · ${pane.snapshot.cols}×${pane.snapshot.rows}"
          else -> "${pane.snapshot.cols}×${pane.snapshot.rows}"
        },
        style = MaterialTheme.typography.labelSmall.copy(
          fontFamily = JetBrainsMonoFontFamily,
          fontWeight = if (isFocused || isBroadcastActive) FontWeight.Bold else FontWeight.Normal,
        ),
        color = if (isFocused || isBroadcastActive) theme.accent else theme.defaultFg.copy(alpha = 0.65f),
      )
    }
    HorizontalDivider(color = theme.borderUnfocused.copy(alpha = 0.6f))

    BoxWithConstraints(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .padding(6.dp),
    ) {
      val textMeasurer = rememberTextMeasurer()
      val effectiveFont = (fontSizeSp - 1).coerceIn(10, 17)
      val monoStyle = remember(effectiveFont) {
        TextStyle(
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = effectiveFont.sp,
          lineHeight = (effectiveFont + 4).sp,
        )
      }
      val charSize = remember(textMeasurer, monoStyle) {
        textMeasurer.measure("M", style = monoStyle).size
      }
      val density = LocalDensity.current
      val maxWidthPx = with(density) { maxWidth.toPx() }
      val maxHeightPx = with(density) { maxHeight.toPx() }
      val measuredCols = if (charSize.width > 0) (maxWidthPx / charSize.width).toInt().coerceIn(24, 120) else 40
      val measuredRows = if (charSize.height > 0) (maxHeightPx / charSize.height).toInt().coerceIn(8, 50) else 16

      LaunchedEffect(measuredCols, measuredRows) {
        if (measuredCols != pane.snapshot.cols || measuredRows != pane.snapshot.rows) {
          delay(70)
          onResizeSecondary(measuredCols, measuredRows)
        }
      }

      if (pane.isStarting) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          CircularProgressIndicator(color = theme.accent, modifier = Modifier.size(24.dp))
        }
      } else {
        val scrollbackRendered = remember(pane.snapshot.scrollbackRevision, theme) {
          if (pane.snapshot.scrollbackCount > 0) {
            renderScrollbackText(pane.snapshot.scrollbackLines, theme = theme)
          } else {
            AnnotatedString("")
          }
        }
        val visibleRendered = remember(pane.snapshot.revision, theme) {
          renderVisibleText(pane.snapshot, theme = theme)
        }
        LaunchedEffect(pane.snapshot.revision) {
          scrollState.scrollTo(scrollState.maxValue)
        }
        Column(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState),
        ) {
          SelectionContainer {
            Column(modifier = Modifier.fillMaxWidth()) {
              if (pane.snapshot.scrollbackCount > 0) {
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
                  .testTag("terminal_secondary_output_text"),
              )
            }
          }
        }
      }
    }
  }
}
