package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material.icons.filled.UploadFile
import com.example.R
import com.example.cartridge.AlpineInstallProgress
import com.example.cartridge.CartridgeInfo

@Composable
fun CartridgesScreen(
  cartridges: List<CartridgeInfo>,
  activeCartridgeId: String,
  isAlpineInstalled: Boolean,
  alpineVersion: String?,
  isInstallingAlpine: Boolean,
  alpineInstallProgress: AlpineInstallProgress?,
  alpineInstallError: String?,
  onInstallAlpine: (String?) -> Unit,
  onSelectCartridge: (CartridgeInfo) -> Unit,
  onOpenTerminal: (CartridgeInfo) -> Unit,
  onOpenFiles: (CartridgeInfo) -> Unit,
  onOpenPackages: (CartridgeInfo) -> Unit,
  onInspectCowChanges: (CartridgeInfo) -> Unit,
  onCloneBase: (String, CartridgeInfo?) -> Unit,
  onResetClone: (CartridgeInfo) -> Unit,
  onDeleteClone: (CartridgeInfo) -> Unit,
  modifier: Modifier = Modifier,
  cartridgeStatusMessage: String? = null,
  onInstallCustomRootfsClone: (String, String) -> Unit = { _, url -> onInstallAlpine(url) },
  onExportCartridge: (CartridgeInfo, Uri) -> Unit = { _, _ -> },
  onImportCartridgeArchive: (String, Uri) -> Unit = { _, _ -> },
) {
  var showCloneDialog by remember { mutableStateOf(false) }
  var cloneName by remember { mutableStateOf("pruebas") }
  var cloneSource by remember { mutableStateOf<CartridgeInfo?>(null) }
  var showCustomUrlDialog by remember { mutableStateOf(false) }
  var customInstallAsDistroClone by remember { mutableStateOf(false) }
  var customCloneName by remember { mutableStateOf("mi-distro") }
  var pendingExportTarget by remember { mutableStateOf<CartridgeInfo?>(null) }
  var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
  var importCloneName by remember { mutableStateOf("respaldo") }
  var customUrl by remember {
    mutableStateOf("https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/aarch64/alpine-minirootfs-3.21.3-aarch64.tar.gz")
  }

  val exportLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/gzip")
  ) { uri ->
    val target = pendingExportTarget
    pendingExportTarget = null
    if (uri != null && target != null) {
      onExportCartridge(target, uri)
    }
  }

  val importLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri ->
    if (uri != null) {
      importCloneName = "respaldo-${cartridges.size}"
      pendingImportUri = uri
    }
  }

  Box(modifier = modifier.fillMaxSize()) {
    LazyColumn(
      modifier = Modifier.fillMaxSize().testTag("cartridges_list"),
      contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      item {
        HeroCartridgeBanner(
          activeCartridge = cartridges.firstOrNull { it.id == activeCartridgeId },
          totalCount = cartridges.size,
        )
      }

      item {
        AlpineRootfsCard(
          isInstalled = isAlpineInstalled,
          version = alpineVersion,
          isInstalling = isInstallingAlpine,
          progress = alpineInstallProgress,
          errorMessage = alpineInstallError,
          onInstallOfficial = { onInstallAlpine(null) },
          onOpenCustomUrl = { showCustomUrlDialog = true },
        )
      }

      item {
        Row(
          modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Cartuchos e instancias COW",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
          )
          OutlinedButton(
            onClick = {
              importLauncher.launch(
                arrayOf("application/gzip", "application/x-gzip", "application/x-xz", "application/x-tar", "*/*")
              )
            },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier.heightIn(min = 48.dp).testTag("import_cartridge_button"),
          ) {
            Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Importar rootfs", style = MaterialTheme.typography.labelSmall)
          }
        }
      }

      if (!cartridgeStatusMessage.isNullOrBlank()) {
        item {
          Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().testTag("cartridge_status_banner"),
          ) {
            Text(
              text = cartridgeStatusMessage,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.padding(12.dp),
            )
          }
        }
      }

      items(cartridges, key = { it.id }) { item ->
        CartridgeCard(
          cartridge = item,
          isActive = item.id == activeCartridgeId,
          onSelect = { onSelectCartridge(item) },
          onOpenTerminal = { onOpenTerminal(item) },
          onOpenFiles = { onOpenFiles(item) },
          onOpenPackages = { onOpenPackages(item) },
          onInspectCowChanges = { onInspectCowChanges(item) },
          onExport = {
            pendingExportTarget = item
            exportLauncher.launch("kernelia-${item.id}.tar.gz")
          },
          onReset = { onResetClone(item) },
          onDelete = { onDeleteClone(item) },
        )
      }
    }

    ExtendedFloatingActionButton(
      onClick = { showCloneDialog = true },
      icon = { Icon(Icons.Filled.Add, contentDescription = null) },
      text = { Text(stringResource(R.string.action_clone)) },
      containerColor = MaterialTheme.colorScheme.primary,
      contentColor = MaterialTheme.colorScheme.onPrimary,
      modifier = Modifier
        .align(Alignment.BottomEnd)
        .padding(16.dp)
        .testTag("clone_cartridge_fab"),
    )
  }

  if (showCloneDialog) {
    AlertDialog(
      onDismissRequest = { showCloneDialog = false },
      title = { Text("Clonar cartucho (COW)") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            "Crea una instancia aislada usando el cartucho base o duplicando la capa upper de un clon existente.",
            style = MaterialTheme.typography.bodyMedium,
          )
          if (cartridges.size > 1) {
            Text(
              text = "Origen del clon:",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.secondary,
            )
            androidx.compose.foundation.lazy.LazyRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              items(cartridges, key = { it.id }) { candidate ->
                val selected = (cloneSource?.id ?: cartridges.firstOrNull()?.id) == candidate.id
                FilterChip(
                  selected = selected,
                  onClick = { cloneSource = if (candidate.isBase) null else candidate },
                  label = { Text(candidate.name, style = MaterialTheme.typography.labelSmall) },
                )
              }
            }
          }
          OutlinedTextField(
            value = cloneName,
            onValueChange = { cloneName = it },
            label = { Text("Nombre de la instancia") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("clone_name_input"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            onCloneBase(cloneName, cloneSource)
            showCloneDialog = false
          },
          modifier = Modifier.testTag("confirm_clone_button"),
        ) {
          Text("Crear clon")
        }
      },
      dismissButton = {
        TextButton(onClick = { showCloneDialog = false }) {
          Text("Cancelar")
        }
      },
    )
  }

  if (showCustomUrlDialog) {
    AlertDialog(
      onDismissRequest = { showCustomUrlDialog = false },
      title = { Text("Instalar rootfs (.tar.gz / .tar.xz)") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            "Introduce un enlace directo a un minirootfs ARM64 (.tar.gz, .tar.xz o .tar) para la base o una distro aislada.",
            style = MaterialTheme.typography.bodySmall,
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            FilterChip(
              selected = customInstallAsDistroClone,
              onClick = { customInstallAsDistroClone = true },
              label = { Text("Nuevo distro-cow", style = MaterialTheme.typography.labelSmall) },
              modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("custom_url_mode_distro"),
            )
            FilterChip(
              selected = !customInstallAsDistroClone,
              onClick = { customInstallAsDistroClone = false },
              label = { Text("Base 0.1.0", style = MaterialTheme.typography.labelSmall) },
              modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("custom_url_mode_base"),
            )
          }
          if (customInstallAsDistroClone) {
            OutlinedTextField(
              value = customCloneName,
              onValueChange = { customCloneName = it },
              label = { Text("Nombre del cartucho aislado") },
              singleLine = true,
              modifier = Modifier.fillMaxWidth().testTag("custom_distro_name_input"),
            )
          }
          OutlinedTextField(
            value = customUrl,
            onValueChange = { nextUrl ->
              customUrl = nextUrl
              val lower = nextUrl.lowercase()
              if (lower.endsWith(".tar.xz") ||
                lower.contains("debian") ||
                lower.contains("ubuntu") ||
                lower.contains("arch") ||
                lower.contains("fedora")
              ) {
                customInstallAsDistroClone = true
                if (customCloneName == "mi-distro") {
                  customCloneName = when {
                    lower.contains("debian") -> "debian"
                    lower.contains("ubuntu") -> "ubuntu"
                    lower.contains("arch") -> "archarm"
                    lower.contains("fedora") -> "fedora"
                    else -> customCloneName
                  }
                }
              }
            },
            label = { Text("URL del archivo (.tar.gz / .tar.xz)") },
            singleLine = false,
            modifier = Modifier.fillMaxWidth().testTag("custom_rootfs_url_input"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            if (customInstallAsDistroClone) {
              onInstallCustomRootfsClone(customCloneName.ifBlank { "mi-distro" }, customUrl)
            } else {
              onInstallAlpine(customUrl)
            }
            showCustomUrlDialog = false
          },
          modifier = Modifier.testTag("confirm_custom_rootfs_button"),
        ) {
          Text("Descargar e instalar")
        }
      },
      dismissButton = {
        TextButton(onClick = { showCustomUrlDialog = false }) {
          Text("Cancelar")
        }
      },
    )
  }

  if (pendingImportUri != null) {
    AlertDialog(
      onDismissRequest = { pendingImportUri = null },
      title = { Text("Importar rootfs o respaldo (.tar.gz / .tar.xz)") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(
            "Si es una distro completa (Debian, Ubuntu, Arch, Alpine) se aislará como cartucho distro-cow independiente; si es un respaldo de clon se cargará en upper.",
            style = MaterialTheme.typography.bodySmall,
          )
          OutlinedTextField(
            value = importCloneName,
            onValueChange = { importCloneName = it },
            label = { Text("Nombre del clon importado") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("import_cartridge_name_input"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            val uri = pendingImportUri
            pendingImportUri = null
            if (uri != null) {
              onImportCartridgeArchive(importCloneName, uri)
            }
          },
          modifier = Modifier.testTag("confirm_import_cartridge_button"),
        ) {
          Text("Importar clon")
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingImportUri = null }) {
          Text("Cancelar")
        }
      },
    )
  }
}

