package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.TerminalUiState
import com.example.terminal.TerminalColorTheme
import com.example.ui.theme.JetBrainsMonoFontFamily

/**
 * Live X-Ray Kernel Telemetry strip ("Modo Rayos-X del Kernel Virtual").
 * Renders atomic ptrace syscall/VFS/seccomp counters emitted by kexec_vfs.c when active,
 * alongside real PTY engine & VT100 state metrics.
 */
@Composable
internal fun TerminalXRayBar(
  terminalState: TerminalUiState,
  theme: TerminalColorTheme,
  modifier: Modifier = Modifier,
) {
  val xray = terminalState.xray
  Column(
    modifier = modifier
      .fillMaxWidth()
      .testTag("terminal_xray_bar"),
  ) {
    Surface(
      color = theme.bgBottom.copy(alpha = 0.92f),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.Memory,
              contentDescription = null,
              tint = theme.accent,
              modifier = Modifier.size(13.dp),
            )
            Text(
              text = if (xray != null) "X-RAY ptrace · ${xray.virtualExe.ifBlank { "/bin/sh" }}" else "X-RAY · ${terminalState.mode?.label ?: "PTY"}",
              style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.SemiBold,
              ),
              color = theme.accent,
            )
          }
          Text(
            text = "${terminalState.snapshot.cols}×${terminalState.snapshot.rows} · sb:${terminalState.snapshot.scrollbackCount}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            color = theme.defaultFg.copy(alpha = 0.7f),
          )
        }

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          if (xray != null) {
            XRayMetricChip("syscalls", xray.syscalls.toString(), theme)
            XRayMetricChip("vfs", xray.vfsOps.toString(), theme)
            XRayMetricChip("seccomp", xray.seccompEmulated.toString(), theme)
            XRayMetricChip("exec", xray.execChains.toString(), theme)
            XRayMetricChip("procs", xray.activeProcs.toString(), theme)
            if (xray.lastSyscallNr >= 0) {
              XRayMetricChip("nr", xray.lastSyscallNr.toString(), theme)
            }
          } else {
            XRayMetricChip("motor", terminalState.mode?.name ?: "INACTIVO", theme)
            XRayMetricChip("decckm", if (terminalState.snapshot.applicationCursorKeys) "ON" else "OFF", theme)
            XRayMetricChip("alt", if (terminalState.snapshot.isAltScreen) "TUI" else "MAIN", theme)
            XRayMetricChip("cápsulas", terminalState.capsules.size.toString(), theme)
          }
        }
      }
    }
    HorizontalDivider(color = theme.borderUnfocused.copy(alpha = 0.8f))
  }
}

@Composable
private fun XRayMetricChip(
  label: String,
  value: String,
  theme: TerminalColorTheme,
) {
  Surface(
    shape = RoundedCornerShape(6.dp),
    color = theme.headerBg,
    border = BorderStroke(1.dp, theme.borderUnfocused),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
        color = theme.defaultFg.copy(alpha = 0.62f),
      )
      Text(
        text = value,
        style = MaterialTheme.typography.labelSmall.copy(
          fontFamily = JetBrainsMonoFontFamily,
          fontWeight = FontWeight.Bold,
        ),
        color = theme.accent,
      )
    }
  }
}
