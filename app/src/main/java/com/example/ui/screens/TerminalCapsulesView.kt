package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.terminal.TerminalColorTheme
import com.example.terminal.TerminalCommandCapsule
import com.example.ui.theme.JetBrainsMonoFontFamily

/**
 * Zero-Hook Semantic Command Capsules ("Cápsulas Semánticas").
 * Groups each submitted command with its captured output, elapsed duration,
 * per-command COW filesystem diff, and one-tap actions (Rerun, Copy, Save as .sh).
 */
@Composable
internal fun TerminalCapsulesView(
  capsules: List<TerminalCommandCapsule>,
  theme: TerminalColorTheme,
  fontSizeSp: Int,
  onRerunCommand: (String) -> Unit,
  onCopyOutput: (TerminalCommandCapsule) -> Unit,
  onSaveAsScript: (TerminalCommandCapsule) -> Unit,
  onInspectCowChanges: () -> Unit,
  modifier: Modifier = Modifier,
) {
  if (capsules.isEmpty()) {
    Box(
      modifier = modifier
        .fillMaxSize()
        .testTag("terminal_capsules_empty"),
      contentAlignment = Alignment.Center,
    ) {
      Surface(
        shape = RoundedCornerShape(14.dp),
        color = theme.headerBg.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, theme.borderUnfocused),
        modifier = Modifier.padding(16.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Filled.Terminal,
            contentDescription = null,
            tint = theme.accent,
            modifier = Modifier.size(28.dp),
          )
          Text(
            text = "Vista de Cápsulas Semánticas",
            style = MaterialTheme.typography.titleSmall,
            color = theme.defaultFg,
            fontWeight = FontWeight.SemiBold,
          )
          Text(
            text = "Ejecuta un comando en la terminal para verlo agrupado aquí con su salida colapsable y su impacto COW archivo por archivo.",
            style = MaterialTheme.typography.bodySmall,
            color = theme.defaultFg.copy(alpha = 0.72f),
          )
        }
      }
    }
    return
  }

  val listState = rememberLazyListState()
  LaunchedEffect(capsules.size) {
    if (capsules.isNotEmpty()) {
      listState.animateScrollToItem(capsules.lastIndex)
    }
  }

  LazyColumn(
    state = listState,
    modifier = modifier
      .fillMaxSize()
      .testTag("terminal_capsules_list"),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    items(capsules, key = { it.id }) { capsule ->
      CommandCapsuleCard(
        capsule = capsule,
        theme = theme,
        fontSizeSp = fontSizeSp,
        onRerun = { onRerunCommand(capsule.command) },
        onCopy = { onCopyOutput(capsule) },
        onSaveScript = { onSaveAsScript(capsule) },
        onInspectCowChanges = onInspectCowChanges,
      )
    }
  }
}

