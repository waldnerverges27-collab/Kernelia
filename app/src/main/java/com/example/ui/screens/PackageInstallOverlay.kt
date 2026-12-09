package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.terminal.PackageTaskStatus
import com.example.terminal.PackageTaskUiState
import com.example.terminal.TerminalColorTheme
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.roundToInt

@Composable
internal fun PackageInstallOverlay(
  task: PackageTaskUiState,
  theme: TerminalColorTheme,
  onToggleRawLog: () -> Unit,
  onCancel: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val accentColor = when (task.status) {
    PackageTaskStatus.RUNNING -> theme.accent
    PackageTaskStatus.SUCCEEDED -> Color(0xFF22C55E)
    PackageTaskStatus.FAILED -> Color(0xFFEF4444)
  }

  val animatedProgress by animateFloatAsState(
    targetValue = (task.progress ?: 0f).coerceIn(0f, 1f),
    animationSpec = tween(durationMillis = 280),
    label = "pkg_progress",
  )

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(
        Brush.verticalGradient(
          colors = listOf(
            theme.bgTop.copy(alpha = 0.96f),
            theme.bgBottom.copy(alpha = 0.98f),
          )
        )
      )
      .verticalScroll(rememberScrollState())
      .padding(10.dp)
      .testTag("package_progress_overlay"),
    contentAlignment = Alignment.TopCenter,
  ) {
    Surface(
      shape = RoundedCornerShape(18.dp),
      color = theme.headerBg,
      border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
      tonalElevation = 8.dp,
      modifier = Modifier
        .fillMaxWidth()
        .testTag("package_progress_card"),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        // Header row: status icon + title + ecosystem pill
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Surface(
            shape = CircleShape,
            color = accentColor.copy(alpha = 0.16f),
            modifier = Modifier.size(44.dp),
          ) {
            Box(contentAlignment = Alignment.Center) {
              when (task.status) {
                PackageTaskStatus.RUNNING -> CircularProgressIndicator(
                  color = accentColor,
                  strokeWidth = 3.dp,
                  modifier = Modifier.size(24.dp),
                )
                PackageTaskStatus.SUCCEEDED -> Icon(
                  imageVector = Icons.Filled.CheckCircle,
                  contentDescription = "Completado",
                  tint = accentColor,
                  modifier = Modifier.size(26.dp),
                )
                PackageTaskStatus.FAILED -> Icon(
                  imageVector = Icons.Filled.Error,
                  contentDescription = "Error",
                  tint = accentColor,
                  modifier = Modifier.size(26.dp),
                )
              }
            }
          }

          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = task.title,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              color = theme.defaultFg,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = task.stageLabel,
              style = MaterialTheme.typography.bodySmall,
              color = accentColor,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("pkg_stage_label"),
            )
          }

          Surface(
            shape = RoundedCornerShape(8.dp),
            color = accentColor.copy(alpha = 0.15f),
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
          ) {
            Text(
              text = task.ecosystem.cliName.uppercase(),
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = accentColor,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }

        // Progress bar + percentage / step counter
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          val trackColor = theme.defaultFg.copy(alpha = 0.12f)
          if (task.progress != null || task.status != PackageTaskStatus.RUNNING) {
            LinearProgressIndicator(
              progress = {
                if (task.status == PackageTaskStatus.SUCCEEDED) 1f else animatedProgress
              },
              color = accentColor,
              trackColor = trackColor,
              strokeCap = StrokeCap.Round,
              modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(999.dp))
                .testTag("pkg_linear_progress"),
            )
          } else {
            LinearProgressIndicator(
              color = accentColor,
              trackColor = trackColor,
              strokeCap = StrokeCap.Round,
              modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(999.dp))
                .testTag("pkg_linear_progress"),
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            val pctText = when {
              task.status == PackageTaskStatus.SUCCEEDED -> "100%"
              task.progress != null -> "${(animatedProgress * 100f).roundToInt()}%"
              else -> "En curso..."
            }
            Text(
              text = pctText,
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
              color = theme.defaultFg,
              modifier = Modifier.testTag("pkg_progress_percent"),
            )

            if (task.totalSteps > 0) {
              Text(
                text = "Paso ${task.currentStep} de ${task.totalSteps}",
                style = MaterialTheme.typography.labelSmall,
                color = theme.defaultFg.copy(alpha = 0.72f),
              )
            }
          }
        }

        // Highlighted active package pill
        AnimatedVisibility(
          visible = !task.currentPackage.isNullOrBlank(),
          enter = fadeIn(),
          exit = fadeOut(),
        ) {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = theme.bgBottom.copy(alpha = 0.8f),
            border = BorderStroke(1.dp, theme.borderUnfocused),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Inventory2,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(16.dp),
              )
              Text(
                text = task.currentPackage.orEmpty(),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = theme.defaultFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }

        // Clean milestone feed (no raw ASCII clutter)
        if (task.milestones.isNotEmpty()) {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = theme.bgBottom.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, theme.borderUnfocused.copy(alpha = 0.7f)),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(max = 150.dp),
          ) {
            Column(
              modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              task.milestones.takeLast(6).forEach { milestone ->
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Icon(
                    imageVector = if (milestone.completed) Icons.Filled.CheckCircle else Icons.Filled.Error,
                    contentDescription = null,
                    tint = if (milestone.completed) accentColor else Color(0xFFEF4444),
                    modifier = Modifier.size(14.dp),
                  )
                  Text(
                    text = milestone.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = theme.defaultFg.copy(alpha = 0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }
          }
        }

        if (!task.errorSummary.isNullOrBlank()) {
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFFEF4444).copy(alpha = 0.14f),
            border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = task.errorSummary,
              style = MaterialTheme.typography.bodySmall,
              color = Color(0xFFFCA5A5),
              modifier = Modifier.padding(10.dp),
            )
          }
        }

        // Action bar
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          TextButton(
            onClick = onToggleRawLog,
            modifier = Modifier
              .heightIn(min = 48.dp)
              .testTag("pkg_toggle_raw_log_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.Terminal,
              contentDescription = null,
              tint = theme.defaultFg.copy(alpha = 0.85f),
              modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
              text = "Ver log técnico",
              color = theme.defaultFg.copy(alpha = 0.85f),
            )
          }

          if (task.status == PackageTaskStatus.RUNNING) {
            OutlinedButton(
              onClick = onCancel,
              border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.6f)),
              modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("pkg_cancel_button"),
            ) {
              Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = null,
                tint = Color(0xFFFCA5A5),
                modifier = Modifier.size(16.dp),
              )
              Spacer(Modifier.width(4.dp))
              Text("Cancelar", color = Color(0xFFFCA5A5))
            }
          } else {
            Button(
              onClick = onDismiss,
              colors = ButtonDefaults.buttonColors(
                containerColor = accentColor,
                contentColor = theme.cursorFg,
              ),
              modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("pkg_done_button"),
            ) {
              Text(
                text = if (task.status == PackageTaskStatus.SUCCEEDED) "Listo" else "Cerrar",
                fontWeight = FontWeight.SemiBold,
              )
            }
          }
        }
      }
    }
  }

  // Separate card/dialog exclusively for technical output (never printed inside the interactive terminal)
  if (task.showRawLog) {
    TechnicalLogDialog(
      task = task,
      theme = theme,
      onDismiss = onToggleRawLog,
    )
  }
}

