package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.FilesUiState
import com.example.cartridge.CartridgeInfo
import com.example.cartridge.CowLayerOrigin
import com.example.cartridge.VirtualFileEntry
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun FilesScreen(
  activeCartridge: CartridgeInfo?,
  filesState: FilesUiState,
  onNavigateDir: (String) -> Unit,
  onOpenEntry: (VirtualFileEntry) -> Unit,
  onRunElf: (VirtualFileEntry) -> Unit,
  onRunScriptPath: (String) -> Unit,
  onCloseFile: () -> Unit,
  onSaveFile: (String) -> Unit,
  onCreateEntry: (String, Boolean) -> Unit,
  onDeleteEntry: (VirtualFileEntry) -> Unit,
  onImportUri: (Uri) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  var showCreateDialog by remember { mutableStateOf(false) }
  var newEntryName by remember { mutableStateOf("") }
  var isNewDir by remember { mutableStateOf(false) }
  var filterQuery by remember(filesState.currentDir) { mutableStateOf("") }

  val importLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument()
  ) { uri ->
    if (uri != null) onImportUri(uri)
  }

  val filteredEntries = remember(filesState.entries, filterQuery) {
    val q = filterQuery.trim()
    if (q.isEmpty()) filesState.entries
    else filesState.entries.filter { it.name.contains(q, ignoreCase = true) }
  }

  Box(modifier = modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize()) {
      // Path Header
      Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          if (filesState.currentDir != "/") {
            IconButton(
              onClick = {
                val parent = filesState.currentDir.trimEnd('/').substringBeforeLast('/', "")
                  .ifEmpty { "/" }
                onNavigateDir(parent)
              },
              modifier = Modifier.testTag("files_up_button"),
            ) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Subir directorio")
            }
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = activeCartridge?.name ?: "Sin cartucho",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = filesState.currentDir,
              style = MaterialTheme.typography.titleMedium,
            )
          }
          IconButton(
            onClick = { importLauncher.launch(arrayOf("*/*")) },
            modifier = Modifier.testTag("files_import_button"),
          ) {
            Icon(
              Icons.Filled.UploadFile,
              contentDescription = "Importar archivo del dispositivo",
              tint = MaterialTheme.colorScheme.secondary,
            )
          }
        }
      }

      // Quick virtual paths + search filter
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp)
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        listOf("/", "/root", "/etc", "/etc/apk", "/tmp", "/usr/bin").forEach { quickPath ->
          FilterChip(
            selected = filesState.currentDir == quickPath,
            onClick = { onNavigateDir(quickPath) },
            label = { Text(quickPath, style = MaterialTheme.typography.labelSmall) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("files_quick_path_$quickPath"),
          )
        }
      }

      if (filesState.entries.size >= 8 || filterQuery.isNotEmpty()) {
        OutlinedTextField(
          value = filterQuery,
          onValueChange = { filterQuery = it },
          placeholder = { Text("Filtrar en ${filesState.currentDir}...") },
          leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
          trailingIcon = {
            if (filterQuery.isNotEmpty()) {
              IconButton(onClick = { filterQuery = "" }) {
                Icon(Icons.Filled.Close, contentDescription = "Limpiar filtro")
              }
            }
          },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("files_filter_input"),
        )
      }

      if (filesState.statusMessage != null) {
        Text(
          text = filesState.statusMessage,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.tertiary,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
      }

      if (filteredEntries.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          Text(
            text = if (filterQuery.isNotEmpty()) "Sin coincidencias para \"$filterQuery\"" else "Directorio vacío (capa COW)",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      } else {
        LazyColumn(
          modifier = Modifier.fillMaxSize().testTag("files_list"),
          contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(filteredEntries, key = { it.virtualPath }) { entry ->
            FileEntryRow(
              entry = entry,
              onClick = { onOpenEntry(entry) },
              onRunElf = { onRunElf(entry) },
              onDelete = { onDeleteEntry(entry) },
            )
          }
        }
      }
    }

    FloatingActionButton(
      onClick = { showCreateDialog = true },
      containerColor = MaterialTheme.colorScheme.primary,
      contentColor = MaterialTheme.colorScheme.onPrimary,
      modifier = Modifier
        .align(Alignment.BottomEnd)
        .padding(16.dp)
        .testTag("files_create_fab"),
    ) {
      Icon(Icons.Filled.Add, contentDescription = "Crear archivo o carpeta")
    }
  }

  if (showCreateDialog) {
    AlertDialog(
      onDismissRequest = { showCreateDialog = false },
      title = { Text("Nuevo elemento en ${filesState.currentDir}") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
              selected = !isNewDir,
              onClick = { isNewDir = false },
              shape = SegmentedButtonDefaults.itemShape(0, 2),
            ) { Text("Archivo") }
            SegmentedButton(
              selected = isNewDir,
              onClick = { isNewDir = true },
              shape = SegmentedButtonDefaults.itemShape(1, 2),
            ) { Text("Carpeta") }
          }
          OutlinedTextField(
            value = newEntryName,
            onValueChange = { newEntryName = it },
            label = { Text("Nombre") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("new_file_name_input"),
          )
        }
      },
      confirmButton = {
        Button(
          onClick = {
            onCreateEntry(newEntryName, isNewDir)
            newEntryName = ""
            showCreateDialog = false
          },
          modifier = Modifier.testTag("confirm_create_file_button"),
        ) { Text("Crear") }
      },
      dismissButton = {
        TextButton(onClick = { showCreateDialog = false }) { Text("Cancelar") }
      },
    )
  }

  val openFile = filesState.openFile
  if (openFile != null) {
    var editedText by remember(openFile.virtualPath) { mutableStateOf(openFile.content) }
    AlertDialog(
      onDismissRequest = onCloseFile,
      title = {
        Column {
          Text(openFile.virtualPath, style = MaterialTheme.typography.titleMedium)
          Text(
            text = "Origen: ${openFile.origin.badge} · Editar hace copy-up si es clon",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
          )
        }
      },
      text = {
        OutlinedTextField(
          value = editedText,
          onValueChange = { editedText = it },
          textStyle = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 13.sp),
          modifier = Modifier.fillMaxWidth().height(260.dp).testTag("file_editor_input"),
        )
      },
      confirmButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          val runnable = editedText.startsWith("#!") ||
            openFile.virtualPath.endsWith(".sh") ||
            openFile.virtualPath.endsWith(".py")
          if (runnable) {
            TextButton(
              onClick = {
                onSaveFile(editedText)
                onRunScriptPath(openFile.virtualPath)
              },
              modifier = Modifier.testTag("run_open_script_button"),
            ) {
              Icon(Icons.Filled.PlayArrow, contentDescription = null)
              Spacer(Modifier.width(4.dp))
              Text("Ejecutar")
            }
          }
          Button(
            onClick = { onSaveFile(editedText) },
            modifier = Modifier.testTag("save_file_button"),
          ) { Text("Guardar") }
        }
      },
      dismissButton = {
        TextButton(onClick = onCloseFile) { Text("Cerrar") }
      },
    )
  }
}

