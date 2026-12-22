package com.cyril.workouttracker.hr

import com.cyril.workouttracker.data.AppSettings
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

enum class HrZone(
  val shortLabel: String,
  val pctLabel: String,
  val colorArgb: Long
) {
  REST("Rest", "<50%", 0xFF94A3B8L),
  Z1("Z1", "50–60%", 0xFF38BDF8L),
  Z2("Z2", "60–70%", 0xFF22C55EL),
  Z3("Z3", "70–80%", 0xFFFACC15L),
  Z4("Z4", "80–90%", 0xFFF97316L),
  Z5("Z5", "≥90%", 0xFFEF4444L)
}

data class HrZoneRange(
  val zone: HrZone,
  val minBpm: Int,
  val maxBpm: Int
)

data class HeartRateSample(
  val bpm: Int,
  val sensorContactDetected: Boolean? = null
)

data class DiscoveredHrDevice(
  val name: String,
  val address: String,
  val rssi: Int
)

@Serializable
data class SavedHrDevice(
  val name: String,
  val address: String
)

sealed interface HeartRateConnectionState {
  data class Disconnected(val statusMessage: String? = null) : HeartRateConnectionState
  data class Scanning(
    val discovered: List<DiscoveredHrDevice>,
    val isScanning: Boolean = true
  ) : HeartRateConnectionState
  data class Connecting(val name: String, val address: String) : HeartRateConnectionState
  data class Connected(
    val name: String,
    val address: String,
    val bpm: Int? = null,
    val zone: HrZone? = null,
    val lastSampleRealtimeMs: Long = 0L,
    val isStale: Boolean = false,
    val sensorContactLost: Boolean = false
  ) : HeartRateConnectionState
  data class Reconnecting(
    val name: String,
    val address: String,
    val attempt: Int
  ) : HeartRateConnectionState
  data class Error(val message: String) : HeartRateConnectionState
}

/**
 * Pure parser for the Bluetooth SIG Heart Rate Measurement characteristic (0x2A37).
 */
object HeartRateMeasurementParser {
  const val MIN_VALID_BPM = 25
  const val MAX_VALID_BPM = 250

  fun parse(bytes: ByteArray): HeartRateSample? {
    if (bytes.size < 2) return null
    val flags = bytes[0].toInt() and 0xFF
    val isUint16 = (flags and 0x01) != 0
    val sensorContactSupported = (flags and 0x04) != 0
    val sensorContactDetected = if (sensorContactSupported) (flags and 0x02) != 0 else null
    val bpm = if (isUint16) {
      if (bytes.size < 3) return null
      (bytes[1].toInt() and 0xFF) or ((bytes[2].toInt() and 0xFF) shl 8)
    } else {
      bytes[1].toInt() and 0xFF
    }
    if (bpm !in MIN_VALID_BPM..MAX_VALID_BPM) return null
    return HeartRateSample(bpm = bpm, sensorContactDetected = sensorContactDetected)
  }
}

/**
 * Pure WHOOP-aligned 5-zone calculator using exact tenth-ratio integer thresholds so
 * live classification and zone BPM range previews match at every integer boundary.
 */
object HeartRateZoneCalculator {
  fun classify(bpm: Int, maxHrBpm: Int): HrZone {
    val maxHr = AppSettings.clampMaxHrBpm(maxHrBpm)
    val scaled = bpm * 10
    return when {
      scaled < maxHr * 5 -> HrZone.REST
      scaled < maxHr * 6 -> HrZone.Z1
      scaled < maxHr * 7 -> HrZone.Z2
      scaled < maxHr * 8 -> HrZone.Z3
      scaled < maxHr * 9 -> HrZone.Z4
      else -> HrZone.Z5
    }
  }

  fun zoneRanges(maxHrBpm: Int): List<HrZoneRange> {
    val maxHr = AppSettings.clampMaxHrBpm(maxHrBpm)
    val z1Min = ceilDiv10(maxHr * 5)
    val z2Min = ceilDiv10(maxHr * 6)
    val z3Min = ceilDiv10(maxHr * 7)
    val z4Min = ceilDiv10(maxHr * 8)
    val z5Min = ceilDiv10(maxHr * 9)
    return listOf(
      HrZoneRange(HrZone.Z1, z1Min, z2Min - 1),
      HrZoneRange(HrZone.Z2, z2Min, z3Min - 1),
      HrZoneRange(HrZone.Z3, z3Min, z4Min - 1),
      HrZoneRange(HrZone.Z4, z4Min, z5Min - 1),
      HrZoneRange(HrZone.Z5, z5Min, maxHr)
    )
  }

  private fun ceilDiv10(numerator: Int): Int = (numerator + 9) / 10
}

/**
 * Pure timing and backoff rules shared by [HeartRateMonitorCoordinator] and JVM unit tests.
 */
