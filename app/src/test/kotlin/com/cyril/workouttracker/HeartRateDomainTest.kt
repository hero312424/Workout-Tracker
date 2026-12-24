package com.cyril.workouttracker

import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.hr.HeartRateConnectionPolicy
import com.cyril.workouttracker.hr.HeartRateMeasurementParser
import com.cyril.workouttracker.hr.HeartRateMonitorCoordinator
import com.cyril.workouttracker.hr.HeartRateSample
import com.cyril.workouttracker.hr.HeartRateSessionAccumulator
import com.cyril.workouttracker.hr.HeartRateSessionSummary
import com.cyril.workouttracker.hr.HeartRateZoneCalculator
import com.cyril.workouttracker.hr.HrZone
import com.cyril.workouttracker.timer.LinkedTimerOrigin
import com.cyril.workouttracker.timer.TimerNotificationAction
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartRateDomainTest {

  @Test
  fun parseHeartRateMeasurement_decodes8Bit16BitAndContactFlags() {
    // 8-bit payload, contact unsupported: [0x00, 0x94] -> 148 bpm, contact null
    assertEquals(
      HeartRateSample(bpm = 148, sensorContactDetected = null),
      HeartRateMeasurementParser.parse(byteArrayOf(0x00, 0x94.toByte()))
    )

    // 16-bit little-endian payload, contact supported & lost: [0x05, 0xB4, 0x00] -> 180 bpm, contact false
    assertEquals(
      HeartRateSample(bpm = 180, sensorContactDetected = false),
      HeartRateMeasurementParser.parse(byteArrayOf(0x05, 0xB4.toByte(), 0x00))
    )

    // 16-bit little-endian payload, contact supported & detected: [0x07, 0xC8, 0x00] -> 200 bpm, contact true
    assertEquals(
      HeartRateSample(bpm = 200, sensorContactDetected = true),
      HeartRateMeasurementParser.parse(byteArrayOf(0x07, 0xC8.toByte(), 0x00))
    )
  }

  @Test
  fun parseHeartRateMeasurement_rejectsMalformedAndOutOfRangePayloads() {
    assertNull(HeartRateMeasurementParser.parse(byteArrayOf()))
    assertNull(HeartRateMeasurementParser.parse(byteArrayOf(0x00)))
    assertNull(HeartRateMeasurementParser.parse(byteArrayOf(0x01, 0x50)))
    assertNull(HeartRateMeasurementParser.parse(byteArrayOf(0x00, 0x00)))
    assertNull(HeartRateMeasurementParser.parse(byteArrayOf(0x00, 24)))
    assertNull(HeartRateMeasurementParser.parse(byteArrayOf(0x00, 251.toByte())))
    assertNull(HeartRateMeasurementParser.parse(byteArrayOf(0x00, 0xFF.toByte())))
    // 16-bit value 300 (0x012C) exceeds MAX_VALID_BPM (250)
    assertNull(HeartRateMeasurementParser.parse(byteArrayOf(0x01, 0x2C, 0x01)))
  }

  @Test
  fun classifyZones_matchesThresholdsAndRangesAcrossDistinctMaxHrValues() {
    // maxHrBpm = 200
    assertEquals(HrZone.REST, HeartRateZoneCalculator.classify(99, 200))
    assertEquals(HrZone.Z1, HeartRateZoneCalculator.classify(100, 200))
    assertEquals(HrZone.Z2, HeartRateZoneCalculator.classify(120, 200))
    assertEquals(HrZone.Z3, HeartRateZoneCalculator.classify(140, 200))
    assertEquals(HrZone.Z4, HeartRateZoneCalculator.classify(160, 200))
    assertEquals(HrZone.Z5, HeartRateZoneCalculator.classify(180, 200))
    assertEquals(HrZone.Z5, HeartRateZoneCalculator.classify(205, 200))

    // maxHrBpm = 180
    assertEquals(HrZone.Z4, HeartRateZoneCalculator.classify(144, 180))
    assertEquals(HrZone.Z4, HeartRateZoneCalculator.classify(161, 180))
    assertEquals(HrZone.Z5, HeartRateZoneCalculator.classify(162, 180))

    // Verify range bounds align exactly with classify() across multiple maxHr values (including non-multiples of 10)
    listOf(140, 177, 180, 190, 200, 220).forEach { maxHr ->
      val ranges = HeartRateZoneCalculator.zoneRanges(maxHr)
      assertEquals(listOf(HrZone.Z1, HrZone.Z2, HrZone.Z3, HrZone.Z4, HrZone.Z5), ranges.map { it.zone })
      assertEquals(HrZone.REST, HeartRateZoneCalculator.classify(ranges.first().minBpm - 1, maxHr))
      ranges.forEach { range ->
        assertEquals(range.zone, HeartRateZoneCalculator.classify(range.minBpm, maxHr))
        assertEquals(range.zone, HeartRateZoneCalculator.classify(range.maxBpm, maxHr))
      }
    }
  }

  @Test
  fun appSettingsMaxHrBpm_clampsAndDecodesLegacyJsonWithDefault190() {
    assertEquals(140, AppSettings(maxHrBpm = 90).sanitized().maxHrBpm)
    assertEquals(220, AppSettings(maxHrBpm = 300).sanitized().maxHrBpm)
    assertEquals(190, AppSettings().maxHrBpm)

    val legacyJson = """
      {
        "seededVersion": 1,
        "settings": {
          "anchorMondayIso": "2026-11-16",
          "weightStepKg": 2.5,
          "repStep": 1,
          "normalRestSec": 120,
          "updatedAtEpochMs": 1000
        }
      }
    """.trimIndent()
    val decoded: PersistedAppState = SessionStateReducer.parseImportJson(legacyJson)
    assertEquals(190, decoded.settings.maxHrBpm)
  }

  @Test
  fun connectionPolicy_evaluatesStalenessAndBoundedReconnectBackoff() {
    assertFalse(HeartRateConnectionPolicy.isSampleStale(lastSampleRealtimeMs = 1_000L, nowRealtimeMs = 10_500L))
    assertFalse(HeartRateConnectionPolicy.isSampleStale(lastSampleRealtimeMs = 1_000L, nowRealtimeMs = 11_000L))
    assertTrue(HeartRateConnectionPolicy.isSampleStale(lastSampleRealtimeMs = 1_000L, nowRealtimeMs = 11_001L))
    assertFalse(HeartRateConnectionPolicy.isSampleStale(lastSampleRealtimeMs = 0L, nowRealtimeMs = 50_000L))

    assertNull(HeartRateConnectionPolicy.reconnectDelayMs(0))
    assertEquals(2_000L, HeartRateConnectionPolicy.reconnectDelayMs(1))
    assertEquals(4_000L, HeartRateConnectionPolicy.reconnectDelayMs(2))
    assertEquals(8_000L, HeartRateConnectionPolicy.reconnectDelayMs(3))
    assertEquals(15_000L, HeartRateConnectionPolicy.reconnectDelayMs(4))
    assertEquals(15_000L, HeartRateConnectionPolicy.reconnectDelayMs(5))
    assertNull(HeartRateConnectionPolicy.reconnectDelayMs(6))
  }

  @Test
  fun sessionAccumulator_computesSteadyAndMixedStreamsWithDropoutClampingAndReset() {
    // Stream A: steady Z2 samples (120 bpm for 3s at maxHr=190)
    val steady = HeartRateSessionAccumulator()
    steady.record(bpm = 120, timestampMs = 1_000L, maxHrBpm = 190)
    steady.record(bpm = 120, timestampMs = 2_000L, maxHrBpm = 190)
    steady.record(bpm = 120, timestampMs = 3_000L, maxHrBpm = 190)
    val steadySummary = steady.snapshot()
    assertEquals(HeartRateSessionSummary(avgHrBpm = 120, peakHrBpm = 120, hrZoneSec = listOf(0, 3, 0, 0, 0)), steadySummary)
    assertTrue(steadySummary!!.hrZoneSec[1] > 0)
    assertEquals(0, steadySummary.hrZoneSec[3])

    // Stream B: mixed Z2 + Z4 samples (120, 170, 175 bpm at maxHr=200) with a 60s BLE dropout gap
    val mixed = HeartRateSessionAccumulator()
    mixed.record(bpm = 120, timestampMs = 1_000L, maxHrBpm = 200)
    mixed.record(bpm = 170, timestampMs = 2_000L, maxHrBpm = 200)
    mixed.record(bpm = 175, timestampMs = 62_000L, maxHrBpm = 200)
    val mixedSummary = mixed.snapshot()
    assertEquals(HeartRateSessionSummary(avgHrBpm = 155, peakHrBpm = 175, hrZoneSec = listOf(0, 1, 0, 6, 0)), mixedSummary)
    assertTrue("60s gap must clamp to <= 5s", mixedSummary!!.hrZoneSec.sum() == 7)

    // Backward/out-of-order timestamp (both REST and active Z4) does not corrupt timestamps or inflate zones
    mixed.record(bpm = 80, timestampMs = 50_000L, maxHrBpm = 200) // REST (<50%), ts < prevTs
    mixed.record(bpm = 175, timestampMs = 55_000L, maxHrBpm = 200) // Z4, ts < prevTs -> 0s credited
    mixed.record(bpm = 185, timestampMs = 63_000L, maxHrBpm = 200) // Z5, dt = (63000 - 62000)/1000 = 1s
    val afterRestAndZ5 = mixed.snapshot()!!
    assertEquals(185, afterRestAndZ5.peakHrBpm)
    assertEquals(listOf(0, 1, 0, 6, 1), afterRestAndZ5.hrZoneSec)

    // 2 Hz burst (1000, 1500, 2000) accumulates sub-second remainder instead of crediting 1s per packet
    val burst = HeartRateSessionAccumulator()
    burst.record(bpm = 145, timestampMs = 1_000L, maxHrBpm = 200) // Z3, first sample -> 1s
    burst.record(bpm = 145, timestampMs = 1_500L, maxHrBpm = 200) // +500ms -> rem=500, 0s
    burst.record(bpm = 145, timestampMs = 2_000L, maxHrBpm = 200) // +500ms -> total 1000ms -> 1s
    assertEquals(listOf(0, 0, 2, 0, 0), burst.snapshot()!!.hrZoneSec)

    // Jittery 1 Hz (1000, 1980, 3010) carries 980ms remainder into next 1030ms sample -> 2s + initial 1s = 3s
    val jittery = HeartRateSessionAccumulator()
    jittery.record(bpm = 125, timestampMs = 1_000L, maxHrBpm = 200) // Z2 -> 1s
    jittery.record(bpm = 125, timestampMs = 1_980L, maxHrBpm = 200) // +980ms -> rem=980, 0s
    jittery.record(bpm = 125, timestampMs = 3_010L, maxHrBpm = 200) // +1030ms -> 2010ms -> 2s, rem=10
    assertEquals(listOf(0, 3, 0, 0, 0), jittery.snapshot()!!.hrZoneSec)

    // Reset clears accumulated state, timestamp anchor, and sub-second remainder
    mixed.reset()
    assertNull(mixed.snapshot())
    mixed.record(bpm = 145, timestampMs = 200_000L, maxHrBpm = 200) // Z3, first sample -> dt = 1s
    assertEquals(HeartRateSessionSummary(avgHrBpm = 145, peakHrBpm = 145, hrZoneSec = listOf(0, 0, 1, 0, 0)), mixed.snapshot())
  }

  @Test
  fun sessionAccumulator_rejectsEmptyAndInvalidBpmSamples() {
    val acc = HeartRateSessionAccumulator()
    assertNull(acc.snapshot())

    acc.record(bpm = 0, timestampMs = 1_000L, maxHrBpm = 190)
    acc.record(bpm = -10, timestampMs = 2_000L, maxHrBpm = 190)
    acc.record(bpm = 251, timestampMs = 3_000L, maxHrBpm = 190)
    acc.record(bpm = 999, timestampMs = 4_000L, maxHrBpm = 190)
    assertNull(acc.snapshot())
  }

  @Test
  fun legacyWorkoutSessionJson_decodesWithoutHrAndExportsEmptyCsvCells() {
    val legacyJson = """
      {
        "seededVersion": 1,
        "sessions": [
          {
            "id": "s_legacy_1",
            "dateIso": "2026-11-20",
            "completedAtEpochMs": 1700000000000,
            "sourceSlotId": "A_1",
            "title": "Lower A",
            "entries": [
              {
                "itemId": "a1_back_squat",
                "exerciseName": "Back Squat",
                "kind": "STRENGTH",
                "setsCompleted": 5,
                "repsCompleted": "3",
                "weightKg": "100",
                "loggedDateIso": "2026-11-20"
              }
            ]
          }
        ]
      }
    """.trimIndent()

    val legacyState = SessionStateReducer.parseImportJson(legacyJson)
    val legacySession = legacyState.sessions.single()
    assertNull(legacySession.avgHrBpm)
    assertNull(legacySession.peakHrBpm)
    assertTrue(legacySession.hrZoneSec.isEmpty())

    val legacyCsvLines = SessionStateReducer.exportCsv(legacyState).trim().lines()
    assertEquals(2, legacyCsvLines.size)
    assertTrue(legacyCsvLines[0].endsWith(",difficulty_note,avg_hr_bpm,peak_hr_bpm,hr_z1_sec,hr_z2_sec,hr_z3_sec,hr_z4_sec,hr_z5_sec,session_rpe"))
    val legacyCols = legacyCsvLines[1].split(",")
    assertEquals(24, legacyCols.size)
    assertEquals(listOf("", "", "", "", "", "", "", ""), legacyCols.takeLast(8))
  }

  @Test
  fun workoutSessionHr_roundTripsThroughJsonWtv1EditAndCsvWithMalformedGuards() {
    val hrSummary = HeartRateSessionSummary(avgHrBpm = 152, peakHrBpm = 178, hrZoneSec = listOf(10, 120, 300, 180, 30))
    val (committedState, committedSession) = SessionStateReducer.commitSession(
      current = seedState(),
      sessionId = "s_hr_1",
      dateIso = "2026-12-01",
      completedAtEpochMs = 1_701_000_000_000L,
      sourceSlotId = "A_2",
      title = "Short Intervals",
      drafts = listOf(intervalDraft("a2_intervals_short", "Intervals (short)", "8", "30", "90", "285", "16")),
      hrSummary = hrSummary
    )!!
    assertEquals(152, committedSession.avgHrBpm)
    assertEquals(178, committedSession.peakHrBpm)
    assertEquals(listOf(10, 120, 300, 180, 30), committedSession.hrZoneSec)

    val (editedState, editedSession) = SessionStateReducer.editSession(
      current = committedState,
      sessionId = "s_hr_1",
      title = "Short Intervals (Edited)",
      editedEntries = committedSession.entries,
      updatedAtEpochMs = 1_701_000_050_000L
    )!!
    assertEquals(152, editedSession.avgHrBpm)
    assertEquals(listOf(10, 120, 300, 180, 30), editedSession.hrZoneSec)

    val jsonRoundTrip = SessionStateReducer.parseImportJson(SessionStateReducer.exportJson(editedState))
    val rtSession = jsonRoundTrip.sessions.single { it.id == "s_hr_1" }
    assertEquals(152, rtSession.avgHrBpm)
    assertEquals(178, rtSession.peakHrBpm)
    assertEquals(listOf(10, 120, 300, 180, 30), rtSession.hrZoneSec)

    val encrypted = VaultCrypto.encryptState(editedState, "test-passphrase-2026")
    val wtencSession = VaultCrypto.decryptState(encrypted, "test-passphrase-2026").sessions.single { it.id == "s_hr_1" }
    assertEquals(152, wtencSession.avgHrBpm)
    assertEquals(178, wtencSession.peakHrBpm)
    assertEquals(listOf(10, 120, 300, 180, 30), wtencSession.hrZoneSec)

    val hrCols = SessionStateReducer.exportCsv(jsonRoundTrip).trim().lines()[1].split(",").drop(16).take(7)
    assertEquals(listOf("152", "178", "10", "120", "300", "180", "30"), hrCols)

    // Adversarial/malformed HR inputs are safely rejected/bounded
    val (_, rejectedHrSession) = SessionStateReducer.commitSession(
      current = seedState(),
      sessionId = "s_hr_bad",
      dateIso = "2026-12-02",
      completedAtEpochMs = 1_701_100_000_000L,
      sourceSlotId = null,
      title = "Malformed HR",
      drafts = listOf(strengthDraft("x1", "Squat")),
      hrSummary = HeartRateSessionSummary(avgHrBpm = 0, peakHrBpm = 300, hrZoneSec = listOf(-5))
    )!!
    assertNull(rejectedHrSession.avgHrBpm)
    assertNull(rejectedHrSession.peakHrBpm)
    assertTrue(rejectedHrSession.hrZoneSec.isEmpty())

    val shortZonesState = PersistedAppState(
      sessions = listOf(
        WorkoutSession("s_short_zones", "2026-12-03", 1_701_200_000_000L, title = "Short Zones", entries = listOf(strengthEntry("x1", "Squat")), avgHrBpm = 140, peakHrBpm = 160, hrZoneSec = listOf(12, 34))
      )
    )
    assertEquals(listOf("140", "160", "12", "34", "", "", ""), SessionStateReducer.exportCsv(shortZonesState).trim().lines()[1].split(",").drop(16).take(7))

    val crNoteState = PersistedAppState(
      sessions = listOf(
        WorkoutSession("s_cr", "2026-12-04", 1_701_300_000_000L, title = "Line\rBreak", entries = listOf(strengthEntry("x1", "Squat", note = "Set 1\rSet 2")))
      )
    )
    val crCsv = SessionStateReducer.exportCsv(crNoteState)
    assertTrue(crCsv.contains("\"Line\rBreak\""))
    assertTrue(crCsv.contains("\"Set 1\rSet 2\""))
  }

  @Test
  fun standaloneWodTimer_resetsHrOnStartAndDismiss_whileLinkedWodPreservesHr() {
    val preset = TimerPreset(
      id = "p_hr",
      name = "4x30/30",
      prepCountdownSec = 0,
      stages = listOf(TimerStageConfig("s1", "Intervals", TimerStageType.INTERVAL, rounds = 4, workSec = 30, restSec = 30))
    )
    try {
      WorkoutTimerCoordinator.resetForTest(clock = { 1_000L }, cueSink = { _, _ -> }, serviceSync = {}, jobFactory = { Job() })
      HeartRateMonitorCoordinator.resetSessionHr()

      // Starting standalone WOD clears pre-existing HR; stopping without saving clears WOD HR
      HeartRateMonitorCoordinator.recordSessionHrForTest(bpm = 72, timestampMs = 1_000L, maxHrBpm = 190)
      WorkoutTimerCoordinator.startWodPreset(null, preset, isStandalone = true)
      assertNull(HeartRateMonitorCoordinator.snapshotSessionHr())

      HeartRateMonitorCoordinator.recordSessionHrForTest(bpm = 175, timestampMs = 2_000L, maxHrBpm = 190)
      assertEquals(175, HeartRateMonitorCoordinator.snapshotSessionHr()?.peakHrBpm)
      WorkoutTimerCoordinator.stopAndClearWod(null)
      assertNull(HeartRateMonitorCoordinator.snapshotSessionHr())

      // Notification STOP on standalone WOD also clears WOD HR
      WorkoutTimerCoordinator.startWodPreset(null, preset, isStandalone = true)
      HeartRateMonitorCoordinator.recordSessionHrForTest(bpm = 168, timestampMs = 3_000L, maxHrBpm = 190)
      assertTrue(WorkoutTimerCoordinator.handleNotificationAction(null, TimerNotificationAction.STOP.intentAction))
      assertNull(HeartRateMonitorCoordinator.snapshotSessionHr())

      // Linked WOD (isStandalone = false) preserves Train HR across both start and dismiss
      HeartRateMonitorCoordinator.recordSessionHrForTest(bpm = 135, timestampMs = 4_000L, maxHrBpm = 190)
      val origin = LinkedTimerOrigin("2026-12-01|A_2|FULL", "a2_intervals_short", "Intervals")
      WorkoutTimerCoordinator.startWodPreset(null, preset, isStandalone = false, origin = origin)
      assertEquals(135, HeartRateMonitorCoordinator.snapshotSessionHr()?.avgHrBpm)
      HeartRateMonitorCoordinator.recordSessionHrForTest(bpm = 165, timestampMs = 5_000L, maxHrBpm = 190)
      WorkoutTimerCoordinator.stopAndClearWod(null)
      assertEquals(150, HeartRateMonitorCoordinator.snapshotSessionHr()?.avgHrBpm)

      // Fresh disconnected Train draft reset clears stale HR when sensor is disconnected
      HeartRateMonitorCoordinator.resetSessionHrIfDisconnected()
      assertNull(HeartRateMonitorCoordinator.snapshotSessionHr())
    } finally {
      HeartRateMonitorCoordinator.resetSessionHr()
      WorkoutTimerCoordinator.resetForTest()
    }
  }

  @Test
  fun `round accumulator averages per window and returns 0 when empty or invalid`() {
    val acc = com.cyril.workouttracker.hr.HeartRateSessionAccumulator()
    assertEquals(0, acc.takeRoundAvg())
    acc.record(150, 1_000L, 190); acc.record(0, 2_000L, 190); acc.record(999, 3_000L, 190)
    assertEquals(150, acc.takeRoundAvg())
    acc.record(160, 4_000L, 190); acc.record(170, 5_000L, 190)
    assertEquals(165, acc.takeRoundAvg())
    assertEquals(0, acc.takeRoundAvg())
    acc.record(100, 6_000L, 190); acc.reset()
    assertEquals(0, acc.takeRoundAvg())
  }
}
