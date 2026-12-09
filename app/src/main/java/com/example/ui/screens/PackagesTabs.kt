package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.PackagesUiState
import com.example.cartridge.AlpinePackageParser
import com.example.cartridge.InstalledApkPackage
import com.example.cartridge.PackageEcosystem
import java.util.Locale

@Composable
internal fun InstalledPackagesTab(
  state: PackagesUiState,
  onInstallPackage: (String) -> Unit,
  onRemovePackage: (String) -> Unit,
) {
  val cartridge = state.cartridge ?: return
  var filterQuery by remember { mutableStateOf("") }
  var onlyClone by remember(cartridge.id) { mutableStateOf(false) }
  var onlyExplicit by remember(cartridge.id) { mutableStateOf(false) }
  var expandedName by remember { mutableStateOf<String?>(null) }

  val filteredPackages = remember(state.installedPackages, filterQuery, onlyClone, onlyExplicit) {
    val q = filterQuery.trim()
    state.installedPackages.filter { pkg ->
      val matchQuery = q.isEmpty() ||
        pkg.name.contains(q, ignoreCase = true) ||
        pkg.description.contains(q, ignoreCase = true) ||
        pkg.origin.contains(q, ignoreCase = true)
      val matchClone = !onlyClone || pkg.addedInClone
      val matchExplicit = !onlyExplicit || pkg.isExplicit
      matchQuery && matchClone && matchExplicit
    }
  }

  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 420.dp)
      .testTag("apk_installed_list"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    item(key = "filter_header") {
      OutlinedTextField(
        value = filterQuery,
        onValueChange = { filterQuery = it },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        placeholder = { Text("Filtrar ${state.installedPackages.size} paquetes...") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("apk_filter_input"),
      )
    }

    val worldCount = state.installedPackages.count { it.isExplicit }
    if (!cartridge.isBase || worldCount > 0) {
      item(key = "filter_chips") {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          if (!cartridge.isBase) {
            val cloneCount = state.installedPackages.count { it.addedInClone }
            FilterChip(
              selected = onlyClone,
              onClick = { onlyClone = !onlyClone },
              label = { Text("Solo clon COW ($cloneCount)", style = MaterialTheme.typography.labelSmall) },
              modifier = Modifier.heightIn(min = 48.dp).testTag("apk_filter_clone_chip"),
            )
          }
          if (worldCount > 0) {
            FilterChip(
              selected = onlyExplicit,
              onClick = { onlyExplicit = !onlyExplicit },
              label = { Text("Explícitos world ($worldCount)", style = MaterialTheme.typography.labelSmall) },
              modifier = Modifier.heightIn(min = 48.dp).testTag("apk_filter_world_chip"),
            )
          }
        }
      }
    }

    if (filteredPackages.isEmpty()) {
      item(key = "empty_installed") {
        Surface(
          color = MaterialTheme.colorScheme.surfaceContainerLow,
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = "No hay paquetes instalados que coincidan con el filtro.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp),
          )
        }
      }
    } else {
      items(filteredPackages, key = { it.name }) { pkg ->
        val expanded = expandedName == pkg.name
        InstalledPackageRow(
          pkg = pkg,
          ecosystem = state.ecosystem,
          expanded = expanded,
          onToggleExpand = { expandedName = if (expanded) null else pkg.name },
          onReinstall = { onInstallPackage(pkg.name) },
          onRemove = { onRemovePackage(pkg.name) },
        )
      }
    }
  }
}