@Composable
private fun CommandCapsuleCard(
  capsule: TerminalCommandCapsule,
  theme: TerminalColorTheme,
  fontSizeSp: Int,
  onRerun: () -> Unit,
  onCopy: () -> Unit,
  onSaveScript: () -> Unit,
  onInspectCowChanges: () -> Unit,
) {
  val lines = remember(capsule.outputText) {
    if (capsule.outputText.isBlank()) emptyList() else capsule.outputText.trimEnd().lines()
  }
  val isLongOutput = lines.size > 8
  var expandedOutput by remember(capsule.id) { mutableStateOf(false) }
  var expandedCowPaths by remember(capsule.id) { mutableStateOf(false) }

  val visibleOutput = remember(lines, expandedOutput, isLongOutput) {
    when {
      lines.isEmpty() -> ""
      !isLongOutput || expandedOutput -> lines.joinToString("\n")
      else -> lines.take(6).joinToString("\n") + "\n... (${lines.size - 6} líneas ocultas)"
    }
  }

  val durationText = when {
    capsule.isRunning -> "En curso..."
    capsule.completedAtMs != null -> "${(capsule.completedAtMs - capsule.startedAtMs).coerceAtLeast(1L)} ms"
    else -> "Listo"
  }

  Surface(
    shape = RoundedCornerShape(14.dp),
    color = theme.headerBg.copy(alpha = 0.9f),
    border = BorderStroke(
      1.dp,
      if (capsule.isRunning) theme.accent.copy(alpha = 0.65f) else theme.borderUnfocused,
    ),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("capsule_card_${capsule.id}"),
  ) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      // Command header row
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "$ ${capsule.command}",
          style = MaterialTheme.typography.bodyMedium.copy(
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.SemiBold,
          ),
          color = theme.accent,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          if (capsule.isRunning) {
            CircularProgressIndicator(
              color = theme.accent,
              strokeWidth = 2.dp,
              modifier = Modifier.size(14.dp),
            )
          }
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = theme.bgBottom.copy(alpha = 0.8f),
          ) {
            Text(
              text = durationText,
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = theme.defaultFg.copy(alpha = 0.72f),
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
        }
      }

      // Per-command COW Delta badges
      val delta = capsule.cowDelta
      if (!delta.isEmpty) {
        Surface(
          onClick = { expandedCowPaths = !expandedCowPaths },
          shape = RoundedCornerShape(8.dp),
          color = theme.accent.copy(alpha = 0.12f),
          border = BorderStroke(1.dp, theme.accent.copy(alpha = 0.35f)),
          modifier = Modifier.fillMaxWidth().testTag("capsule_cow_delta_${capsule.id}"),
        ) {
          Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                  imageVector = Icons.Filled.Layers,
                  contentDescription = null,
                  tint = theme.accent,
                  modifier = Modifier.size(14.dp),
                )
                val summary = buildList {
                  if (delta.added.isNotEmpty()) add("+${delta.added.size} nuevo")
                  if (delta.modified.isNotEmpty()) add("~${delta.modified.size} copy-up")
                  if (delta.deleted.isNotEmpty()) add("-${delta.deleted.size} whiteout")
                }.joinToString(" · ")
                Text(
                  text = "Impacto COW: $summary",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.SemiBold,
                  color = theme.accent,
                )
              }
              Icon(
                imageVector = if (expandedCowPaths) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = "Ver rutas COW",
                tint = theme.accent,
                modifier = Modifier.size(16.dp),
              )
            }
            if (expandedCowPaths) {
              delta.added.forEach { path ->
                Text(
                  text = "+ $path",
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = Color(0xFF4ADE80),
                )
              }
              delta.modified.forEach { path ->
                Text(
                  text = "~ $path",
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = Color(0xFF38BDF8),
                )
              }
              delta.deleted.forEach { path ->
                Text(
                  text = "- $path (.wh.*)",
                  style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = Color(0xFFF87171),
                )
              }
              TextButton(
                onClick = onInspectCowChanges,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
              ) {
                Text("Abrir inspector COW completo", style = MaterialTheme.typography.labelSmall)
              }
            }
          }
        }
      }

      // Output body
      if (visibleOutput.isNotEmpty()) {
        Surface(
          shape = RoundedCornerShape(10.dp),
          color = theme.bgBottom.copy(alpha = 0.85f),
          border = BorderStroke(1.dp, theme.borderUnfocused.copy(alpha = 0.7f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(modifier = Modifier.padding(10.dp)) {
            SelectionContainer {
              Text(
                text = visibleOutput,
                style = MaterialTheme.typography.bodySmall.copy(
                  fontFamily = JetBrainsMonoFontFamily,
                  fontSize = (fontSizeSp - 1).coerceIn(10, 16).sp,
                  lineHeight = (fontSizeSp + 3).coerceIn(14, 20).sp,
                ),
                color = theme.defaultFg,
              )
            }
            if (isLongOutput) {
              TextButton(
                onClick = { expandedOutput = !expandedOutput },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                modifier = Modifier.testTag("capsule_toggle_output_${capsule.id}"),
              ) {
                Text(
                  text = if (expandedOutput) "Colapsar salida" else "Ver todas (${lines.size} líneas)",
                  style = MaterialTheme.typography.labelSmall,
                  color = theme.accent,
                )
              }
            }
          }
        }
      }

      HorizontalDivider(color = theme.borderUnfocused.copy(alpha = 0.5f))

      // Quick capsule actions
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedButton(
          onClick = onRerun,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
          modifier = Modifier.heightIn(min = 40.dp).testTag("capsule_rerun_${capsule.id}"),
        ) {
          Icon(Icons.Filled.Replay, contentDescription = null, modifier = Modifier.size(14.dp))
          Spacer(Modifier.width(4.dp))
          Text("Re-ejecutar", style = MaterialTheme.typography.labelSmall)
        }
        OutlinedButton(
          onClick = onCopy,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
          modifier = Modifier.heightIn(min = 40.dp).testTag("capsule_copy_${capsule.id}"),
        ) {
          Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
          Spacer(Modifier.width(4.dp))
          Text("Copiar", style = MaterialTheme.typography.labelSmall)
        }
        OutlinedButton(
          onClick = onSaveScript,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
          modifier = Modifier.heightIn(min = 40.dp).testTag("capsule_save_${capsule.id}"),
        ) {
          Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(14.dp))
          Spacer(Modifier.width(4.dp))
          Text("Guardar .sh", style = MaterialTheme.typography.labelSmall)
        }
      }
    }
  }
}
