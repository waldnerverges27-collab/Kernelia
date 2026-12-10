package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.terminal.TerminalColorTheme
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.abs

/**
 * Adaptive 360-degree tactile cursor trackpad puck overlaid inside the terminal viewport.
 * Automatically shrinks from 92dp to a 74dp translucent footprint when the keyboard is open or
 * Split mode is active, embeds directional feedback cleanly inside the puck footprint, and offers
 * 1-tap top/bottom corner anchoring so it never obstructs the active shell prompt line.
 */
@Composable
internal fun TerminalTrackpadPuck(
  theme: TerminalColorTheme,
  applicationCursorKeys: Boolean,
  onSendSequence: (String) -> Unit,
  modifier: Modifier = Modifier,
  compact: Boolean = false,
  onToggleAnchorCorner: () -> Unit = {},
  onClosePuck: () -> Unit = {},
) {
  val haptics = LocalHapticFeedback.current
  val density = LocalDensity.current
  val stepThresholdPx = with(density) { (if (compact) 15.dp else 18.dp).toPx() }
  val maxKnobOffsetPx = with(density) { (if (compact) 19.dp else 24.dp).toPx() }
  val circleSize = if (compact) 74.dp else 92.dp
  val ringKnobRadius = if (compact) 14.dp else 18.dp
  val coreKnobRadius = if (compact) 9.dp else 11.dp

  var knobOffset by remember { mutableStateOf(Offset.Zero) }
  var accumX by remember { mutableStateOf(0f) }
  var accumY by remember { mutableStateOf(0f) }
  var lastDirectionLabel by remember { mutableStateOf("TAB") }

  val arrowPrefix = if (applicationCursorKeys) "\u001bO" else "\u001b["

  Box(
    modifier = modifier
      .size(width = circleSize + 24.dp, height = circleSize + 12.dp)
      .testTag("terminal_trackpad_puck"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .size(circleSize)
        .clip(CircleShape)
        .background(theme.headerBg.copy(alpha = if (compact) 0.78f else 0.86f))
        .pointerInput(applicationCursorKeys) {
          detectTapGestures(
            onTap = {
              haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              lastDirectionLabel = "TAB"
              onSendSequence("\t")
            },
            onDoubleTap = {
              haptics.performHapticFeedback(HapticFeedbackType.LongPress)
              lastDirectionLabel = "ENTER"
              onSendSequence("\r")
            },
          )
        }
        .pointerInput(applicationCursorKeys, stepThresholdPx, maxKnobOffsetPx) {
          detectDragGestures(
            onDragStart = {
              accumX = 0f
              accumY = 0f
            },
            onDragEnd = {
              knobOffset = Offset.Zero
              accumX = 0f
              accumY = 0f
              lastDirectionLabel = "TAB"
            },
            onDragCancel = {
              knobOffset = Offset.Zero
              accumX = 0f
              accumY = 0f
              lastDirectionLabel = "TAB"
            },
            onDrag = { change, dragAmount ->
              change.consume()
              val nextOffset = Offset(
                x = (knobOffset.x + dragAmount.x).coerceIn(-maxKnobOffsetPx, maxKnobOffsetPx),
                y = (knobOffset.y + dragAmount.y).coerceIn(-maxKnobOffsetPx, maxKnobOffsetPx),
              )
              knobOffset = nextOffset
              accumX += dragAmount.x
              accumY += dragAmount.y

              if (abs(accumX) >= abs(accumY)) {
                while (accumX >= stepThresholdPx) {
                  accumX -= stepThresholdPx
                  lastDirectionLabel = "→"
                  haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                  onSendSequence("${arrowPrefix}C")
                }
                while (accumX <= -stepThresholdPx) {
                  accumX += stepThresholdPx
                  lastDirectionLabel = "←"
                  haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                  onSendSequence("${arrowPrefix}D")
                }
              } else {
                while (accumY <= -stepThresholdPx) {
                  accumY += stepThresholdPx
                  lastDirectionLabel = "↑"
                  haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                  onSendSequence("${arrowPrefix}A")
                }
                while (accumY >= stepThresholdPx) {
                  accumY -= stepThresholdPx
                  lastDirectionLabel = "↓"
                  haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                  onSendSequence("${arrowPrefix}B")
                }
              }
            },
          )
        },
      contentAlignment = Alignment.Center,
    ) {
      Canvas(modifier = Modifier.size(circleSize)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val outerRadius = size.minDimension / 2f - 2.dp.toPx()

        drawCircle(
          color = theme.accent.copy(alpha = 0.5f),
          radius = outerRadius,
          center = center,
          style = Stroke(width = 1.5.dp.toPx()),
        )

        val lineInset = (if (compact) 10.dp else 13.dp).toPx()
        drawLine(
          color = theme.defaultFg.copy(alpha = 0.16f),
          start = Offset(center.x, lineInset),
          end = Offset(center.x, size.height - lineInset),
          strokeWidth = 1.dp.toPx(),
        )
        drawLine(
          color = theme.defaultFg.copy(alpha = 0.16f),
          start = Offset(lineInset, center.y),
          end = Offset(size.width - lineInset, center.y),
          strokeWidth = 1.dp.toPx(),
        )

        val knobCenter = Offset(center.x + knobOffset.x, center.y + knobOffset.y)
        drawCircle(
          color = theme.accent.copy(alpha = 0.28f),
          radius = ringKnobRadius.toPx(),
          center = knobCenter,
        )
        drawCircle(
          color = theme.accent,
          radius = coreKnobRadius.toPx(),
          center = knobCenter,
        )
      }

      Text(
        text = lastDirectionLabel,
        style = MaterialTheme.typography.labelSmall.copy(
          fontFamily = JetBrainsMonoFontFamily,
          fontSize = if (compact) 8.sp else 9.sp,
          fontWeight = FontWeight.Bold,
        ),
        color = theme.accent,
        modifier = Modifier
          .align(Alignment.TopCenter)
          .padding(top = 4.dp),
      )
    }

    // 1-tap corner flip (Top-End <-> Bottom-End) so puck never blocks the active typing line
    Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier
        .align(Alignment.TopStart)
        .size(34.dp)
        .clip(CircleShape)
        .clickable(onClick = onToggleAnchorCorner)
        .testTag("terminal_trackpad_anchor_toggle"),
    ) {
      Surface(
        shape = CircleShape,
        color = theme.headerBg.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, theme.borderUnfocused),
        modifier = Modifier.size(24.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Filled.SwapVert,
            contentDescription = "Mover puck arriba o abajo",
            tint = theme.accent,
            modifier = Modifier.size(14.dp),
          )
        }
      }
    }

    // 1-tap dismiss right on the puck corner
    Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier
        .align(Alignment.TopEnd)
        .size(34.dp)
        .clip(CircleShape)
        .clickable(onClick = onClosePuck)
        .testTag("terminal_trackpad_close"),
    ) {
      Surface(
        shape = CircleShape,
        color = theme.headerBg.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, theme.borderUnfocused),
        modifier = Modifier.size(24.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = "Ocultar trackpad táctil",
            tint = theme.defaultFg.copy(alpha = 0.8f),
            modifier = Modifier.size(13.dp),
          )
        }
      }
    }
  }
}
