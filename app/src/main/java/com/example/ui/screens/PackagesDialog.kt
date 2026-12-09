package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.PackagesUiState
import com.example.cartridge.AlpinePackageParser
import com.example.cartridge.InstalledApkPackage
import java.util.Locale

@Composable
fun PackagesDialog(
  state: PackagesUiState,
  onDismiss: () -> Unit,
  onRefresh: () -> Unit,
  onRunApkUpdate: () -> Unit,
  onRunApkUpgrade: () -> Unit,
  onToggleCommunityRepo: (Boolean) -> Unit,
  onInstallPackage: (String) -> Unit,
  onRemovePackage: (String) -> Unit,
) {
  val cartridge = state.cartridge ?: return
  var packageInput by remember { mutableStateOf("") }
  var filterQuery by remember { mutableStateOf("") }

  val filteredPackages = remember(state.installedPackages, filterQuery) {
    val q = filterQuery.trim()
    if (q.isEmpty()) {
      state.installedPackages
    } else {
      state.installedPackages.filter {
        it.name.contains(q, ignoreCase = true) ||
          it.description.contains(q, ignoreCase = true)
      }
    }
  }
  val installedNames = remember(state.installedPackages) {
    state.installedPackages.mapTo(hashSetOf()) { it.name }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text("Paquetes apk · ${cartridge.name}", style = MaterialTheme.typography.titleMedium)
          Text(
            text = if (cartridge.isBase) {
              "Cartucho base · ${state.installedPackages.size} instalados"
            } else {
              val cloneCount = state.installedPackages.count { it.addedInClone }
              "Capa COW aislada · $cloneCount en clon / ${state.installedPackages.size} total"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
          )
        }
        IconButton(
          onClick = onRefresh,
          modifier = Modifier.testTag("packages_refresh_button"),
        ) {
          Icon(Icons.Filled.Refresh, contentDescription = "Recargar lista de paquetes")
        }
      }
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (!state.isAlpineInstalled) {
          Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = "Instala primero Alpine ARM64 en base-0.1.0 para gestionar paquetes con apk.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.padding(10.dp),
            )
          }
        } else {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedTextField(
              value = packageInput,
              onValueChange = { packageInput = it },
              label = { Text("Paquete Alpine (ej. nano)") },
              singleLine = true,
              modifier = Modifier.weight(1f).testTag("apk_package_input"),
            )
            Button(
              onClick = {
                val clean = packageInput.trim()
                if (clean.isNotEmpty()) {
                  onInstallPackage(clean)
                }
              },
              enabled = packageInput.trim().isNotEmpty(),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
              modifier = Modifier.heightIn(min = 48.dp).testTag("apk_install_button"),
            ) {
              Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(4.dp))
              Text("Instalar")
            }
          }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedButton(
              onClick = onRunApkUpdate,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
              modifier = Modifier.heightIn(min = 48.dp).testTag("apk_update_button"),
            ) {
              Text("apk update", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
              onClick = onRunApkUpgrade,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
              modifier = Modifier.heightIn(min = 48.dp).testTag("apk_upgrade_button"),
            ) {
              Text("apk upgrade", style = MaterialTheme.typography.labelSmall)
            }
            FilterChip(
              selected = state.communityRepoEnabled,
              onClick = { onToggleCommunityRepo(!state.communityRepoEnabled) },
              label = {
                Text(
                  text = if (state.communityRepoEnabled) "community ✓" else "+ community",
                  style = MaterialTheme.typography.labelSmall,
                )
              },
              modifier = Modifier.heightIn(min = 48.dp).testTag("apk_community_chip"),
            )
            AlpinePackageParser.curatedPackages.forEach { pkg ->
              val alreadyInstalled = pkg.name in installedNames
              OutlinedButton(
                onClick = { onInstallPackage(pkg.name) },
                enabled = !alreadyInstalled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 48.dp),
              ) {
                Text(
                  text = if (alreadyInstalled) "${pkg.name} ✓" else "+ ${pkg.name}",
                  style = MaterialTheme.typography.labelSmall,
                )
              }
            }
          }

          OutlinedTextField(
            value = filterQuery,
            onValueChange = { filterQuery = it },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            placeholder = { Text("Filtrar ${state.installedPackages.size} paquetes...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("apk_filter_input"),
          )

          if (filteredPackages.isEmpty()) {
            Text(
              text = "No hay paquetes que coincidan.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(vertical = 8.dp),
            )
          } else {
            LazyColumn(
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 260.dp)
                .testTag("apk_installed_list"),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              items(filteredPackages, key = { it.name }) { pkg ->
                InstalledPackageRow(
                  pkg = pkg,
                  onRemove = { onRemovePackage(pkg.name) },
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.testTag("close_packages_button"),
      ) {
        Text("Cerrar")
      }
    },
  )
}

@Composable
private fun InstalledPackageRow(
  pkg: InstalledApkPackage,
  onRemove: () -> Unit,
) {
  Card(
    shape = RoundedCornerShape(10.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().testTag("apk_pkg_${pkg.name}"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Icon(
        imageVector = Icons.Filled.Inventory2,
        contentDescription = null,
        tint = if (pkg.addedInClone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
        modifier = Modifier.size(18.dp),
      )
      Column(modifier = Modifier.weight(1f)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(pkg.name, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
          val sizeLabel = formatPackageSize(pkg.installedSizeBytes)
          Text(
            text = if (sizeLabel != null) "${pkg.version} · $sizeLabel" else pkg.version,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        if (pkg.description.isNotEmpty()) {
          Text(
            text = pkg.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
          )
        }
      }
      if (pkg.addedInClone) {
        Surface(
          color = MaterialTheme.colorScheme.primaryContainer,
          shape = RoundedCornerShape(6.dp),
        ) {
          Text(
            text = "CLON",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
      }
      IconButton(
        onClick = onRemove,
        modifier = Modifier.testTag("apk_remove_${pkg.name}"),
      ) {
        Icon(
          Icons.Filled.DeleteOutline,
          contentDescription = "Desinstalar ${pkg.name}",
          tint = MaterialTheme.colorScheme.error,
        )
      }
    }
  }
}

private fun formatPackageSize(bytes: Long): String? {
  if (bytes <= 0L) return null
  return when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
  }
}

