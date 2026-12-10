package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.TerminalUiState
import com.example.cartridge.CartridgeInfo
import com.example.terminal.TerminalColorTheme
import com.example.terminal.TerminalViewMode
import com.example.ui.theme.JetBrainsMonoFontFamily

/**
 * Clean, single-bar Terminal Top Header (~48dp) that eliminates overlapping rows and
 * truncated icon strips by grouping sessions, tools, COW telemetry, themes, and diagnostics
 * inside a well-organized contextual menu (`terminal_top_menu_button`).
 */
@Composable
internal fun TerminalUnifiedTopBar(
  activeCartridge: CartridgeInfo?,
  terminalState: TerminalUiState,
  theme: TerminalColorTheme,
  isInputFocused: Boolean,
  isImeVisible: Boolean,
  trackpadEnabled: Boolean,
  zenFocusEnabled: Boolean,
  onStartOrRestart: () -> Unit,
  onToggleKeyboard: () -> Unit,
  onSelectTab: (String) -> Unit,
  onCloseTab: (String) -> Unit,
  onNewTab: () -> Unit,
  onInspectCowChanges: () -> Unit,
  onOpenPackages: () -> Unit,
  onToggleSplit: () -> Unit,
  onToggleTrackpad: () -> Unit,
  onOpenCommandPalette: () -> Unit,
  onToggleViewMode: () -> Unit,
  onToggleXRay: () -> Unit,
  onToggleZenFocus: () -> Unit,
  onToggleShell: () -> Unit,
  onSelectTheme: (TerminalColorTheme) -> Unit,
  onClear: () -> Unit,
  onOpenDiagnostics: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var showContextMenu by remember { mutableStateOf(false) }
  var showThemeSubmenu by remember { mutableStateOf(false) }

  val statusDotColor by animateColorAsState(
    targetValue = when {
      terminalState.isRunning -> theme.accent
      terminalState.isStarting -> Color(0xFFFBBF24)
      terminalState.errorReason != null -> Color(0xFFEF4444)
      else -> MaterialTheme.colorScheme.outline
    },
    label = "terminal_status_dot",
  )

  val upperCount = activeCartridge?.upperChangesCount ?: 0
  val whiteoutCount = activeCartridge?.whiteoutsCount ?: 0
  val isBase = activeCartridge?.isBase ?: true
  val cowPulseLabel = when {
    isBase -> "RO"
    upperCount == 0 && whiteoutCount == 0 -> "0Δ"
    whiteoutCount > 0 -> "+${upperCount}Δ"
    else -> "+${upperCount}Δ"
  }
  val cowPulseColor = when {
    isBase -> MaterialTheme.colorScheme.onSurfaceVariant
    upperCount > 0 || whiteoutCount > 0 -> theme.accent
    else -> MaterialTheme.colorScheme.onSurfaceVariant
  }

  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MaterialTheme.colorScheme.surfaceContainer,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    tonalElevation = 2.dp,
    modifier = modifier.fillMaxWidth().testTag("terminal_top_bar"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      // Left: Status dot + Single-line Cartridge/Session title + concise status
      Row(
        modifier = Modifier.weight(1f),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(9.dp)
            .clip(CircleShape)
            .background(statusDotColor)
        )

        Column(modifier = Modifier.weight(1f)) {
          val distroTag = activeCartridge?.distroSummary?.takeIf { it.isNotBlank() }
          val titleBase = distroTag ?: activeCartridge?.name ?: "Kernelia"
          val tabSuffix = if (terminalState.sessions.size > 1) " · ${terminalState.activeSessionId}" else ""
          Text(
            text = "$titleBase$tabSuffix",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          val dims = "${terminalState.snapshot.cols}×${terminalState.snapshot.rows}"
          val subtitle = when {
            terminalState.isStarting -> "Iniciando ($dims)..."
            terminalState.isRunning -> "${if (terminalState.preferBash) "bash" else "sh"} · $dims · ${terminalState.fontSizeSp}sp"
            terminalState.errorReason != null -> "Error de lanzamiento"
            else -> "Detenida · $dims"
          }
          Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = when {
              terminalState.isRunning -> theme.accent
              terminalState.errorReason != null -> MaterialTheme.colorScheme.error
              else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
          )
        }

        if (terminalState.snapshot.isAltScreen) {
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = Color(0xFFF59E0B).copy(alpha = 0.18f),
            border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f)),
            modifier = Modifier.testTag("terminal_altscreen_badge"),
          ) {
            Text(
              text = "TUI",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = Color(0xFFFBBF24),
              modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            )
          }
        }

        // Compact COW indicator badge (always fits cleanly without pushing icons)
        Surface(
          shape = RoundedCornerShape(7.dp),
          color = cowPulseColor.copy(alpha = 0.12f),
          border = BorderStroke(1.dp, cowPulseColor.copy(alpha = 0.3f)),
          modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .then(
              if (!isBase) {
                Modifier.clickable(
                  role = Role.Button,
                  onClickLabel = "Inspeccionar cambios COW",
                  onClick = onInspectCowChanges,
                )
              } else {
                Modifier
              }
            )
            .testTag("terminal_cow_pulse_pill"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.Layers,
              contentDescription = "Estado COW",
              tint = cowPulseColor,
              modifier = Modifier.size(12.dp),
            )
            Text(
              text = cowPulseLabel,
              style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold,
              ),
              color = cowPulseColor,
              maxLines = 1,
            )
          }
        }
      }

      // Right: Only 3 essential non-cramped actions (Keyboard, Start/Restart, Contextual Menu)
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
          onClick = onToggleKeyboard,
          modifier = Modifier.testTag("terminal_keyboard_button"),
        ) {
          Icon(
            imageVector = if (isImeVisible) Icons.Filled.KeyboardHide else Icons.Filled.Keyboard,
            contentDescription = if (isImeVisible) "Ocultar teclado" else "Abrir teclado",
            tint = if (isInputFocused || isImeVisible) theme.accent else MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }

        IconButton(
          onClick = onStartOrRestart,
          modifier = Modifier.testTag("terminal_restart_button"),
        ) {
          Icon(
            imageVector = if (terminalState.isRunning) Icons.Filled.Refresh else Icons.Filled.PlayArrow,
            contentDescription = "Iniciar o reiniciar terminal",
            tint = MaterialTheme.colorScheme.primary,
          )
        }

        Box {
          IconButton(
            onClick = { showContextMenu = true },
            modifier = Modifier.testTag("terminal_top_menu_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.MoreVert,
              contentDescription = "Menú de terminal",
            )
          }

          DropdownMenu(
            expanded = showContextMenu,
            onDismissRequest = {
              showContextMenu = false
              showThemeSubmenu = false
            },
            modifier = Modifier
              .widthIn(min = 248.dp, max = 304.dp)
              .heightIn(max = 440.dp)
              .testTag("terminal_top_context_menu"),
          ) {
            if (!showThemeSubmenu) {
              // Group 1: Sessions
              MenuSectionHeader("Sesiones PTY")
              terminalState.sessions.forEach { tab ->
                val selected = tab.sessionId == terminalState.activeSessionId
                DropdownMenuItem(
                  text = {
                    Text(
                      text = "${tab.title}${if (tab.isRunning) " · activa" else ""}",
                      fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    )
                  },
                  leadingIcon = {
                    Box(
                      modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (tab.isRunning) theme.accent else MaterialTheme.colorScheme.outline)
                    )
                  },
                  trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                      if (selected) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = theme.accent, modifier = Modifier.size(18.dp))
                      }
                      if (terminalState.sessions.size > 1) {
                        IconButton(
                          onClick = { onCloseTab(tab.sessionId) },
                          modifier = Modifier.size(32.dp).testTag("terminal_close_tab_${tab.sessionId}"),
                        ) {
                          Icon(Icons.Filled.Close, contentDescription = "Cerrar ${tab.title}", modifier = Modifier.size(16.dp))
                        }
                      }
                    }
                  },
                  onClick = {
                    showContextMenu = false
                    onSelectTab(tab.sessionId)
                  },
                  modifier = Modifier.testTag("terminal_tab_${tab.sessionId}"),
                )
              }
              DropdownMenuItem(
                text = { Text("Nueva pestaña de terminal") },
                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                onClick = {
                  showContextMenu = false
                  onNewTab()
                },
                modifier = Modifier.testTag("terminal_new_tab_button"),
              )

              HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

              // Group 2: Modes & Tools
              MenuSectionHeader("Herramientas de terminal")
              DropdownMenuItem(
                text = { Text("Paleta de comandos contextual") },
                leadingIcon = { Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = theme.accent) },
                onClick = {
                  showContextMenu = false
                  onOpenCommandPalette()
                },
                modifier = Modifier.testTag("terminal_palette_button"),
              )
              DropdownMenuItem(
                text = { Text(if (terminalState.splitEnabled) "Desactivar Split dual-cartucho" else "Split dual-cartucho (A / B)") },
                leadingIcon = { Icon(Icons.Filled.ViewColumn, contentDescription = null) },
                trailingIcon = {
                  if (terminalState.splitEnabled) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = theme.accent)
                  }
                },
                onClick = {
                  showContextMenu = false
                  onToggleSplit()
                },
                modifier = Modifier.testTag("terminal_split_toggle"),
              )
              DropdownMenuItem(
                text = { Text(if (trackpadEnabled) "Ocultar Puck táctil 360°" else "Mostrar Puck táctil 360°") },
                leadingIcon = { Icon(Icons.Filled.Gamepad, contentDescription = null) },
                trailingIcon = {
                  if (trackpadEnabled) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = theme.accent)
                  }
                },
                onClick = {
                  showContextMenu = false
                  onToggleTrackpad()
                },
                modifier = Modifier.testTag("terminal_trackpad_toggle"),
              )
              val capsulesMode = terminalState.viewMode == TerminalViewMode.CAPSULES
              DropdownMenuItem(
                text = { Text(if (capsulesMode) "Cambiar a vista VT100 clásica" else "Cambiar a Cápsulas Semánticas (${terminalState.capsules.size})") },
                leadingIcon = {
                  Icon(
                    if (capsulesMode) Icons.Filled.Terminal else Icons.Filled.ViewAgenda,
                    contentDescription = null,
                  )
                },
                onClick = {
                  showContextMenu = false
                  onToggleViewMode()
                },
                modifier = Modifier.testTag("terminal_view_mode_toggle"),
              )
              DropdownMenuItem(
                text = { Text(if (terminalState.xrayEnabled) "Ocultar Rayos-X del kernel" else "Mostrar Rayos-X del kernel (ptrace)") },
                leadingIcon = { Icon(Icons.Filled.Memory, contentDescription = null) },
                trailingIcon = {
                  if (terminalState.xrayEnabled) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = theme.accent)
                  }
                },
                onClick = {
                  showContextMenu = false
                  onToggleXRay()
                },
                modifier = Modifier.testTag("terminal_xray_toggle"),
              )
              DropdownMenuItem(
                text = { Text(if (zenFocusEnabled) "Salir de Modo Enfoque" else "Modo Enfoque máximo") },
                leadingIcon = {
                  Icon(
                    if (zenFocusEnabled) Icons.Filled.CloseFullscreen else Icons.Filled.OpenInFull,
                    contentDescription = null,
                  )
                },
                trailingIcon = {
                  if (zenFocusEnabled) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = theme.accent)
                  }
                },
                onClick = {
                  showContextMenu = false
                  onToggleZenFocus()
                },
                modifier = Modifier.testTag("terminal_zen_focus_toggle"),
              )

              HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

              // Group 3: Cartridge & System
              MenuSectionHeader("Cartucho y apariencia")
              DropdownMenuItem(
                text = { Text("Gestionar paquetes") },
                leadingIcon = { Icon(Icons.Filled.Inventory2, contentDescription = null) },
                onClick = {
                  showContextMenu = false
                  onOpenPackages()
                },
                modifier = Modifier.testTag("terminal_packages_button"),
              )
              if (!isBase) {
                DropdownMenuItem(
                  text = { Text("Inspeccionar cambios COW (+$upperCount)") },
                  leadingIcon = { Icon(Icons.Filled.Layers, contentDescription = null) },
                  onClick = {
                    showContextMenu = false
                    onInspectCowChanges()
                  },
                  modifier = Modifier.testTag("terminal_cow_menu_item"),
                )
              }
              if (terminalState.hasBashAvailable) {
                DropdownMenuItem(
                  text = { Text(if (terminalState.preferBash) "Usar shell /bin/sh" else "Usar shell /bin/bash") },
                  leadingIcon = { Icon(Icons.Filled.Terminal, contentDescription = null) },
                  onClick = {
                    showContextMenu = false
                    onToggleShell()
                  },
                  modifier = Modifier.testTag("terminal_shell_chip"),
                )
              }
              DropdownMenuItem(
                text = { Text("Tema de colores (${theme.label})") },
                leadingIcon = { Icon(Icons.Filled.Palette, contentDescription = null, tint = theme.accent) },
                onClick = { showThemeSubmenu = true },
                modifier = Modifier.testTag("terminal_theme_button"),
              )
              DropdownMenuItem(
                text = { Text("Limpiar pantalla") },
                leadingIcon = { Icon(Icons.Filled.ClearAll, contentDescription = null) },
                onClick = {
                  showContextMenu = false
                  onClear()
                },
                modifier = Modifier.testTag("terminal_clear_button"),
              )
              DropdownMenuItem(
                text = { Text("Diagnóstico del entorno") },
                leadingIcon = { Icon(Icons.Filled.BugReport, contentDescription = null) },
                onClick = {
                  showContextMenu = false
                  onOpenDiagnostics()
                },
                modifier = Modifier.testTag("terminal_diag_shortcut"),
              )
            } else {
              MenuSectionHeader("Tema de colores")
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
                    showThemeSubmenu = false
                    showContextMenu = false
                    onSelectTheme(candidate)
                  },
                  modifier = Modifier.testTag("terminal_theme_${candidate.id}"),
                )
              }
              HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
              DropdownMenuItem(
                text = { Text("Volver al menú") },
                onClick = { showThemeSubmenu = false },
              )
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun MenuSectionHeader(title: String) {
  Text(
    text = title,
    style = MaterialTheme.typography.labelSmall,
    fontWeight = FontWeight.Bold,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
  )
}
