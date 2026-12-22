package com.cyril.workouttracker.ui.hr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.hr.DiscoveredHrDevice
import com.cyril.workouttracker.hr.HeartRateConnectionState
import com.cyril.workouttracker.hr.HeartRateMonitorCoordinator
import com.cyril.workouttracker.hr.HeartRateZoneCalculator
import com.cyril.workouttracker.hr.HrZone
import com.cyril.workouttracker.hr.SavedHrDevice
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.ui.theme.AppIcons
import kotlin.math.roundToInt

private fun HrZone.composeColor(): Color = Color(colorArgb)
private data class PillVisual(val dotColor: Color?, val label: String, val bg: Color, val fg: Color)

@Composable
fun HeartRateHeaderPill(onBeforeOpen: () -> Unit = {}, modifier: Modifier = Modifier) {
  val cs = MaterialTheme.colorScheme
  val hrState by HeartRateMonitorCoordinator.state.collectAsState()
  val maxHrBpm by HeartRateMonitorCoordinator.maxHrBpm.collectAsState()
  var showSheet by remember { mutableStateOf(false) }

  val visual = when (val s = hrState) {
    is HeartRateConnectionState.Connected -> if (s.bpm != null && !s.isStale && !s.sensorContactLost) {
      val zone = HeartRateZoneCalculator.classify(s.bpm, maxHrBpm)
      PillVisual(zone.composeColor(), "${s.bpm} · ${zone.shortLabel}", cs.surfaceContainerHighest, cs.onSurface)
    } else PillVisual(cs.onSurfaceVariant.copy(alpha = 0.5f), "--", cs.surfaceContainerHigh, cs.onSurfaceVariant)
    is HeartRateConnectionState.Connecting -> PillVisual(cs.primary, tr("Connecting…", "Verbinde…"), cs.surfaceContainerHigh, cs.onSurfaceVariant)
    is HeartRateConnectionState.Reconnecting -> PillVisual(Color(0xFFF59E0BL), tr("Reconnecting…", "Neu verbinden…"), cs.surfaceContainerHigh, cs.onSurfaceVariant)
    else -> PillVisual(null, tr("HR", "HF"), cs.surfaceContainerHigh, cs.onSurfaceVariant)
  }

  Surface(onClick = { onBeforeOpen(); showSheet = true }, shape = CircleShape, color = visual.bg, contentColor = visual.fg, modifier = modifier) {
    Row(
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
      if (visual.dotColor != null) Box(Modifier.size(7.dp).clip(CircleShape).background(visual.dotColor))
      else Icon(AppIcons.Heart, contentDescription = tr("Heart rate sensor", "Herzfrequenzsensor"), modifier = Modifier.size(13.dp))
      Text(visual.label, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
  }
  if (showSheet) HeartRateDeviceSheet { showSheet = false }
}

@Composable
fun FullScreenHeartRateBadge(modifier: Modifier = Modifier) {
  val hrState by HeartRateMonitorCoordinator.state.collectAsState()
  val maxHrBpm by HeartRateMonitorCoordinator.maxHrBpm.collectAsState()
  val (dotColor, text) = when (val s = hrState) {
    is HeartRateConnectionState.Connected -> if (s.bpm != null && !s.isStale && !s.sensorContactLost) {
      val zone = HeartRateZoneCalculator.classify(s.bpm, maxHrBpm)
      zone.composeColor() to "${s.bpm} bpm · ${zone.shortLabel}"
    } else Color.White.copy(alpha = 0.55f) to if (s.sensorContactLost) tr("-- · No contact", "-- · Kein Kontakt") else "-- bpm"
    is HeartRateConnectionState.Reconnecting -> Color(0xFFFBBF24L) to tr("-- · Reconnecting", "-- · Verbindet neu")
    else -> return
  }
  Surface(color = Color.Black.copy(alpha = 0.28f), contentColor = Color.White, shape = CircleShape, modifier = modifier) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Box(Modifier.size(10.dp).clip(CircleShape).background(dotColor))
      Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HeartRateDeviceSheet(onDismiss: () -> Unit) {
  val context = LocalContext.current
  val cs = MaterialTheme.colorScheme
  val hrState by HeartRateMonitorCoordinator.state.collectAsState()
  val savedDevice by HeartRateMonitorCoordinator.savedDevice.collectAsState()
  var permissionDenied by remember { mutableStateOf(false) }
  var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

  LaunchedEffect(Unit) { HeartRateMonitorCoordinator.ensureInitialized(context) }
  DisposableEffect(Unit) { onDispose { HeartRateMonitorCoordinator.stopScanIfScanning() } }

  val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
    val allGranted = results.isNotEmpty() && results.values.all { it }
    permissionDenied = !allGranted
    if (allGranted) pendingAction?.invoke()
    pendingAction = null
  }
  fun runWithBlePermission(action: () -> Unit) {
    permissionDenied = false
    if (HeartRateMonitorCoordinator.hasBlePermissions(context)) action()
    else { pendingAction = action; permissionLauncher.launch(HeartRateMonitorCoordinator.requiredPermissions()) }
  }

  ModalBottomSheet(onDismissRequest = onDismiss, containerColor = cs.surfaceContainerLow) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(tr("Heart Rate Sensor (BLE)", "Herzfrequenzsensor (BLE)"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
      Text(
        tr(
          "WHOOP: turn on Device Settings → HR Broadcast (do not pair in Android Bluetooth).",
          "WHOOP: In den Geräteeinstellungen „HR Broadcast“ aktivieren (nicht über Android-Bluetooth koppeln)."
        ),
        style = MaterialTheme.typography.bodySmall,
        color = cs.onSurfaceVariant
      )
      HrSheetStatusSection(hrState, permissionDenied) { HeartRateMonitorCoordinator.disconnect() }
      HrSheetActionButtons(
        hrState = hrState,
        savedDevice = savedDevice,
        onScan = { runWithBlePermission { HeartRateMonitorCoordinator.startScan(context) } },
        onStopScan = { HeartRateMonitorCoordinator.stopScanIfScanning() },
        onReconnectSaved = { saved -> runWithBlePermission { HeartRateMonitorCoordinator.connect(context, saved.address, saved.name) } }
      )
      val discovered = (hrState as? HeartRateConnectionState.Scanning)?.discovered.orEmpty()
      if (discovered.isNotEmpty()) {
        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
        discovered.forEach { device ->
          DiscoveredHrDeviceRow(device) { runWithBlePermission { HeartRateMonitorCoordinator.connect(context, device.address, device.name) } }
        }
      }
      Spacer(Modifier.height(14.dp))
    }
  }
}

@Composable
private fun HrSheetStatusSection(hrState: HeartRateConnectionState, permissionDenied: Boolean, onDisconnect: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  if (permissionDenied) {
    Text(
      tr(
        "Bluetooth permission denied. Grant Nearby Devices permission to scan and connect.",
        "Bluetooth-Berechtigung verweigert. Erlaube „Geräte in der Nähe“ zum Scannen und Verbinden."
      ),
      style = MaterialTheme.typography.bodySmall,
      color = cs.error
    )
  }
  when (hrState) {
    is HeartRateConnectionState.Connected -> {
      val live = if (hrState.bpm != null && !hrState.isStale && !hrState.sensorContactLost) "${hrState.bpm} bpm · ${hrState.zone?.shortLabel.orEmpty()}" else "-- bpm"
      ActiveConnectionCard(hrState.name, "${tr("Connected", "Verbunden")} · $live", onDisconnect)
    }
    is HeartRateConnectionState.Connecting -> ActiveConnectionCard(hrState.name, tr("Connecting…", "Verbinde…"), onDisconnect)
    is HeartRateConnectionState.Reconnecting -> ActiveConnectionCard(
      hrState.name,
      tr("Reconnecting (attempt ${hrState.attempt}/5)…", "Verbinde neu (Versuch ${hrState.attempt}/5)…"),
      onDisconnect
    )
    is HeartRateConnectionState.Error -> Text(hrState.message, style = MaterialTheme.typography.bodySmall, color = cs.error)
    is HeartRateConnectionState.Disconnected -> hrState.statusMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
    is HeartRateConnectionState.Scanning -> Unit
  }
}

@Composable
private fun ActiveConnectionCard(title: String, subtitle: String, onDisconnect: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
    Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
      Column(Modifier.weight(1f)) {
        Text(title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
      }
      TextButton(onClick = onDisconnect) { Text(tr("Disconnect", "Trennen"), color = cs.error, fontWeight = FontWeight.SemiBold) }
    }
  }
}

@Composable
private fun HrSheetActionButtons(
  hrState: HeartRateConnectionState,
  savedDevice: SavedHrDevice?,
  onScan: () -> Unit,
  onStopScan: () -> Unit,
  onReconnectSaved: (SavedHrDevice) -> Unit
) {
  val isScanning = (hrState as? HeartRateConnectionState.Scanning)?.isScanning == true
  val activeAddr = when (hrState) {
    is HeartRateConnectionState.Connected -> hrState.address
    is HeartRateConnectionState.Connecting -> hrState.address
    is HeartRateConnectionState.Reconnecting -> hrState.address
    else -> null
  }
  if (savedDevice != null && savedDevice.address != activeAddr) {
    Button(onClick = { onReconnectSaved(savedDevice) }, shape = CircleShape, modifier = Modifier.fillMaxWidth()) {
      Text(tr("Reconnect ${savedDevice.name}", "${savedDevice.name} neu verbinden"), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
  FilledTonalButton(onClick = if (isScanning) onStopScan else onScan, shape = CircleShape, modifier = Modifier.fillMaxWidth()) {
    if (isScanning) {
      CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
      Spacer(Modifier.size(8.dp))
      Text(tr("Scanning… (Tap to Stop)", "Suche läuft… (Tippen zum Stoppen)"))
    } else Text(tr("Scan for HR Sensors", "Nach HF-Sensoren suchen"))
  }
}

@Composable
private fun DiscoveredHrDeviceRow(device: DiscoveredHrDevice, onConnect: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
      Column(Modifier.weight(1f)) {
        Text(device.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${device.rssi} dBm", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
      }
      FilledTonalButton(onClick = onConnect, shape = CircleShape, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) {
        Text(tr("Connect", "Verbinden"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
      }
    }
  }
}

@Composable
fun HeartRateSettingsCard(maxHrBpm: Int, onUpdateMaxHrBpm: (Int) -> Unit) {
  val context = LocalContext.current
  val cs = MaterialTheme.colorScheme
  val hrState by HeartRateMonitorCoordinator.state.collectAsState()
  val savedDevice by HeartRateMonitorCoordinator.savedDevice.collectAsState()
  var maxHrUi by remember { mutableFloatStateOf(AppSettings.clampMaxHrBpm(maxHrBpm).toFloat()) }
  var showSheet by remember { mutableStateOf(false) }

  LaunchedEffect(maxHrBpm) { maxHrUi = AppSettings.clampMaxHrBpm(maxHrBpm).toFloat() }

  val snappedMaxHr = AppSettings.clampMaxHrBpm(maxHrUi.roundToInt())
  val zoneRanges = remember(snappedMaxHr) { HeartRateZoneCalculator.zoneRanges(snappedMaxHr) }
  val strapStatus = when (val s = hrState) {
    is HeartRateConnectionState.Connected -> tr("Connected: ${s.name}", "Verbunden: ${s.name}")
    is HeartRateConnectionState.Connecting -> tr("Connecting: ${s.name}…", "Verbinde: ${s.name}…")
    is HeartRateConnectionState.Reconnecting -> tr("Reconnecting: ${s.name}…", "Neu verbinden: ${s.name}…")
    else -> savedDevice?.let { tr("Saved strap: ${it.name}", "Gespeicherter Sensor: ${it.name}") } ?: tr("No strap saved", "Kein Sensor gespeichert")
  }

  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(tr("Heart Rate & Zones (BLE)", "Herzfrequenz & Zonen (BLE)"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
      Text(
        tr(
          "Connect a WHOOP (HR Broadcast), Suunto, or standard BLE heart rate strap offline.",
          "Verbinde ein WHOOP (HR Broadcast), Suunto oder einen Standard-BLE-Pulsgurt offline."
        ),
        style = MaterialTheme.typography.bodySmall,
        color = cs.onSurfaceVariant
      )
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(tr("Max Heart Rate", "Max. Herzfrequenz"), style = MaterialTheme.typography.labelLarge)
        Text("$snappedMaxHr bpm", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = cs.primary)
      }
      Slider(
        value = maxHrUi,
        onValueChange = { maxHrUi = it },
        onValueChangeFinished = { onUpdateMaxHrBpm(AppSettings.clampMaxHrBpm(maxHrUi.roundToInt())) },
        valueRange = AppSettings.MIN_MAX_HR_BPM.toFloat()..AppSettings.MAX_MAX_HR_BPM.toFloat()
      )
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        zoneRanges.forEach { range ->
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              Box(Modifier.size(8.dp).clip(CircleShape).background(range.zone.composeColor()))
              Text("${range.zone.shortLabel} (${range.zone.pctLabel})", style = MaterialTheme.typography.labelMedium)
            }
            Text(if (range.zone == HrZone.Z5) "${range.minBpm}+ bpm" else "${range.minBpm}–${range.maxBpm} bpm", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
          }
        }
      }
      HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
      Text(strapStatus, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(onClick = { showSheet = true }, shape = CircleShape) {
          Text(tr("Connect / Switch Strap", "Sensor verbinden / wechseln"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        if (savedDevice != null) {
          TextButton(onClick = { HeartRateMonitorCoordinator.forgetSavedDevice(context) }) {
            Text(tr("Forget Strap", "Sensor entfernen"), fontSize = 12.sp, color = cs.error)
          }
        }
      }
    }
  }
  if (showSheet) HeartRateDeviceSheet { showSheet = false }
}
