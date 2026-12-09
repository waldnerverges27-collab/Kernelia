package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.pty.DeviceDiagnosticReport
import com.example.pty.MemExecProbeEntry
import com.example.pty.ProbeTargetResult
import com.example.pty.PtyStepStatus

@Composable
fun DiagnosticsScreen(
  report: DeviceDiagnosticReport?,
  isProbing: Boolean,
  onRunDiagnostics: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val clipboardManager = LocalClipboardManager.current
  var copiedToast by remember { mutableStateOf(false) }

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Button(
          onClick = onRunDiagnostics,
          enabled = !isProbing,
          modifier = Modifier.weight(1f).testTag("run_diagnostics_button"),
        ) {
          if (isProbing) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
          } else {
            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
          }
          Spacer(Modifier.width(6.dp))
          Text(stringResource(R.string.action_run_probe))
        }

        FilledTonalButton(
          onClick = {
            if (report != null) {
              clipboardManager.setText(AnnotatedString(report.toCopyableText()))
              copiedToast = true
            }
          },
          enabled = report != null,
          modifier = Modifier.weight(1f).testTag("copy_report_button"),
        ) {
          Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text(if (copiedToast) "Copiado" else "Copiar reporte")
        }
      }
    }

    if (report == null) {
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = "Ejecutando inspección del dispositivo y syscalls PTY...",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(16.dp),
          )
        }
      }
    } else {
      item {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth().testTag("diag_device_card"),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text("Entorno del dispositivo", style = MaterialTheme.typography.titleMedium)
            DiagRow("Modelo", report.deviceModel)
            DiagRow("Android / API", "${report.androidRelease} (SDK ${report.sdkInt}) · targetSdk=${report.targetSdk}")
            DiagRow("ABIs", report.abis.joinToString(", "))
            DiagRow("libkpty.so", if (report.nativeLibLoaded) "Cargada" else "No cargada (${report.nativeLibError})")
            DiagRow("SELinux", "${report.selinuxDomain} (enforcing=${report.selinuxEnforce})")
            DiagRow("Montaje /data", report.dataMountFlags)
            DiagRow("Prueba PTY I/O (/system/bin/sh)", report.ptyRoundtripResult)
            DiagRow("Prueba PTY propio (libkprobe_exec.so)", report.nativeBinRoundtripResult)
            DiagRow("Prueba Userland ELF (libkexec.so)", report.userlandElfRoundtripResult)
            DiagRow("Prueba Alpine BusyBox (PT_INTERP)", report.alpineBusyboxPtInterpResult)
            DiagRow("Prueba COW + .wh.* + apk (Fase 6)", report.alpineCowAndApkProbeResult)
            DiagRow("nativeLibraryDir", report.nativeLibDir)
          }
        }
      }

      item {
        Text(
          text = "Binarios inspeccionados (ELF y permisos)",
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.padding(top = 4.dp),
        )
      }

      items(report.binaries) { bin ->
        Card(
          shape = RoundedCornerShape(14.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(bin.name, style = MaterialTheme.typography.titleSmall)
              Surface(
                color = if (bin.exists) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(6.dp),
              ) {
                Text(
                  text = if (bin.exists) "mode ${bin.modeOctal}" else "AUSENTE",
                  style = MaterialTheme.typography.labelSmall,
                  color = if (bin.exists) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
              }
            }
            Text(bin.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
              text = "ELF: ${bin.elfSummary} · ${bin.sizeBytes} bytes",
              style = MaterialTheme.typography.bodySmall,
            )
            if (bin.isSymlink) {
              Text(
                text = "symlink -> ${bin.symlinkTarget ?: "?"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
              )
            }
          }
        }
      }

      item {
        Text(
          text = "Matriz de syscalls paso a paso (sin sobrescribir errno)",
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.padding(top = 4.dp),
        )
      }

      items(report.probes) { probe ->
        ProbeResultCard(probe)
      }

      if (report.memExecProbes.isNotEmpty()) {
        item {
          Text(
            text = "Ejecución en memoria (Userland ELF / PROT_EXEC)",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 4.dp),
          )
        }
        item {
          MemExecProbesCard(report.memExecProbes)
        }
      }
    }
  }
}

@Composable
private fun MemExecProbesCard(probes: List<MemExecProbeEntry>) {
  Card(
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().testTag("mem_exec_probes_card"),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      probes.forEach { m ->
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
              imageVector = if (m.ok) Icons.Filled.CheckCircle else Icons.Filled.Error,
              contentDescription = null,
              tint = if (m.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
              modifier = Modifier.size(16.dp),
            )
            Text(m.mode, style = MaterialTheme.typography.labelMedium)
          }
          Text(
            text = if (m.ok) m.message else "${m.stage}: errno=${m.errno} (${m.message})",
            style = MaterialTheme.typography.labelSmall,
            color = if (m.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
          )
        }
      }
    }
  }
}

@Composable
private fun DiagRow(label: String, value: String) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
    Text(value, style = MaterialTheme.typography.bodySmall)
  }
}

@Composable
private fun ProbeResultCard(probe: ProbeTargetResult) {
  Card(
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    modifier = Modifier.fillMaxWidth().testTag("probe_card_${probe.label}"),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text(probe.label, style = MaterialTheme.typography.titleSmall)
      Text(probe.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(probe.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)

      probe.report?.steps?.forEach { step ->
        StepStatusRow(step)
      }
    }
  }
}

@Composable
private fun StepStatusRow(step: PtyStepStatus) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      val icon = when {
        step.isSuccess -> Icons.Filled.CheckCircle
        step.isSkipped -> Icons.Filled.RemoveCircleOutline
        else -> Icons.Filled.Error
      }
      val tint = when {
        step.isSuccess -> MaterialTheme.colorScheme.primary
        step.isSkipped -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.error
      }
      Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
      Text(step.step, style = MaterialTheme.typography.labelMedium)
    }
    Text(
      text = when {
        step.isSuccess -> "OK (0)"
        step.isSkipped -> "OMITIDO"
        else -> "errno ${step.errno} (${step.message})"
      },
      style = MaterialTheme.typography.labelSmall,
      color = if (step.errno > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}