object HeartRateConnectionPolicy {
  const val STALE_TIMEOUT_MS = 10_000L
  const val SCAN_TIMEOUT_MS = 12_000L
  const val MAX_RECONNECT_ATTEMPTS = 5
  private val RECONNECT_BACKOFF_MS = longArrayOf(2_000L, 4_000L, 8_000L, 15_000L, 15_000L)

  fun isSampleStale(lastSampleRealtimeMs: Long, nowRealtimeMs: Long): Boolean =
    lastSampleRealtimeMs > 0L && (nowRealtimeMs - lastSampleRealtimeMs) > STALE_TIMEOUT_MS

  fun reconnectDelayMs(attempt: Int): Long? {
    if (attempt !in 1..MAX_RECONNECT_ATTEMPTS) return null
    return RECONNECT_BACKOFF_MS[attempt - 1]
  }
}

data class HeartRateSessionSummary(
  val avgHrBpm: Int,
  val peakHrBpm: Int,
  val hrZoneSec: List<Int>
) {
  fun sanitized(): HeartRateSessionSummary? {
    if (avgHrBpm !in 1..HeartRateMeasurementParser.MAX_VALID_BPM) return null
    if (peakHrBpm !in 1..HeartRateMeasurementParser.MAX_VALID_BPM) return null
    val safeZones = List(ZONE_COUNT) { idx -> hrZoneSec.getOrElse(idx) { 0 }.coerceAtLeast(0) }
    return HeartRateSessionSummary(
      avgHrBpm = avgHrBpm,
      peakHrBpm = maxOf(peakHrBpm, avgHrBpm),
      hrZoneSec = safeZones
    )
  }

  companion object {
    const val ZONE_COUNT = 5
  }
}

/**
 * Pure in-memory accumulator for 1 Hz BLE heart-rate readings within an active workout or timer.
 * Clamps per-sample elapsed time to [MAX_SAMPLE_GAP_SEC] so brief BLE dropouts do not inflate zone time.
 */
class HeartRateSessionAccumulator {
  private var sampleCount = 0
  private var hrSum = 0L
  private var peakHrBpm = 0
  private var lastTimestampMs: Long? = null
  private var remainderMs = 0L
  private var roundSum = 0L
  private var roundCount = 0
  private val zoneSeconds = IntArray(HeartRateSessionSummary.ZONE_COUNT)

  fun record(bpm: Int, timestampMs: Long, maxHrBpm: Int) {
    if (bpm !in 1..HeartRateMeasurementParser.MAX_VALID_BPM) return
    val prevTs = lastTimestampMs
    val dtSec = when {
      prevTs == null -> 1
      timestampMs <= prevTs -> 0
      else -> {
        val deltaMs = timestampMs - prevTs
        if (deltaMs > MAX_SAMPLE_GAP_SEC * 1_000L) {
          remainderMs = 0L
          MAX_SAMPLE_GAP_SEC
        } else {
          val totalMs = remainderMs + deltaMs
          remainderMs = totalMs % 1_000L
          (totalMs / 1_000L).toInt()
        }
      }
    }
    lastTimestampMs = if (prevTs == null) timestampMs else maxOf(prevTs, timestampMs)
    sampleCount += 1
    hrSum += bpm.toLong()
    roundSum += bpm
    roundCount += 1
    if (bpm > peakHrBpm) peakHrBpm = bpm
    if (dtSec > 0) {
      val zoneIndex = when (HeartRateZoneCalculator.classify(bpm, maxHrBpm)) {
        HrZone.REST -> -1
        HrZone.Z1 -> 0
        HrZone.Z2 -> 1
        HrZone.Z3 -> 2
        HrZone.Z4 -> 3
        HrZone.Z5 -> 4
      }
      if (zoneIndex >= 0) zoneSeconds[zoneIndex] += dtSec
    }
  }

  fun snapshot(): HeartRateSessionSummary? {
    if (sampleCount == 0) return null
    return HeartRateSessionSummary(
      avgHrBpm = (hrSum / sampleCount.toDouble()).roundToInt(),
      peakHrBpm = peakHrBpm,
      hrZoneSec = zoneSeconds.toList()
    )
  }

  /** Average bpm since the previous call (or reset); 0 when no sample arrived. Starts a new round window. */
  fun takeRoundAvg(): Int {
    val avg = if (roundCount == 0) 0 else (roundSum / roundCount.toDouble()).roundToInt()
    roundSum = 0L
    roundCount = 0
    return avg
  }

  fun reset() {
    roundSum = 0L
    roundCount = 0
    sampleCount = 0
    hrSum = 0L
    peakHrBpm = 0
    lastTimestampMs = null
    remainderMs = 0L
    zoneSeconds.fill(0)
  }

  companion object {
    const val MAX_SAMPLE_GAP_SEC = 5
  }
}