@Composable
private fun InstalledPackageRow(
  pkg: InstalledApkPackage,
  ecosystem: PackageEcosystem,
  expanded: Boolean,
  onToggleExpand: () -> Unit,
  onReinstall: () -> Unit,
  onRemove: () -> Unit,
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onToggleExpand)
      .testTag("apk_pkg_${pkg.name}"),
  ) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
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
            Text(
              text = pkg.name,
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            val sizeLabel = formatPackageSize(pkg.installedSizeBytes)
            Text(
              text = if (sizeLabel != null) "${pkg.version} · $sizeLabel" else pkg.version,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          if (pkg.description.isNotEmpty()) {
            Text(
              text = pkg.description,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = if (expanded) 4 else 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        if (pkg.addedInClone) {
          PackageBadge("CLON", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        } else if (pkg.isExplicit) {
          val explicitLabel = when (ecosystem) {
            PackageEcosystem.APT, PackageEcosystem.PACMAN -> "EXPLÍCITO"
            else -> "WORLD"
          }
          PackageBadge(explicitLabel, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        }
        Icon(
          imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
          contentDescription = if (expanded) "Contraer detalles" else "Expandir detalles",
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(18.dp),
        )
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

      if (expanded) {
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          if (pkg.origin.isNotEmpty()) {
            DetailLine("Origen", pkg.origin)
          }
          if (pkg.license.isNotEmpty()) {
            DetailLine("Licencia", pkg.license)
          }
          if (pkg.url.isNotEmpty()) {
            DetailLine("URL", pkg.url)
          }
          if (pkg.dependencies.isNotEmpty()) {
            DetailLine("Dependencias (${pkg.dependencies.size})", pkg.dependencies.take(8).joinToString(", "))
          }
          Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.End,
          ) {
            OutlinedButton(
              onClick = onReinstall,
              modifier = Modifier.heightIn(min = 48.dp).testTag("apk_reinstall_${pkg.name}"),
            ) {
              Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(6.dp))
              Text("Reinstalar")
            }
          }
        }
      }
    }
  }
}

