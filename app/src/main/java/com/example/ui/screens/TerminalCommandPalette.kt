package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.cartridge.CartridgeInfo
import com.example.cartridge.PackageEcosystem
import com.example.terminal.TerminalColorTheme
import com.example.ui.theme.JetBrainsMonoFontFamily

internal data class CartridgeCommandRecipe(
  val id: String,
  val category: String,
  val title: String,
  val command: String,
  val description: String,
)

internal fun buildCartridgeCommandRecipes(
  cartridge: CartridgeInfo?,
  ecosystem: PackageEcosystem,
): List<CartridgeCommandRecipe> {
  val pkgUpdate = ecosystem.updateCommand()
  val pkgSearch = when (ecosystem) {
    PackageEcosystem.APT -> "apt-cache search "
    PackageEcosystem.PACMAN -> "pacman -Ss "
    PackageEcosystem.APK, PackageEcosystem.NONE -> "apk search "
  }
  val pkgList = when (ecosystem) {
    PackageEcosystem.APT -> "dpkg -l | head -n 40"
    PackageEcosystem.PACMAN -> "pacman -Q | head -n 40"
    PackageEcosystem.APK, PackageEcosystem.NONE -> "apk info"
  }

  return listOf(
    CartridgeCommandRecipe(
      id = "sys_identity",
      category = "Sistema",
      title = "Identidad distro, kernel y usuario",
      command = "cat /etc/os-release 2>/dev/null; uname -a && id",
      description = "Muestra distribución, arquitectura aarch64 y fakeroot efectivo.",
    ),
    CartridgeCommandRecipe(
      id = "vfs_mounts",
      category = "VFS & COW",
      title = "Inspeccionar /proc/mounts sintético",
      command = "cat /proc/mounts && echo '---' && ls -la /",
      description = "Verifica los puntos de montaje virtuales inyectados por kexec_vfs.",
    ),
    CartridgeCommandRecipe(
      id = "vfs_env",
      category = "VFS & COW",
      title = "Variables de entorno y PATH",
      command = "env | sort",
      description = "Revisa SHELL, LANG, LD_LIBRARY_PATH y rutas activas del cartucho.",
    ),
    CartridgeCommandRecipe(
      id = "net_dns",
      category = "Red",
      title = "Comprobar DNS y resolv.conf",
      command = "cat /etc/resolv.conf && ping -c 2 dl-cdn.alpinelinux.org",
      description = "Prueba resolución DNS y conectividad saliente desde el cartucho.",
    ),
    CartridgeCommandRecipe(
      id = "pkg_list",
      category = ecosystem.cliName.uppercase(),
      title = "Listar paquetes instalados (${ecosystem.cliName})",
      command = pkgList,
      description = "Consulta la base de paquetes del cartucho ${cartridge?.name ?: "activo"}.",
    ),
    CartridgeCommandRecipe(
      id = "pkg_search",
      category = ecosystem.cliName.uppercase(),
      title = "Buscar paquete en repositorios",
      command = pkgSearch,
      description = "Inyecta el prefijo para completar el nombre del paquete.",
    ),
    CartridgeCommandRecipe(
      id = "pkg_update",
      category = ecosystem.cliName.uppercase(),
      title = "Actualizar índices (${ecosystem.cliName})",
      command = pkgUpdate,
      description = "Sincroniza índices de paquetes dentro de la capa COW.",
    ),
    CartridgeCommandRecipe(
      id = "proc_mem",
      category = "Sistema",
      title = "Memoria y procesos visibles",
      command = "head -n 8 /proc/meminfo && ps aux 2>/dev/null || ps",
      description = "Inspecciona memoria disponible y procesos en ejecución.",
    ),
  )
}

/**
 * Cartridge-aware Command Palette allowing users to search Linux/COW recipes and either
 * inject them at the prompt (without Enter) or execute them immediately.
 */
@Composable
internal fun TerminalCommandPaletteDialog(
  cartridge: CartridgeInfo?,
  ecosystem: PackageEcosystem,
  theme: TerminalColorTheme,
  onInjectCommand: (String) -> Unit,
  onRunCommand: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  var query by remember { mutableStateOf("") }
  val allRecipes = remember(cartridge?.id, ecosystem) {
    buildCartridgeCommandRecipes(cartridge, ecosystem)
  }
  val filtered = remember(allRecipes, query) {
    val q = query.trim().lowercase()
    if (q.isEmpty()) {
      allRecipes
    } else {
      allRecipes.filter {
        it.title.lowercase().contains(q) ||
          it.command.lowercase().contains(q) ||
          it.category.lowercase().contains(q)
      }
    }
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
  ) {
    Surface(
      shape = RoundedCornerShape(20.dp),
      color = theme.headerBg,
      border = BorderStroke(1.dp, theme.accent.copy(alpha = 0.4f)),
      tonalElevation = 10.dp,
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 20.dp)
        .widthIn(max = 600.dp)
        .testTag("terminal_command_palette_dialog"),
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "Paleta Contextual · ${cartridge?.name ?: "Kernelia"}",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              color = theme.defaultFg,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            Text(
              text = "${ecosystem.cliName.uppercase()} · Inyecta al prompt o ejecuta al instante",
              style = MaterialTheme.typography.labelSmall,
              color = theme.accent,
            )
          }
          TextButton(
            onClick = onDismiss,
            modifier = Modifier.heightIn(min = 48.dp).testTag("terminal_palette_close"),
          ) {
            Text("Cerrar", color = theme.defaultFg)
          }
        }

        OutlinedTextField(
          value = query,
          onValueChange = { query = it },
          singleLine = true,
          leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
          placeholder = { Text("Filtrar comando, VFS, red o paquete...") },
          modifier = Modifier
            .fillMaxWidth()
            .testTag("terminal_palette_search"),
        )

        LazyColumn(
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 360.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(filtered, key = { it.id }) { recipe ->
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = theme.bgBottom.copy(alpha = 0.85f),
              border = BorderStroke(1.dp, theme.borderUnfocused),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = recipe.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = theme.defaultFg,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                  )
                  Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = theme.accent.copy(alpha = 0.14f),
                  ) {
                    Text(
                      text = recipe.category,
                      style = MaterialTheme.typography.labelSmall,
                      color = theme.accent,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                  }
                }
                Text(
                  text = recipe.command,
                  style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                  color = theme.accent,
                )
                Text(
                  text = recipe.description,
                  style = MaterialTheme.typography.bodySmall,
                  color = theme.defaultFg.copy(alpha = 0.72f),
                )
                HorizontalDivider(color = theme.borderUnfocused.copy(alpha = 0.6f))
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.End,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  OutlinedButton(
                    onClick = { onInjectCommand(recipe.command) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                      .heightIn(min = 48.dp)
                      .testTag("palette_inject_${recipe.id}"),
                  ) {
                    Icon(
                      Icons.Filled.Edit,
                      contentDescription = null,
                      modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Inyectar", style = MaterialTheme.typography.labelSmall)
                  }
                  Spacer(Modifier.width(8.dp))
                  Button(
                    onClick = { onRunCommand(recipe.command) },
                    colors = ButtonDefaults.buttonColors(
                      containerColor = theme.accent,
                      contentColor = theme.cursorFg,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                      .heightIn(min = 48.dp)
                      .testTag("palette_run_${recipe.id}"),
                  ) {
                    Icon(
                      Icons.Filled.PlayArrow,
                      contentDescription = null,
                      modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Ejecutar", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
