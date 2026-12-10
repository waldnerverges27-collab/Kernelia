package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.cartridge.CartridgeInfo
import com.example.cartridge.PackageEcosystem
import com.example.display.DisplayConnectionStatus
import com.example.display.DisplayUiState
import com.example.display.RfbKeySyms
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.roundToInt

/**
 * Fase 8 — Native RFB 3.8 (VNC / Xvnc / Wayvnc) graphical display viewer and
 * ecosystem-aware X11 desktop bootstrapper for Kernelia cartridges.
 */
@Composable
fun DisplayScreen(
  activeCartridge: CartridgeInfo?,
  displayState: DisplayUiState,
  framebufferPixels: IntArray,
  onConnect: (host: String, port: Int, password: String) -> Unit,
  onDisconnect: () -> Unit,
  onRefreshReadiness: () -> Unit,
  onInstallDesktopPackages: (title: String, command: String, ecosystem: PackageEcosystem) -> Unit,
  onLaunchXvncAndConnect: () -> Unit,
  onToggleRightClick: () -> Unit,
  onPointerEvent: (buttonMask: Int, x: Int, y: Int) -> Unit,
  onKeySym: (keySym: Int, ctrlModified: Boolean) -> Unit,
  onSendText: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var hostInput by remember(displayState.host) { mutableStateOf(displayState.host) }
  var portInput by remember(displayState.port) { mutableStateOf(displayState.port.toString()) }
  var passwordInput by remember { mutableStateOf(displayState.password) }
  val keyboardFocus = remember { FocusRequester() }
  val softwareKeyboard = LocalSoftwareKeyboardController.current
  var imeBridgeValue by remember {
    mutableStateOf(
      TextFieldValue(
        text = TERMINAL_INPUT_SENTINEL,
        selection = TextRange(TERMINAL_INPUT_SENTINEL.length),
      )
    )
  }
  var lastComposedTail by remember { mutableStateOf("") }

  Column(
    modifier = modifier
      .fillMaxSize()
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    // Top Status & Action Header
    Card(
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
      border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
      modifier = Modifier.fillMaxWidth().testTag("display_status_card"),
    ) {
      Column(
        modifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Filled.DesktopWindows,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "Display Gráfico · ${activeCartridge?.id ?: "kernelia"}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              val statusLine = when (displayState.status) {
                DisplayConnectionStatus.CONNECTED ->
                  "Conectado ${displayState.width}×${displayState.height} · ${(displayState.bytesReceived / 1024)} KB"
                DisplayConnectionStatus.CONNECTING ->
                  displayState.statusNote ?: "Conectando..."
                DisplayConnectionStatus.ERROR ->
                  displayState.errorMessage ?: "Error de conexión"
                DisplayConnectionStatus.DISCONNECTED ->
                  displayState.statusNote ?: "Listo para RFB / Xvnc (:1)"
              }
              Text(
                text = statusLine,
                style = MaterialTheme.typography.labelSmall,
                color = when (displayState.status) {
                  DisplayConnectionStatus.CONNECTED -> MaterialTheme.colorScheme.primary
                  DisplayConnectionStatus.ERROR -> MaterialTheme.colorScheme.error
                  else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }

          OutlinedButton(
            onClick = onRefreshReadiness,
            modifier = Modifier.heightIn(min = 48.dp).testTag("display_refresh_button"),
          ) {
            Icon(Icons.Filled.Refresh, contentDescription = "Detectar binarios", modifier = Modifier.size(16.dp))
          }
        }

        // Hidden BasicTextField bridge for typing directly into Linux X11 apps
        BasicTextField(
          value = imeBridgeValue,
          onValueChange = { next ->
            val edit = computeTerminalBufferEdit(lastComposedTail, next)
            imeBridgeValue = edit.nextFieldValue
            lastComposedTail = edit.nextSentTail
            edit.emittedChunks.forEach { chunk ->
              val bsCount = chunk.count { it == '\u007F' }
              repeat(bsCount) {
                onKeySym(RfbKeySyms.XK_BACKSPACE, false)
              }
              val textPart = chunk.replace("\u007F", "")
              if (textPart.isNotEmpty()) {
                onSendText(textPart)
              }
            }
          },
          modifier = Modifier
            .size(1.dp)
            .alpha(0.01f)
            .focusRequester(keyboardFocus)
            .testTag("display_keyboard_bridge"),
        )
      }
    }

    if (displayState.status == DisplayConnectionStatus.CONNECTED &&
      displayState.width > 0 &&
      displayState.height > 0
    ) {
      // Live Framebuffer Controls Strip
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FilterChip(
          selected = displayState.rightClickArmed,
          onClick = onToggleRightClick,
          leadingIcon = { Icon(Icons.Filled.Mouse, contentDescription = null, modifier = Modifier.size(16.dp)) },
          label = { Text("Click Der") },
          modifier = Modifier.heightIn(min = 48.dp).testTag("display_right_click_toggle"),
        )
        AssistChip(
          onClick = {
            runCatching { keyboardFocus.requestFocus() }
            softwareKeyboard?.show()
          },
          leadingIcon = { Icon(Icons.Filled.Keyboard, contentDescription = null, modifier = Modifier.size(16.dp)) },
          label = { Text("Teclado") },
          modifier = Modifier.heightIn(min = 48.dp).testTag("display_keyboard_toggle"),
        )
        AssistChip(
          onClick = { onKeySym(RfbKeySyms.XK_ESCAPE, false) },
          label = { Text("ESC") },
          modifier = Modifier.heightIn(min = 48.dp),
        )
        AssistChip(
          onClick = { onKeySym(RfbKeySyms.XK_TAB, false) },
          label = { Text("TAB") },
          modifier = Modifier.heightIn(min = 48.dp),
        )
        AssistChip(
          onClick = { onKeySym('c'.code, true) },
          label = { Text("Ctrl+C") },
          modifier = Modifier.heightIn(min = 48.dp),
        )
        AssistChip(
          onClick = { onKeySym(RfbKeySyms.XK_UP, false) },
          label = { Text("↑") },
          modifier = Modifier.heightIn(min = 48.dp),
        )
        AssistChip(
          onClick = { onKeySym(RfbKeySyms.XK_DOWN, false) },
          label = { Text("↓") },
          modifier = Modifier.heightIn(min = 48.dp),
        )
        AssistChip(
          onClick = { onKeySym(RfbKeySyms.XK_RETURN, false) },
          label = { Text("Enter") },
          modifier = Modifier.heightIn(min = 48.dp),
        )
        FilledTonalButton(
          onClick = onDisconnect,
          modifier = Modifier.heightIn(min = 48.dp).testTag("display_disconnect_button"),
        ) {
          Icon(Icons.Filled.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
          Text("Salir")
        }
      }

      // Live X11/VNC Framebuffer Canvas
      DisplayFramebufferViewport(
        width = displayState.width,
        height = displayState.height,
        revision = displayState.framebufferRevision,
        pixels = framebufferPixels,
        onPointerEvent = onPointerEvent,
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .testTag("display_framebuffer_canvas"),
      )
    } else {
      // Readiness + RFB Connection Setup Panel
      Column(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        val readiness = displayState.readiness
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
          modifier = Modifier.fillMaxWidth().testTag("display_readiness_card"),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = "Entorno gráfico en el cartucho",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )
            DisplayReadinessRow(label = "Servidor VNC/X11 (Xvnc)", path = readiness.vncServerPath)
            DisplayReadinessRow(label = "Gestor de ventanas (WM)", path = readiness.windowManagerPath)
            DisplayReadinessRow(label = "Terminal X11 (xterm)", path = readiness.xtermPath)

            Text(
              text = "Paquetes (${readiness.plan.ecosystem.cliName}): ${readiness.plan.packagesLabel}",
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedButton(
                onClick = {
                  onInstallDesktopPackages(
                    readiness.plan.installTitle,
                    readiness.plan.installCommand,
                    readiness.plan.ecosystem,
                  )
                },
                modifier = Modifier
                  .weight(1f)
                  .heightIn(min = 48.dp)
                  .testTag("display_bootstrap_install_button"),
              ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Instalar escritorio")
              }

              Button(
                onClick = onLaunchXvncAndConnect,
                enabled = displayState.status != DisplayConnectionStatus.CONNECTING,
                modifier = Modifier
                  .weight(1f)
                  .heightIn(min = 48.dp)
                  .testTag("display_launch_xvnc_button"),
              ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Arrancar :1")
              }
            }
          }
        }

        // Direct RFB / VNC Connection Form
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Text(
              text = "Conexión directa RFB / VNC (3.8)",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedTextField(
                value = hostInput,
                onValueChange = { hostInput = it },
                label = { Text("Host") },
                singleLine = true,
                modifier = Modifier.weight(2f).testTag("display_host_input"),
              )
              OutlinedTextField(
                value = portInput,
                onValueChange = { portInput = it.filter { ch -> ch.isDigit() } },
                label = { Text("Puerto") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f).testTag("display_port_input"),
              )
            }
            OutlinedTextField(
              value = passwordInput,
              onValueChange = { passwordInput = it },
              label = { Text("Contraseña VNC (opcional)") },
              singleLine = true,
              visualTransformation = PasswordVisualTransformation(),
              modifier = Modifier.fillMaxWidth().testTag("display_password_input"),
            )
            Button(
              onClick = {
                val parsedPort = portInput.toIntOrNull()?.coerceIn(1, 65535) ?: 5901
                onConnect(hostInput, parsedPort, passwordInput)
              },
              enabled = displayState.status != DisplayConnectionStatus.CONNECTING,
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("display_connect_button"),
            ) {
              if (displayState.status == DisplayConnectionStatus.CONNECTING) {
                CircularProgressIndicator(
                  color = MaterialTheme.colorScheme.onPrimary,
                  strokeWidth = 2.dp,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("Conectando...")
              } else {
                Text("Conectar al Display")
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun DisplayReadinessRow(
  label: String,
  path: String?,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = if (path != null) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
        contentDescription = null,
        tint = if (path != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(16.dp),
      )
      Text(label, style = MaterialTheme.typography.bodySmall)
    }
    Text(
      text = path ?: "No instalado",
      style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
      color = if (path != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

@Composable
private fun DisplayFramebufferViewport(
  width: Int,
  height: Int,
  revision: Long,
  pixels: IntArray,
  onPointerEvent: (buttonMask: Int, x: Int, y: Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val bitmap = remember(width, height) {
    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
  }
  val imageBitmap = remember(bitmap, revision) {
    if (pixels.size >= width * height) {
      bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    }
    bitmap.asImageBitmap()
  }

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = Color.Black,
    modifier = modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
  ) {
    BoxWithConstraints(
      modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)),
      contentAlignment = Alignment.Center,
    ) {
      fun mapOffset(offset: Offset, boxW: Float, boxH: Float): Pair<Int, Int> {
        val scale = minOf(boxW / width.toFloat(), boxH / height.toFloat()).coerceAtLeast(0.001f)
        val drawW = width * scale
        val drawH = height * scale
        val left = (boxW - drawW) / 2f
        val top = (boxH - drawH) / 2f
        val fx = (((offset.x - left) / scale).roundToInt()).coerceIn(0, width - 1)
        val fy = (((offset.y - top) / scale).roundToInt()).coerceIn(0, height - 1)
        return fx to fy
      }

      Canvas(
        modifier = Modifier
          .fillMaxSize()
          .pointerInput(width, height) {
            detectTapGestures { pos ->
              val (fx, fy) = mapOffset(pos, size.width.toFloat(), size.height.toFloat())
              onPointerEvent(1, fx, fy)
              onPointerEvent(0, fx, fy)
            }
          }
          .pointerInput(width, height) {
            var lastPos = 0 to 0
            detectDragGestures(
              onDragStart = { pos ->
                lastPos = mapOffset(pos, size.width.toFloat(), size.height.toFloat())
                onPointerEvent(1, lastPos.first, lastPos.second)
              },
              onDrag = { change, _ ->
                change.consume()
                lastPos = mapOffset(change.position, size.width.toFloat(), size.height.toFloat())
                onPointerEvent(1, lastPos.first, lastPos.second)
              },
              onDragEnd = {
                onPointerEvent(0, lastPos.first, lastPos.second)
              },
              onDragCancel = {
                onPointerEvent(0, lastPos.first, lastPos.second)
              },
            )
          },
      ) {
        val scale = minOf(size.width / width.toFloat(), size.height / height.toFloat()).coerceAtLeast(0.001f)
        val drawW = (width * scale).roundToInt()
        val drawH = (height * scale).roundToInt()
        val left = ((size.width - drawW) / 2f).roundToInt()
        val top = ((size.height - drawH) / 2f).roundToInt()
        drawImage(
          image = imageBitmap,
          dstOffset = IntOffset(left, top),
          dstSize = IntSize(drawW, drawH),
        )
      }
    }
  }
}
