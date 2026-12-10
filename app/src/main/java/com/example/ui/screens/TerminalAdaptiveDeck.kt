package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.TerminalUiState
import com.example.cartridge.PackageEcosystem
import com.example.terminal.TerminalColorTheme

enum class TerminalDeckCategory(val id: String, val label: String) {
  AUTO("auto", "Auto"),
  NAV("nav", "Nav"),
  SYMBOLS("symbols", "Símbolos"),
  CARTRIDGE("cartridge", "Cartucho"),
}

/**
 * Uncluttered 48dp Bottom Extra-Keys Bar with a clean Contextual Menu ("Teclas").
 * Displays only 4–5 essentials directly across the screen width (no cramped/cut horizontal scroller),
 * while organizing Clipboard, Signals/TUI, Cursor Navigation, Bash Symbols, Font Zoom, and
 * Quick Cartridge commands inside a crisp grouped contextual menu popover.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TerminalAdaptiveDeck(
  terminalState: TerminalUiState,
  activeEcosystem: PackageEcosystem,
  theme: TerminalColorTheme,
  isImeVisible: Boolean = false,
  onSend: (String) -> Unit,
  onRunQuick: (String) -> Unit,
  onCopy: () -> Unit,
  onPaste: () -> Unit,
  onToggleCtrl: () -> Unit,
  onToggleAlt: () -> Unit,
  onToggleShell: () -> Unit,
  onZoomOut: () -> Unit,
  onZoomIn: () -> Unit,
  onRunPackageOperation: (title: String, command: String, ecosystem: PackageEcosystem) -> Unit,
  onResetInputCounter: () -> Unit,
  onFocusKeyboard: () -> Unit,
  onDismissKeyboard: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val isAltScreen = terminalState.snapshot.isAltScreen
  val arrowPrefix = if (terminalState.snapshot.applicationCursorKeys) "\u001bO" else "\u001b["
  var showBottomMenu by remember { mutableStateOf(false) }

  Surface(
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
    modifier = modifier.fillMaxWidth().testTag("terminal_bottom_bar"),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 6.dp, vertical = 2.dp),
      horizontalArrangement = Arrangement.spacedBy(5.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      // Only 4 primary balanced keys + 1 contextual menu trigger — never clipped on screen!
      CompactBarKey(
        label = "TAB",
        modifier = Modifier.weight(1f),
        onClick = { onSend("\t") },
      )
      CompactBarKey(
        label = "ESC",
        modifier = Modifier.weight(1f),
        onClick = { onSend("\u001b") },
      )
      if (isAltScreen) {
        CompactBarKey(
          label = "^O",
          modifier = Modifier.weight(1f).testTag("terminal_tui_ctrl_o"),
          onClick = { onSend("\u000F") },
        )
        CompactBarKey(
          label = "^X",
          modifier = Modifier.weight(1f).testTag("terminal_tui_ctrl_x"),
          onClick = { onSend("\u0018") },
        )
      } else {
        FilterChip(
          selected = terminalState.ctrlArmed,
          onClick = {
            onResetInputCounter()
            onToggleCtrl()
            onFocusKeyboard()
          },
          label = {
            Text(
              text = "CTRL",
              style = MaterialTheme.typography.labelSmall,
              maxLines = 1,
              overflow = TextOverflow.Clip,
            )
          },
          modifier = Modifier.weight(1.1f).heightIn(min = 44.dp).testTag("terminal_ctrl_chip"),
        )
        OutlinedButton(
          onClick = onPaste,
          contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier.weight(1.25f).heightIn(min = 44.dp).testTag("terminal_paste_button"),
        ) {
          Icon(
            Icons.Filled.ContentPaste,
            contentDescription = "Pegar",
            modifier = Modifier.size(14.dp),
          )
          Spacer(Modifier.width(3.dp))
          Text("Pegar", style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
      }

      // Contextual Bottom Menu Trigger
      Box(modifier = Modifier.weight(1.3f)) {
        OutlinedButton(
          onClick = { showBottomMenu = true },
          contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag("terminal_bottom_menu_button"),
        ) {
          Icon(
            Icons.Filled.Tune,
            contentDescription = null,
            tint = theme.accent,
            modifier = Modifier.size(14.dp),
          )
          Spacer(Modifier.width(3.dp))
          Text(
            text = "Teclas",
            style = MaterialTheme.typography.labelSmall,
            color = theme.accent,
            maxLines = 1,
          )
          Icon(
            Icons.Filled.ArrowDropDown,
            contentDescription = "Abrir menú contextual de teclas",
            tint = theme.accent,
            modifier = Modifier.size(15.dp),
          )
        }

        DropdownMenu(
          expanded = showBottomMenu,
          onDismissRequest = { showBottomMenu = false },
          modifier = Modifier
            .widthIn(min = 272.dp, max = 330.dp)
            .heightIn(max = 430.dp)
            .testTag("terminal_bottom_context_menu"),
        ) {
          // Section 1: Clipboard, Modifiers & IME
          MenuSectionHeader("Edición y modificadores")
          DropdownMenuItem(
            text = { Text("Copiar salida de terminal") },
            leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
            onClick = {
              showBottomMenu = false
              onCopy()
            },
            modifier = Modifier.testTag("terminal_copy_button"),
          )
          if (isAltScreen) {
            DropdownMenuItem(
              text = { Text("Pegar portapapeles") },
              leadingIcon = { Icon(Icons.Filled.ContentPaste, contentDescription = null) },
              onClick = {
                showBottomMenu = false
                onPaste()
              },
              modifier = Modifier.testTag("terminal_paste_button"),
            )
          }
          DropdownMenuItem(
            text = { Text(if (terminalState.altArmed) "Desactivar ALT" else "Activar modificador ALT") },
            trailingIcon = {
              if (terminalState.altArmed) {
                Icon(Icons.Filled.Check, contentDescription = null, tint = theme.accent)
              }
            },
            onClick = {
              showBottomMenu = false
              onResetInputCounter()
              onToggleAlt()
              onFocusKeyboard()
            },
            modifier = Modifier.testTag("terminal_alt_menu_item"),
          )
          if (isImeVisible) {
            DropdownMenuItem(
              text = { Text("Ocultar teclado") },
              leadingIcon = { Icon(Icons.Filled.KeyboardHide, contentDescription = null) },
              onClick = {
                showBottomMenu = false
                onDismissKeyboard()
              },
              modifier = Modifier.testTag("terminal_hide_ime_button"),
            )
          }

          HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

          // Section 2: Navigation Arrows & Paging in clean wrap grid
          MenuSectionHeader("Navegación de cursor")
          FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            MenuKeyTile("↑") { onSend("${arrowPrefix}A") }
            MenuKeyTile("↓") { onSend("${arrowPrefix}B") }
            MenuKeyTile("←") { onSend("${arrowPrefix}D") }
            MenuKeyTile("→") { onSend("${arrowPrefix}C") }
            MenuKeyTile("HOME", Modifier.testTag("terminal_home_key")) { onSend("${arrowPrefix}H") }
            MenuKeyTile("END", Modifier.testTag("terminal_end_key")) { onSend("${arrowPrefix}F") }
            MenuKeyTile("PGUP", Modifier.testTag("terminal_pgup_key")) { onSend("\u001b[5~") }
            MenuKeyTile("PGDN", Modifier.testTag("terminal_pgdn_key")) { onSend("\u001b[6~") }
          }

          HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

          // Section 3: Signals & TUI controls
          MenuSectionHeader("Señales y editor TUI")
          FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            MenuKeyTile("^C") { onSend("\u0003") }
            MenuKeyTile("^D") { onSend("\u0004") }
            MenuKeyTile("^Z") { onSend("\u001A") }
            MenuKeyTile("^L") { onSend("\u000C") }
            if (!isAltScreen) {
              MenuKeyTile("^O", Modifier.testTag("terminal_tui_ctrl_o")) { onSend("\u000F") }
              MenuKeyTile("^X", Modifier.testTag("terminal_tui_ctrl_x")) { onSend("\u0018") }
            }
            MenuKeyTile("^W") { onSend("\u0017") }
            MenuKeyTile("^K") { onSend("\u000B") }
          }

          HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

          // Section 4: Symbols in clean grid
          MenuSectionHeader("Símbolos frecuentes")
          FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            listOf("|", "/", "-", "~", ":", ">", "&&", "||", "*", "=", "$()", "\"\"").forEach { sym ->
              MenuKeyTile(sym) {
                val payload = if (sym == "&&" || sym == "||") " $sym " else sym
                onSend(payload)
              }
            }
          }

          HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

          // Section 5: Font Zoom & Cartridge Quick Actions
          MenuSectionHeader("Fuente (${terminalState.fontSizeSp}sp) y cartucho")
          Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            OutlinedButton(
              onClick = onZoomOut,
              enabled = terminalState.fontSizeSp > 10,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
              modifier = Modifier.weight(1f).heightIn(min = 40.dp).testTag("terminal_zoom_out_button"),
            ) {
              Text("A-", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
              onClick = onZoomIn,
              enabled = terminalState.fontSizeSp < 18,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
              modifier = Modifier.weight(1f).heightIn(min = 40.dp).testTag("terminal_zoom_in_button"),
            ) {
              Text("A+", style = MaterialTheme.typography.labelMedium)
            }
          }
          DropdownMenuItem(
            text = { Text("Explorar raíz (ls -la /)") },
            onClick = {
              showBottomMenu = false
              onRunQuick("ls -la /")
            },
          )
          DropdownMenuItem(
            text = { Text("Info del sistema (uname -a && id)") },
            onClick = {
              showBottomMenu = false
              onRunQuick("cat /etc/os-release 2>/dev/null; uname -a && id")
            },
          )
          DropdownMenuItem(
            text = { Text("Actualizar índices (${activeEcosystem.cliName})") },
            onClick = {
              showBottomMenu = false
              onRunPackageOperation(
                "Actualizando índices (${activeEcosystem.cliName})",
                activeEcosystem.updateCommand(),
                activeEcosystem,
              )
            },
          )
          if (terminalState.hasBashAvailable) {
            DropdownMenuItem(
              text = { Text(if (terminalState.preferBash) "Preferir sh en próximas sesiones" else "Preferir bash en próximas sesiones") },
              onClick = {
                showBottomMenu = false
                onToggleShell()
                onFocusKeyboard()
              },
            )
          }
        }
      }
    }
  }
}

@Composable
private fun CompactBarKey(
  label: String,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  OutlinedButton(
    onClick = onClick,
    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
    shape = RoundedCornerShape(10.dp),
    modifier = modifier.heightIn(min = 44.dp),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      maxLines = 1,
      overflow = TextOverflow.Clip,
    )
  }
}

@Composable
private fun MenuKeyTile(
  label: String,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(8.dp),
    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = modifier.heightIn(min = 38.dp),
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
      Text(text = label, style = MaterialTheme.typography.labelMedium)
    }
  }
}