@Composable
private fun DetailLine(label: String, value: String) {
  Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(
      text = "$label:",
      style = MaterialTheme.typography.labelSmall,
      fontWeight = FontWeight.SemiBold,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

@Composable
private fun PackageBadge(
  text: String,
  containerColor: androidx.compose.ui.graphics.Color,
  contentColor: androidx.compose.ui.graphics.Color,
) {
  Surface(color = containerColor, shape = RoundedCornerShape(6.dp)) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelSmall,
      color = contentColor,
      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CatalogPackagesTab(
  state: PackagesUiState,
  onInstallPackage: (String) -> Unit,
) {
  var packageInput by remember { mutableStateOf("") }
  var catalogFilter by remember { mutableStateOf("") }
  val installedNames = remember(state.installedPackages) {
    state.installedPackages.mapTo(hashSetOf()) { it.name }
  }

  val catalogEntries = remember(state.cachedCatalogPackages, catalogFilter) {
    val q = catalogFilter.trim()
    val fromIndex = state.cachedCatalogPackages
    if (fromIndex.isNotEmpty()) {
      fromIndex.filter { pkg ->
        q.isEmpty() ||
          pkg.name.contains(q, ignoreCase = true) ||
          pkg.description.contains(q, ignoreCase = true)
      }.take(60)
    } else {
      emptyList()
    }
  }

  val curatedList = remember(state.ecosystem) {
    AlpinePackageParser.curatedPackagesFor(state.ecosystem)
  }
  val bundlesList = remember(state.ecosystem) {
    AlpinePackageParser.quickBundlesFor(state.ecosystem)
  }

  val filteredCurated = remember(catalogFilter, curatedList) {
    val q = catalogFilter.trim()
    curatedList.filter { pkg ->
      q.isEmpty() ||
        pkg.name.contains(q, ignoreCase = true) ||
        pkg.summary.contains(q, ignoreCase = true) ||
        pkg.category.contains(q, ignoreCase = true)
    }
  }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 430.dp)
      .verticalScroll(rememberScrollState()),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      OutlinedTextField(
        value = packageInput,
        onValueChange = { packageInput = it },
        label = { Text("Paquete ${state.ecosystem.cliName} (ej. nano git)") },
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
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        modifier = Modifier.heightIn(min = 48.dp).testTag("apk_install_button"),
      ) {
        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text("Instalar")
      }
    }

    Text(
      text = "Perfiles rápidos (${state.ecosystem.cliName})",
      style = MaterialTheme.typography.titleSmall,
      fontWeight = FontWeight.SemiBold,
    )
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      bundlesList.forEach { bundle ->
          val pending = bundle.packages.filterNot { it in installedNames }
          val allInstalled = pending.isEmpty()
          Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(
              containerColor = if (allInstalled) {
                MaterialTheme.colorScheme.secondaryContainer
              } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
              },
            ),
            modifier = Modifier
              .width(196.dp)
              .testTag("apk_bundle_${bundle.id}"),
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Text(bundle.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
              Text(
                bundle.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
              )
              Text(
                bundle.packages.joinToString(" "),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              OutlinedButton(
                onClick = { onInstallPackage((if (pending.isNotEmpty()) pending else bundle.packages).joinToString(" ")) },
                enabled = !allInstalled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
              ) {
                Text(if (allInstalled) "Instalado ✓" else "Instalar (${pending.size})")
              }
            }
          }
        }
      }

    OutlinedTextField(
      value = catalogFilter,
      onValueChange = { catalogFilter = it },
      leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
      placeholder = {
        Text(
          if (state.cachedCatalogPackages.isNotEmpty()) {
            "Buscar en ${state.cachedCatalogPackages.size} paquetes del índice..."
          } else {
            "Buscar en catálogo recomendado..."
          },
        )
      },
      singleLine = true,
      modifier = Modifier.fillMaxWidth().testTag("apk_catalog_search_input"),
    )

    if (state.cachedCatalogPackages.isNotEmpty()) {
      Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = "Índice local sincronizado (${state.cachedCatalogPackages.size} paquetes ARM64). Mostrando los primeros ${catalogEntries.size} resultados.",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.padding(10.dp),
        )
      }

      catalogEntries.forEach { entry ->
        val installed = entry.name in installedNames
        CatalogItemRow(
          name = entry.name,
          versionOrCategory = entry.version,
          description = entry.description,
          installed = installed,
          onInstall = { onInstallPackage(entry.name) },
        )
      }
    } else {
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = "Ejecuta «${state.ecosystem.updateCommand()}» en la pestaña Repositorios para sincronizar e indexar todo el catálogo remoto.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(10.dp),
        )
      }

      val grouped = filteredCurated.groupBy { it.category }
      grouped.forEach { (category, list) ->
        Text(
          text = category,
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.primary,
        )
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          list.forEach { pkg ->
            val alreadyInstalled = pkg.name in installedNames
            OutlinedButton(
              onClick = { onInstallPackage(pkg.name) },
              enabled = !alreadyInstalled,
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
              modifier = Modifier.heightIn(min = 48.dp).testTag("apk_catalog_install_${pkg.name}"),
            ) {
              if (alreadyInstalled) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
              }
              Text("${pkg.name} · ${pkg.summary.substringBefore(' ')}")
            }
          }
        }
      }
    }
  }
}

