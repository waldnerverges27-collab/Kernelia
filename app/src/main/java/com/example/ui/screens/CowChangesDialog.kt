package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.CowChangesUiState
import com.example.cartridge.CowChangeEntry
import com.example.cartridge.CartridgeInfo

@Composable
fun CowChangesDialog(
  state: CowChangesUiState,
  onDismiss: () -> Unit,
  onRevertEntry: (CowChangeEntry) -> Unit,
  onResetAll: (CartridgeInfo) -> Unit,
) {
  val cartridge = state.cartridge ?: return
  val whiteouts = state.entries.count { it.isWhiteout }
  val files = state.entries.size - whiteouts

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Capa COW · ${cartridge.name}", style = MaterialTheme.typography.titleMedium)
        Text(
          text = "$files archivos en upper · $whiteouts whiteouts (.wh.*)",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.secondary,
        )
      }
    },
    text = {
      if (state.entries.isEmpty()) {
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainer,
          shape = RoundedCornerShape(10.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = "Este clon aún no tiene cambios en la capa upper respecto al cartucho base.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(12.dp),
          )
        }
      } else {
        LazyColumn(
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 300.dp)
            .testTag("cow_changes_list"),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          items(state.entries, key = { "${it.isWhiteout}:${it.virtualPath}" }) { entry ->
            CowChangeRow(
              entry = entry,
              onRevert = { onRevertEntry(entry) },
            )
          }
        }
      }
    },
    dismissButton = {
      if (state.entries.isNotEmpty()) {
        TextButton(
          onClick = { onResetAll(cartridge) },
          modifier = Modifier.testTag("cow_reset_all_button"),
        ) {
          Icon(
            Icons.Filled.DeleteSweep,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = " Limpiar todo",
            color = MaterialTheme.colorScheme.error,
          )
        }
      }
    },
    confirmButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.testTag("close_cow_changes_button"),
      ) {
        Text("Cerrar")
      }
    },
  )
}

@Composable
private fun CowChangeRow(
  entry: CowChangeEntry,
  onRevert: () -> Unit,
) {
  val (badgeLabel, containerColor, contentColor) = when {
    entry.isWhiteout -> Triple(
      "WHITEOUT",
      MaterialTheme.colorScheme.errorContainer,
      MaterialTheme.colorScheme.onErrorContainer,
    )
    entry.shadowsLower -> Triple(
      "COPY-UP",
      MaterialTheme.colorScheme.secondaryContainer,
      MaterialTheme.colorScheme.onSecondaryContainer,
    )
    else -> Triple(
      "NUEVO",
      MaterialTheme.colorScheme.primaryContainer,
      MaterialTheme.colorScheme.onPrimaryContainer,
    )
  }

  Card(
    shape = RoundedCornerShape(10.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().testTag("cow_entry_${entry.virtualPath}"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
        imageVector = Icons.Filled.Layers,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(18.dp),
      )
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = entry.virtualPath,
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.Medium,
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Surface(color = containerColor, shape = RoundedCornerShape(6.dp)) {
            Text(
              text = badgeLabel,
              style = MaterialTheme.typography.labelSmall,
              color = contentColor,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
          }
          Text(
            text = if (entry.isWhiteout) {
              "Oculta entrada de base"
            } else {
              "${entry.sizeBytes} B"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
      IconButton(
        onClick = onRevert,
        modifier = Modifier.testTag("revert_cow_${entry.virtualPath}"),
      ) {
        Icon(
          Icons.Filled.Restore,
          contentDescription = "Revertir ${entry.virtualPath}",
          tint = MaterialTheme.colorScheme.tertiary,
        )
      }
    }
  }
}