@Composable
private fun AlpineRootfsCard(
  isInstalled: Boolean,
  version: String?,
  isInstalling: Boolean,
  progress: AlpineInstallProgress?,
  errorMessage: String?,
  onInstallOfficial: () -> Unit,
  onOpenCustomUrl: () -> Unit,
) {
  Card(
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().testTag("alpine_rootfs_card"),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.weight(1f),
        ) {
          Icon(
            imageVector = if (isInstalled) Icons.Filled.CheckCircle else Icons.Filled.CloudDownload,
            contentDescription = null,
            tint = if (isInstalled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
          )
          Column {
            Text(
              text = "Distribución Linux ARM64",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              text = if (isInstalled) {
                "Alpine ${version ?: "3.21"} instalado en base-0.1.0"
              } else {
                "Alpine Linux minirootfs (busybox + musl + apk)"
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        Surface(
          color = if (isInstalled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
          shape = RoundedCornerShape(8.dp),
        ) {
          Text(
            text = if (isInstalled) "LISTO" else "AARCH64",
            style = MaterialTheme.typography.labelSmall,
            color = if (isInstalled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }

      if (isInstalling && progress != null) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          val fraction = if (progress.totalBytes > 0L) {
            (progress.bytesDownloaded.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, 1f)
          } else {
            null
          }
          if (fraction != null) {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
          } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
          }
          Text(
            text = if (progress.totalBytes > 0L) {
              "${progress.detail} (${progress.bytesDownloaded / 1024} / ${progress.totalBytes / 1024} KB)"
            } else {
              progress.detail
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
          )
        }
      }

      if (errorMessage != null) {
        Text(
          text = errorMessage,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Button(
          onClick = onInstallOfficial,
          enabled = !isInstalling,
          modifier = Modifier.weight(1f).testTag("install_alpine_button"),
        ) {
          Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(if (isInstalled) "Actualizar Alpine" else "Instalar Alpine ARM64")
        }
        OutlinedButton(
          onClick = onOpenCustomUrl,
          enabled = !isInstalling,
          modifier = Modifier.testTag("custom_rootfs_url_button"),
        ) {
          Text("URL")
        }
      }
    }
  }
}

@Composable
private fun HeroCartridgeBanner(
  activeCartridge: CartridgeInfo?,
  totalCount: Int,
) {
  Card(
    shape = RoundedCornerShape(20.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Box(modifier = Modifier.fillMaxWidth().height(168.dp)) {
      Image(
        painter = painterResource(id = R.drawable.img_kernelia_banner_1796749451648),
        contentDescription = stringResource(R.string.banner_desc),
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)),
      )
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(
            Brush.verticalGradient(
              colors = listOf(
                Color(0x660B1018),
                Color(0xEE0B1018),
              )
            )
          )
      )
      Column(
        modifier = Modifier.fillMaxSize().padding(18.dp),
        verticalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(999.dp),
          ) {
            Text(
              text = "MOTOR CERO CAPAS · KFS",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
          }
          Text(
            text = "$totalCount cartuchos",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.secondary,
          )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = "Kernelia Linux Nativo",
            style = MaterialTheme.typography.headlineMedium,
            color = Color.White,
          )
          Text(
            text = activeCartridge?.let {
              "Cartucho activo: ${it.name} (${it.mode})"
            } ?: "Sin cartucho seleccionado",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFCBD5E1),
          )
        }
      }
    }
  }
}