@Composable
private fun CatalogItemRow(
  name: String,
  versionOrCategory: String,
  description: String,
  installed: Boolean,
  onInstall: () -> Unit,
) {
  Card(
    shape = RoundedCornerShape(10.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text("$name · $versionOrCategory", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        if (description.isNotEmpty()) {
          Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
          )
        }
      }
      OutlinedButton(
        onClick = onInstall,
        enabled = !installed,
        modifier = Modifier.heightIn(min = 48.dp).testTag("apk_catalog_install_$name"),
      ) {
        Text(if (installed) "Instalado" else "Instalar")
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReposPackagesTab(
  state: PackagesUiState,
  onRunUpdate: () -> Unit,
  onRunUpgrade: () -> Unit,
  onRunFix: () -> Unit,
  onCleanCache: () -> Unit,
  onToggleCommunityRepo: (Boolean) -> Unit,
  onToggleEdgeTestingRepo: (Boolean) -> Unit,
  onSelectMirror: (String) -> Unit,
  onSaveRepositoriesText: (String) -> Unit,
) {
  var reposDraft by remember(state.cartridge?.id, state.repositoriesText) {
    mutableStateOf(state.repositoriesText)
  }
  LaunchedEffect(state.repositoriesText) {
    if (reposDraft != state.repositoriesText) {
      reposDraft = state.repositoriesText
    }
  }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(max = 430.dp)
      .verticalScroll(rememberScrollState()),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(
      text = "Mantenimiento (${state.ecosystem.displayName})",
      style = MaterialTheme.typography.titleSmall,
      fontWeight = FontWeight.SemiBold,
    )
    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      OutlinedButton(
        onClick = onRunUpdate,
        modifier = Modifier.heightIn(min = 48.dp).testTag("apk_update_button"),
      ) {
        Text(state.ecosystem.updateCommand())
      }
      OutlinedButton(
        onClick = onRunUpgrade,
        modifier = Modifier.heightIn(min = 48.dp).testTag("apk_upgrade_button"),
      ) {
        Text(state.ecosystem.upgradeCommand())
      }
      OutlinedButton(
        onClick = onRunFix,
        modifier = Modifier.heightIn(min = 48.dp).testTag("apk_fix_button"),
      ) {
        Text(state.ecosystem.fixCommand())
      }
      OutlinedButton(
        onClick = onCleanCache,
        modifier = Modifier.heightIn(min = 48.dp).testTag("apk_clean_cache_button"),
      ) {
        Icon(Icons.Filled.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text("Limpiar caché")
      }
    }

    if (state.ecosystem == PackageEcosystem.APK || state.ecosystem == PackageEcosystem.NONE) {
      Text(
        text = "Canales y mirrors Alpine",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
      )
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilterChip(
          selected = state.communityRepoEnabled,
          onClick = { onToggleCommunityRepo(!state.communityRepoEnabled) },
          label = { Text(if (state.communityRepoEnabled) "community ✓" else "+ community") },
          modifier = Modifier.heightIn(min = 48.dp).testTag("apk_community_chip"),
        )
        FilterChip(
          selected = state.edgeTestingEnabled,
          onClick = { onToggleEdgeTestingRepo(!state.edgeTestingEnabled) },
          label = { Text(if (state.edgeTestingEnabled) "@testing ✓" else "+ @testing") },
          modifier = Modifier.heightIn(min = 48.dp).testTag("apk_testing_chip"),
        )
        AlpinePackageParser.mirrorPresets.forEach { preset ->
          FilterChip(
            selected = state.currentMirrorHost == preset.label,
            onClick = { onSelectMirror(preset.baseUrl) },
            label = { Text(preset.label) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("apk_mirror_${preset.id}"),
          )
        }
      }
    } else if (state.ecosystem == PackageEcosystem.PACMAN) {
      Text(
        text = "Mirrors Arch Linux ARM",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
      )
      Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        AlpinePackageParser.pacmanMirrorPresets.forEach { preset ->
          FilterChip(
            selected = state.currentMirrorHost == preset.label,
            onClick = { onSelectMirror(preset.baseUrl) },
            label = { Text(preset.label) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("pacman_mirror_${preset.id}"),
          )
        }
      }
    }

    val repoFileTitle = state.activeRepoFilePath.ifBlank {
      when (state.ecosystem) {
        PackageEcosystem.APK, PackageEcosystem.NONE -> "/etc/apk/repositories"
        PackageEcosystem.APT -> "/etc/apt/sources.list"
        PackageEcosystem.PACMAN -> "/etc/pacman.d/mirrorlist"
      }
    }
    OutlinedTextField(
      value = reposDraft,
      onValueChange = { reposDraft = it },
      label = { Text("Archivo $repoFileTitle (capa COW)") },
      minLines = 3,
      maxLines = 6,
      textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
      modifier = Modifier.fillMaxWidth().testTag("apk_repos_editor"),
    )
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.End,
    ) {
      Button(
        onClick = { onSaveRepositoriesText(reposDraft) },
        enabled = reposDraft != state.repositoriesText,
        modifier = Modifier.heightIn(min = 48.dp).testTag("save_repos_button"),
      ) {
        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Guardar repositorios")
      }
    }

    if (state.worldText.isNotBlank()) {
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text("/etc/apk/world (paquetes solicitados)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
          Text(
            text = state.worldText.trim(),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
          )
        }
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
