package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.PackagesUiState

private enum class PackagesDialogTab(
  val label: String,
  val testTag: String,
) {
  INSTALLED("Instalados", "packages_tab_installed"),
  CATALOG("Catálogo", "packages_tab_catalog"),
  REPOS("Repositorios", "packages_tab_repos"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PackagesDialog(
  state: PackagesUiState,
  onDismiss: () -> Unit,
  onRefresh: () -> Unit,
  onRunApkUpdate: () -> Unit,
  onRunApkUpgrade: () -> Unit,
  onRunApkFix: () -> Unit = {},
  onCleanCache: () -> Unit = {},
  onToggleCommunityRepo: (Boolean) -> Unit,
  onToggleEdgeTestingRepo: (Boolean) -> Unit = {},
  onSelectMirror: (String) -> Unit = {},
  onSaveRepositoriesText: (String) -> Unit = {},
  onInstallPackage: (String) -> Unit,
  onRemovePackage: (String) -> Unit,
) {
  val cartridge = state.cartridge ?: return
  var selectedTab by rememberSaveable(cartridge.id) { mutableStateOf(PackagesDialogTab.INSTALLED) }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = MaterialTheme.colorScheme.surface,
      tonalElevation = 6.dp,
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 20.dp)
        .widthIn(max = 620.dp),
    ) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            val libcTag = if (state.libcFlavor.label != "sin libc") " · ${state.libcFlavor.label}" else ""
            Text(
              text = "Paquetes (${state.ecosystem.cliName}$libcTag) · ${cartridge.name}",
              style = MaterialTheme.typography.titleMedium,
            )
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
            Icon(Icons.Filled.Refresh, contentDescription = "Recargar paquetes e índices")
          }
        }

        if (!state.isAlpineInstalled) {
          Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text = "Instala primero Alpine ARM64 en base-0.1.0 (o importa un rootfs apt/pacman) para gestionar paquetes.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.padding(12.dp),
            )
          }
        } else {
          if (state.statusMessage != null) {
            Surface(
              color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Text(
                text = state.statusMessage,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
              )
            }
          }

          PrimaryTabRow(selectedTabIndex = selectedTab.ordinal) {
            PackagesDialogTab.entries.forEach { tab ->
              Tab(
                selected = selectedTab == tab,
                onClick = { selectedTab = tab },
                text = { Text(tab.label, maxLines = 1) },
                modifier = Modifier.testTag(tab.testTag),
              )
            }
          }

          when (selectedTab) {
            PackagesDialogTab.INSTALLED -> InstalledPackagesTab(
              state = state,
              onInstallPackage = onInstallPackage,
              onRemovePackage = onRemovePackage,
            )
            PackagesDialogTab.CATALOG -> CatalogPackagesTab(
              state = state,
              onInstallPackage = onInstallPackage,
            )
            PackagesDialogTab.REPOS -> ReposPackagesTab(
              state = state,
              onRunUpdate = onRunApkUpdate,
              onRunUpgrade = onRunApkUpgrade,
              onRunFix = onRunApkFix,
              onCleanCache = onCleanCache,
              onToggleCommunityRepo = onToggleCommunityRepo,
              onToggleEdgeTestingRepo = onToggleEdgeTestingRepo,
              onSelectMirror = onSelectMirror,
              onSaveRepositoriesText = onSaveRepositoriesText,
            )
          }
        }

        HorizontalDivider()
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.End,
        ) {
          TextButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("close_packages_button"),
          ) {
            Text("Cerrar")
          }
        }
      }
    }
  }
}