@Composable
private fun FileEntryRow(
  entry: VirtualFileEntry,
  onClick: () -> Unit,
  onRunElf: () -> Unit,
  onDelete: () -> Unit,
) {
  Card(
    onClick = onClick,
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().testTag("file_row_${entry.name}"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.Description,
        contentDescription = null,
        tint = if (entry.isDirectory) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(entry.name, style = MaterialTheme.typography.bodyLarge)
        Text(
          text = when {
            entry.isDirectory -> "Directorio"
            entry.isExecutableElf -> "ELF64 aarch64 · ${entry.sizeBytes} bytes"
            entry.isExecutableScript -> "Script #! · ${entry.sizeBytes} bytes"
            else -> "${entry.sizeBytes} bytes"
          },
          style = MaterialTheme.typography.bodySmall,
          color = if (entry.isExecutableElf || entry.isExecutableScript) {
            MaterialTheme.colorScheme.primary
          } else {
            MaterialTheme.colorScheme.onSurfaceVariant
          },
        )
      }
      if (entry.isExecutableElf || entry.isExecutableScript) {
        IconButton(
          onClick = onRunElf,
          modifier = Modifier.testTag("run_elf_${entry.name}"),
        ) {
          Icon(
            Icons.Filled.PlayArrow,
            contentDescription = "Ejecutar ${entry.name}",
            tint = MaterialTheme.colorScheme.primary,
          )
        }
      }
      Surface(
        color = when (entry.origin) {
          CowLayerOrigin.LOWER -> MaterialTheme.colorScheme.secondaryContainer
          CowLayerOrigin.UPPER -> MaterialTheme.colorScheme.primaryContainer
          CowLayerOrigin.COPY_UP -> MaterialTheme.colorScheme.tertiaryContainer
        },
        shape = RoundedCornerShape(6.dp),
      ) {
        Text(
          text = entry.origin.badge,
          style = MaterialTheme.typography.labelSmall,
          color = when (entry.origin) {
            CowLayerOrigin.LOWER -> MaterialTheme.colorScheme.onSecondaryContainer
            CowLayerOrigin.UPPER -> MaterialTheme.colorScheme.onPrimaryContainer
            CowLayerOrigin.COPY_UP -> MaterialTheme.colorScheme.onTertiaryContainer
          },
          modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
      }
      IconButton(
        onClick = onDelete,
        modifier = Modifier.testTag("delete_file_${entry.name}"),
      ) {
        Icon(
          Icons.Filled.DeleteOutline,
          contentDescription = "Eliminar ${entry.name}",
          tint = MaterialTheme.colorScheme.error,
        )
      }
    }
  }
}
