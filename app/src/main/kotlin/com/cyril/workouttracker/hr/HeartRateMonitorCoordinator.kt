package com.cyril.workouttracker.hr

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.writeTextAtomic
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Offline BLE Heart Rate Profile (0x180D / 0x2A37) coordinator; local `hr_sensor_config.json`. */
object HeartRateMonitorCoordinator {

  private val HR_SERVICE_UUID: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
  private val HR_MEASUREMENT_UUID: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
  private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
  private const val CONFIG_FILE_NAME = "hr_sensor_config.json"

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
  private val lock = Any()
  private val discoveredByAddress = LinkedHashMap<String, DiscoveredHrDevice>()
  private val sessionAccumulator = HeartRateSessionAccumulator()

  private var appContext: Context? = null
  private var activeGatt: BluetoothGatt? = null
  private var activeScanner: BluetoothLeScanner? = null
  private var activeDeviceName = ""
  private var activeDeviceAddress = ""
  private var manualDisconnect = true
  private var reconnectAttempt = 0
  private var scanTimeoutJob: Job? = null
  private var reconnectJob: Job? = null
  private var watchdogJob: Job? = null

  private val _state = MutableStateFlow<HeartRateConnectionState>(HeartRateConnectionState.Disconnected())
  val state: StateFlow<HeartRateConnectionState> = _state.asStateFlow()
  private val _savedDevice = MutableStateFlow<SavedHrDevice?>(null)
  val savedDevice: StateFlow<SavedHrDevice?> = _savedDevice.asStateFlow()
  private val _maxHrBpm = MutableStateFlow(AppSettings.DEFAULT_MAX_HR_BPM)
  val maxHrBpm: StateFlow<Int> = _maxHrBpm.asStateFlow()

  fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
  } else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

  fun hasBlePermissions(context: Context): Boolean =
    requiredPermissions().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

  fun isBleSupported(context: Context): Boolean =
    context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

  fun ensureInitialized(context: Context) {
    val ctx = context.applicationContext
    synchronized(lock) {
      if (appContext != null) return
      appContext = ctx
      val f = File(ctx.filesDir, CONFIG_FILE_NAME)
      _savedDevice.value = if (f.exists()) runCatching { json.decodeFromString<SavedHrDevice>(f.readText()) }.getOrNull() else null
    }
  }

  fun updateMaxHrBpm(maxHrBpm: Int) {
    val clamped = AppSettings.clampMaxHrBpm(maxHrBpm)
    _maxHrBpm.value = clamped
    (_state.value as? HeartRateConnectionState.Connected)?.let { cur ->
      if (cur.bpm != null) _state.value = cur.copy(zone = HeartRateZoneCalculator.classify(cur.bpm, clamped))
    }
  }

  fun snapshotSessionHr(): HeartRateSessionSummary? = synchronized(lock) { sessionAccumulator.snapshot() }

  fun takeRoundAvgHr(): Int = synchronized(lock) { sessionAccumulator.takeRoundAvg() }

  fun resetSessionHr() {
    synchronized(lock) { sessionAccumulator.reset() }
  }

  fun resetSessionHrIfDisconnected() {
    val cur = _state.value
    if (cur !is HeartRateConnectionState.Connected && cur !is HeartRateConnectionState.Reconnecting) {
      resetSessionHr()
    }
  }

  internal fun recordSessionHrForTest(bpm: Int, timestampMs: Long, maxHrBpm: Int = _maxHrBpm.value) {
    synchronized(lock) { sessionAccumulator.record(bpm, timestampMs, maxHrBpm) }
  }

  fun startScan(context: Context) {
    ensureInitialized(context)
    val ctx = context.applicationContext
    val scanner = requireReadyAdapter(ctx)?.bluetoothLeScanner ?: run {
      if (_state.value !is HeartRateConnectionState.Error) _state.value = HeartRateConnectionState.Error("BLE scanner is unavailable on this device.")
      return
    }
    synchronized(lock) {
      manualDisconnect = true; cancelJobsLocked(); closeGattLocked(ctx); stopScanLocked(ctx)
      discoveredByAddress.clear(); activeScanner = scanner
      _state.value = HeartRateConnectionState.Scanning(emptyList(), isScanning = true)
    }
    startLeScanChecked(ctx, scanner)
    synchronized(lock) { scanTimeoutJob = scope.launch { delay(HeartRateConnectionPolicy.SCAN_TIMEOUT_MS); finishScanTimeout(ctx) } }
  }

  fun stopScanIfScanning() {
    val ctx = synchronized(lock) { appContext } ?: return
    synchronized(lock) {
      scanTimeoutJob?.cancel(); scanTimeoutJob = null; stopScanLocked(ctx)
      val cur = _state.value as? HeartRateConnectionState.Scanning ?: return
      if (cur.isScanning) _state.value = if (cur.discovered.isEmpty()) HeartRateConnectionState.Disconnected() else cur.copy(isScanning = false)
    }
  }

  fun connect(context: Context, address: String, name: String) {
    ensureInitialized(context)
    val ctx = context.applicationContext
    val adapter = requireReadyAdapter(ctx) ?: return
    if (!BluetoothAdapter.checkBluetoothAddress(address)) { _state.value = HeartRateConnectionState.Error("Invalid Bluetooth sensor address."); return }
    val displayName = name.trim().ifEmpty { "HR Sensor" }
    val saved = SavedHrDevice(name = displayName, address = address)
    _savedDevice.value = saved
    runCatching { writeTextAtomic(File(ctx.filesDir, CONFIG_FILE_NAME), json.encodeToString(saved)) }
    synchronized(lock) {
      manualDisconnect = false; reconnectAttempt = 0; activeDeviceName = displayName; activeDeviceAddress = address
      cancelJobsLocked(); stopScanLocked(ctx); closeGattLocked(ctx)
      _state.value = HeartRateConnectionState.Connecting(displayName, address)
    }
    connectGattChecked(ctx, adapter, address)
  }

  fun disconnect() {
    val ctx = synchronized(lock) { appContext }
    synchronized(lock) {
      manualDisconnect = true; reconnectAttempt = 0; cancelJobsLocked()
      if (ctx != null) { stopScanLocked(ctx); closeGattLocked(ctx) }
      _state.value = HeartRateConnectionState.Disconnected()
    }
  }

  fun forgetSavedDevice(context: Context) {
    ensureInitialized(context)
    val ctx = context.applicationContext
    if (_savedDevice.value?.address == activeDeviceAddress) disconnect()
    runCatching { File(ctx.filesDir, "$CONFIG_FILE_NAME.tmp").delete(); File(ctx.filesDir, CONFIG_FILE_NAME).delete() }
    _savedDevice.value = null
  }

  private fun requireReadyAdapter(ctx: Context): BluetoothAdapter? {
    val error = when {
      !isBleSupported(ctx) -> "Bluetooth LE is not supported on this device."
      !hasBlePermissions(ctx) -> "Bluetooth permission is required to connect."
      bluetoothAdapter(ctx)?.isEnabled != true -> "Bluetooth is off. Turn on Bluetooth and try again."
      else -> null
    }
    return if (error != null) { _state.value = HeartRateConnectionState.Error(error); null } else bluetoothAdapter(ctx)
  }
  private fun bluetoothAdapter(ctx: Context): BluetoothAdapter? = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

  @SuppressLint("MissingPermission")
  private fun startLeScanChecked(ctx: Context, scanner: BluetoothLeScanner) {
    if (!hasBlePermissions(ctx)) return
    val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(HR_SERVICE_UUID)).build()
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    runCatching { scanner.startScan(listOf(filter), settings, scanCallback) }.onFailure { err ->
      synchronized(lock) { activeScanner = null }
      _state.value = HeartRateConnectionState.Error(err.message ?: "Failed to start BLE scan.")
    }
  }

  @SuppressLint("MissingPermission")
  private fun stopScanLocked(ctx: Context) {
    val scanner = activeScanner ?: return
    activeScanner = null
    if (hasBlePermissions(ctx)) runCatching { scanner.stopScan(scanCallback) }
  }

  @SuppressLint("MissingPermission")
  @Suppress("DEPRECATION")
  private fun connectGattChecked(ctx: Context, adapter: BluetoothAdapter, address: String) {
    if (!hasBlePermissions(ctx)) { _state.value = HeartRateConnectionState.Error("Bluetooth permission is required to connect."); return }
    val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
      ?: run { _state.value = HeartRateConnectionState.Error("Could not find sensor $address."); return }
    synchronized(lock) {
      if (manualDisconnect) return
      closeGattLocked(ctx)
      val gatt = runCatching { device.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
        ?: run { _state.value = HeartRateConnectionState.Error("Unable to open BLE connection."); return }
      activeGatt = gatt
    }
  }

  @SuppressLint("MissingPermission")
  private fun closeGattChecked(ctx: Context, gatt: BluetoothGatt, disconnectFirst: Boolean) {
    if (!hasBlePermissions(ctx)) return
    if (disconnectFirst) runCatching { gatt.disconnect() }
    runCatching { gatt.close() }
  }
  private fun closeGattLocked(ctx: Context) { activeGatt?.let { activeGatt = null; closeGattChecked(ctx, it, disconnectFirst = true) } }
  private fun cancelJobsLocked() { scanTimeoutJob?.cancel(); scanTimeoutJob = null; reconnectJob?.cancel(); reconnectJob = null; watchdogJob?.cancel(); watchdogJob = null }

  private fun finishScanTimeout(ctx: Context) {
    synchronized(lock) {
      scanTimeoutJob = null; stopScanLocked(ctx)
      val cur = _state.value as? HeartRateConnectionState.Scanning ?: return
      _state.value = if (cur.discovered.isEmpty()) HeartRateConnectionState.Disconnected("No heart rate sensors found. Turn on HR Broadcast and scan again.") else cur.copy(isScanning = false)
    }
  }

  private val scanCallback = object : ScanCallback() {
    override fun onScanResult(callbackType: Int, result: ScanResult) = recordScanResult(result)
    override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach(::recordScanResult) }
    override fun onScanFailed(errorCode: Int) {
      synchronized(lock) { scanTimeoutJob?.cancel(); scanTimeoutJob = null; activeScanner = null }
      _state.value = HeartRateConnectionState.Error("BLE scan failed (error $errorCode).")
    }
  }

  @SuppressLint("MissingPermission")
  private fun recordScanResult(result: ScanResult) {
    val ctx = synchronized(lock) { appContext } ?: return
    val address = result.device?.address ?: return
    val recName = result.scanRecord?.deviceName?.trim().orEmpty()
    val devName = if (hasBlePermissions(ctx)) runCatching { result.device.name?.trim().orEmpty() }.getOrDefault("") else ""
    val name = recName.ifEmpty { devName }.ifEmpty { discoveredByAddress[address]?.name ?: "HR Sensor (${address.takeLast(5)})" }
    synchronized(lock) {
      if (_state.value !is HeartRateConnectionState.Scanning) return
      discoveredByAddress[address] = DiscoveredHrDevice(name, address, result.rssi)
      _state.value = HeartRateConnectionState.Scanning(discoveredByAddress.values.sortedByDescending { it.rssi }, isScanning = true)
    }
  }

  private val gattCallback = object : BluetoothGattCallback() {
    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
      val ctx = synchronized(lock) { appContext } ?: return
      if (synchronized(lock) { gatt !== activeGatt }) { closeGattChecked(ctx, gatt, disconnectFirst = false); return }
      if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
        discoverServicesChecked(ctx, gatt)
      } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
        handleDisconnect(ctx)
      }
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
      val ctx = synchronized(lock) { appContext } ?: return
      if (synchronized(lock) { gatt !== activeGatt }) return
      if (status != BluetoothGatt.GATT_SUCCESS) { handleDisconnect(ctx); return }
      enableHrNotificationsChecked(ctx, gatt)
    }

    override fun onCharacteristicChanged(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
      if (synchronized(lock) { gatt !== activeGatt } || ch.uuid != HR_MEASUREMENT_UUID) return
      handleMeasurementBytes(value)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onCharacteristicChanged(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
      if (synchronized(lock) { gatt !== activeGatt } || ch.uuid != HR_MEASUREMENT_UUID) return
      ch.value?.let(::handleMeasurementBytes)
    }
  }

  @SuppressLint("MissingPermission")
  private fun discoverServicesChecked(ctx: Context, gatt: BluetoothGatt) {
    if (hasBlePermissions(ctx) && !runCatching { gatt.discoverServices() }.getOrDefault(false)) handleDisconnect(ctx)
  }

  @SuppressLint("MissingPermission")
  @Suppress("DEPRECATION")
  private fun enableHrNotificationsChecked(ctx: Context, gatt: BluetoothGatt) {
    if (!hasBlePermissions(ctx)) return
    val ch = gatt.getService(HR_SERVICE_UUID)?.getCharacteristic(HR_MEASUREMENT_UUID) ?: run {
      synchronized(lock) { manualDisconnect = true; closeGattLocked(ctx) }
      _state.value = HeartRateConnectionState.Error("Sensor does not expose Heart Rate service (0x180D).")
      return
    }
    gatt.setCharacteristicNotification(ch, true)
    ch.getDescriptor(CCCD_UUID)?.let { cccd ->
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) runCatching { gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }
      else { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; runCatching { gatt.writeDescriptor(cccd) } }
    }
    synchronized(lock) {
      reconnectAttempt = 0
      _state.value = HeartRateConnectionState.Connected(activeDeviceName, activeDeviceAddress, lastSampleRealtimeMs = SystemClock.elapsedRealtime())
      watchdogJob?.cancel()
      watchdogJob = scope.launch {
        while (isActive) {
          delay(1_000L)
          val cur = _state.value as? HeartRateConnectionState.Connected ?: break
          if (!cur.isStale && HeartRateConnectionPolicy.isSampleStale(cur.lastSampleRealtimeMs, SystemClock.elapsedRealtime())) _state.value = cur.copy(isStale = true)
        }
      }
    }
  }

  private fun handleMeasurementBytes(bytes: ByteArray) {
    val sample = HeartRateMeasurementParser.parse(bytes) ?: return
    val nowRealtimeMs = SystemClock.elapsedRealtime()
    val maxHr = _maxHrBpm.value
    val cur = _state.value as? HeartRateConnectionState.Connected ?: return
    if (sample.sensorContactDetected != false) {
      synchronized(lock) { sessionAccumulator.record(sample.bpm, nowRealtimeMs, maxHr) }
    }
    _state.value = cur.copy(
      bpm = sample.bpm, zone = HeartRateZoneCalculator.classify(sample.bpm, maxHr),
      lastSampleRealtimeMs = nowRealtimeMs, isStale = false, sensorContactLost = sample.sensorContactDetected == false
    )
  }

  private fun handleDisconnect(ctx: Context) {
    val (wasManual, name, address, attempt) = synchronized(lock) {
      watchdogJob?.cancel(); watchdogJob = null; closeGattLocked(ctx)
      val next = if (manualDisconnect) 0 else reconnectAttempt + 1
      reconnectAttempt = next
      DisconnectSnapshot(manualDisconnect, activeDeviceName, activeDeviceAddress, next)
    }
    if (wasManual) { _state.value = HeartRateConnectionState.Disconnected(); return }
    val delayMs = HeartRateConnectionPolicy.reconnectDelayMs(attempt)
      ?: run { _state.value = HeartRateConnectionState.Disconnected("Lost connection to $name after ${HeartRateConnectionPolicy.MAX_RECONNECT_ATTEMPTS} retries."); return }
    _state.value = HeartRateConnectionState.Reconnecting(name, address, attempt)
    synchronized(lock) {
      reconnectJob?.cancel()
      reconnectJob = scope.launch {
        delay(delayMs)
        if (synchronized(lock) { manualDisconnect }) return@launch
        val adapter = bluetoothAdapter(ctx)
        if (adapter == null || !adapter.isEnabled || !hasBlePermissions(ctx)) { _state.value = HeartRateConnectionState.Disconnected("Bluetooth unavailable — reconnect paused."); return@launch }
        connectGattChecked(ctx, adapter, address)
      }
    }
  }

  private data class DisconnectSnapshot(val manual: Boolean, val name: String, val address: String, val attempt: Int)
}