@Composable
private fun CartridgeCard(
  cartridge: CartridgeInfo,
  isActive: Boolean,
  onSelect: () -> Unit,
  onOpenTerminal: () -> Unit,
  onOpenFiles: () -> Unit,
  onOpenPackages: () -> Unit,
  onInspectCowChanges: () -> Unit,
  onExport: () -> Unit,
  onReset: () -> Unit,
  onDelete: () -> Unit,
) {
  Card(
    onClick = onSelect,
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(
      containerColor = if (isActive) {
        MaterialTheme.colorScheme.surfaceContainerHigh
      } else {
        MaterialTheme.colorScheme.surfaceContainer
      }
    ),
    border = BorderStroke(
      width = if (isActive) 1.5.dp else 1.dp,
      color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
    ),
    modifier = Modifier.fillMaxWidth().testTag("cartridge_card_${cartridge.id}"),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.weight(1f),
        ) {
          Icon(
            imageVector = Icons.Filled.Layers,
            contentDescription = null,
            tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
          )
          Column {
            Text(
              text = cartridge.name,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
            )
            Text(
              text = cartridge.distroSummary.takeIf { it.isNotBlank() }?.let {
                "$it · ${cartridge.id}"
              } ?: "${cartridge.id} · ${cartridge.mode}",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          IconButton(
            onClick = onExport,
            modifier = Modifier.testTag("export_cartridge_${cartridge.id}"),
          ) {
            Icon(
              Icons.Filled.Download,
              contentDescription = "Exportar ${cartridge.name} a .tar.gz",
              tint = MaterialTheme.colorScheme.secondary,
            )
          }
          val isDistroCow = cartridge.mode == "distro-cow"
          Surface(
            color = when {
              cartridge.isBase -> MaterialTheme.colorScheme.secondaryContainer
              isDistroCow -> MaterialTheme.colorScheme.tertiaryContainer
              else -> MaterialTheme.colorScheme.primaryContainer
            },
            shape = RoundedCornerShape(8.dp),
          ) {
            Text(
              text = when {
                cartridge.isBase -> "BASE"
                isDistroCow -> "DISTRO AISLADA"
                else -> "CLON COW"
              },
              style = MaterialTheme.typography.labelSmall,
              color = when {
                cartridge.isBase -> MaterialTheme.colorScheme.onSecondaryContainer
                isDistroCow -> MaterialTheme.colorScheme.onTertiaryContainer
                else -> MaterialTheme.colorScheme.onPrimaryContainer
              },
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }
      }

      if (!cartridge.isBase) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = if (cartridge.mode == "distro-cow") {
              "Base independiente (${cartridge.baseId}) · upper: ${cartridge.upperChangesCount} cambios · ${cartridge.whiteoutsCount} .wh.*"
            } else {
              "Capa upper: ${cartridge.upperChangesCount} cambios · ${cartridge.whiteoutsCount} .wh.*"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
          )
          TextButton(
            onClick = onInspectCowChanges,
            modifier = Modifier.testTag("inspect_cow_${cartridge.id}"),
          ) {
            Text("Ver cambios COW", style = MaterialTheme.typography.labelMedium)
          }
        }
      } else {
        Text(
          text = "Raíz compartida de solo lectura para clones instantáneos (rootfs base-0.1.0).",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Button(
          onClick = onOpenTerminal,
          modifier = Modifier.weight(1f).testTag("open_terminal_${cartridge.id}"),
        ) {
          Icon(Icons.Filled.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text("Terminal")
        }

        FilledTonalButton(
          onClick = onOpenFiles,
          modifier = Modifier.weight(1f).testTag("open_files_${cartridge.id}"),
        ) {
          Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text("Archivos")
        }

        IconButton(
          onClick = onOpenPackages,
          modifier = Modifier.testTag("open_packages_${cartridge.id}"),
        ) {
          Icon(
            Icons.Filled.Inventory2,
            contentDescription = "Paquetes apk de ${cartridge.name}",
            tint = MaterialTheme.colorScheme.secondary,
          )
        }

        if (!cartridge.isBase) {
          IconButton(
            onClick = onReset,
            modifier = Modifier.testTag("reset_clone_${cartridge.id}"),
          ) {
            Icon(
              Icons.Filled.Refresh,
              contentDescription = "Reiniciar capa upper",
              tint = MaterialTheme.colorScheme.tertiary,
            )
          }
          IconButton(
            onClick = onDelete,
            modifier = Modifier.testTag("delete_clone_${cartridge.id}"),
          ) {
            Icon(
              Icons.Filled.DeleteOutline,
              contentDescription = "Eliminar clon",
              tint = MaterialTheme.colorScheme.error,
            )
          }
        }
      }
    }
  }
}