@Composable
private fun TechnicalLogDialog(
  task: PackageTaskUiState,
  theme: TerminalColorTheme,
  onDismiss: () -> Unit,
) {
  val clipboardManager = LocalClipboardManager.current
  var copied by remember { mutableStateOf(false) }
  val logBody = remember(task.technicalLogLines, task.command) {
    buildString {
      append("$ ${task.command}\n")
      if (task.technicalLogLines.isEmpty()) {
        append("(Esperando salida técnica...)")
      } else {
        append(task.technicalLogLines.joinToString("\n"))
      }
    }
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = theme.headerBg,
      border = BorderStroke(1.dp, theme.borderUnfocused),
      tonalElevation = 10.dp,
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 20.dp)
        .widthIn(max = 620.dp)
        .testTag("pkg_technical_log_dialog"),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "Log técnico · ${task.title}",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              color = theme.defaultFg,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = "${task.ecosystem.cliName.uppercase()} · ${task.technicalLogLines.size} línea(s)",
              style = MaterialTheme.typography.labelSmall,
              color = theme.accent,
            )
          }
          OutlinedButton(
            onClick = {
              clipboardManager.setText(AnnotatedString(logBody))
              copied = true
            },
            border = BorderStroke(1.dp, theme.borderUnfocused),
            modifier = Modifier.heightIn(min = 48.dp).testTag("pkg_copy_raw_log_button"),
          ) {
            Icon(
              Icons.Filled.ContentCopy,
              contentDescription = "Copiar log técnico",
              tint = theme.defaultFg,
              modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
              text = if (copied) "Copiado" else "Copiar",
              color = theme.defaultFg,
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(14.dp),
          color = theme.bgBottom,
          border = BorderStroke(1.dp, theme.borderUnfocused),
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 180.dp, max = 360.dp),
        ) {
          SelectionContainer {
            Text(
              text = logBody,
              style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                lineHeight = 16.sp,
              ),
              color = theme.defaultFg,
              modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
                .padding(12.dp)
                .testTag("pkg_technical_log_text"),
            )
          }
        }

        HorizontalDivider(color = theme.borderUnfocused)
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
        ) {
          Button(
            onClick = onDismiss,
            colors = ButtonDefaults.buttonColors(
              containerColor = theme.accent,
              contentColor = theme.cursorFg,
            ),
            modifier = Modifier.heightIn(min = 48.dp).testTag("pkg_close_raw_log_button"),
          ) {
            Text("Cerrar", fontWeight = FontWeight.SemiBold)
          }
        }
      }
    }
  }
}
