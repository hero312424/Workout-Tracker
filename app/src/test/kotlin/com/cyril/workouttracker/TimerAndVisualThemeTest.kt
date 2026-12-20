package com.cyril.workouttracker

import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.data.parseDurationToSeconds
import com.cyril.workouttracker.hr.HeartRateSessionSummary
import com.cyril.workouttracker.timer.ActivePhaseKind
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.DenseBarSnapshot
import com.cyril.workouttracker.timer.FailureSetBarSnapshot
import com.cyril.workouttracker.timer.RestBarSnapshot
import com.cyril.workouttracker.timer.SoundCuePlayer
import com.cyril.workouttracker.timer.SoundCueType
import com.cyril.workouttracker.timer.TimerEngine
import com.cyril.workouttracker.timer.TimerNotificationAction
import com.cyril.workouttracker.timer.TimerNotificationButton
import com.cyril.workouttracker.timer.TimerRuntimeSnapshot
import com.cyril.workouttracker.timer.buildTimerNotificationModel
import com.cyril.workouttracker.ui.timer.TimerCounterDisplay
import com.cyril.workouttracker.ui.timer.TimerVisualTheme
import com.cyril.workouttracker.ui.timer.TimerVisualTone
import com.cyril.workouttracker.ui.timer.timerSweepAngleDegrees
import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerAndVisualThemeTest {

  @Test
  fun `dense 5D bar sweeps 60s per minute across 5 minutes and emits minute rollover cues`() {
    val start = DenseBarSnapshot.compute("ATG Split Squat", elapsedMs = 0L, totalMinutes = 5, isRunning = true)
    assertEquals(1, start.currentMinuteNumber)
    assertEquals(4, start.setsRemainingAfterCurrent)
    assertEquals(0f, start.minuteProgress, 0.001f)
    assertEquals(60, start.secondsRemainingInMinute)
    assertEquals(300, start.totalSecondsRemaining)

    val halfFirstMin = DenseBarSnapshot.compute("ATG Split Squat", elapsedMs = 30_000L, totalMinutes = 5, isRunning = true)
    assertEquals(1, halfFirstMin.currentMinuteNumber)
    assertEquals(0.5f, halfFirstMin.minuteProgress, 0.001f)
    assertEquals(30, halfFirstMin.secondsRemainingInMinute)
    assertEquals(270, halfFirstMin.totalSecondsRemaining)

    assertEquals(SoundCueType.LOW_BEEP, DenseBarSnapshot.cueForSecondTransition(57_900L, 58_100L, totalMinutes = 5))
    assertEquals(SoundCueType.HIGH_BEEP, DenseBarSnapshot.cueForSecondTransition(59_900L, 60_050L, totalMinutes = 5))

    val minTwo = DenseBarSnapshot.compute("ATG Split Squat", elapsedMs = 60_050L, totalMinutes = 5, isRunning = true)
    assertEquals(2, minTwo.currentMinuteNumber)
    assertEquals(3, minTwo.setsRemainingAfterCurrent)
    assertTrue(minTwo.minuteProgress < 0.01f)

    assertEquals(SoundCueType.FINISH_BEEP, DenseBarSnapshot.cueForSecondTransition(299_950L, 300_000L, totalMinutes = 5))
    val done = DenseBarSnapshot.compute("ATG Split Squat", elapsedMs = 300_000L, totalMinutes = 5, isRunning = true)
    assertTrue(done.isCompleted)
    assertFalse(done.isRunning)
    assertEquals(0, done.totalSecondsRemaining)
  }

  @Test
  fun `combined timer transitions cleanly through Prep, EMOM, Transition Rest, Intervals without trailing rest, and For Time`() {
    val combined = TimerPreset(
      id = "combo_test",
      name = "EMOM + Intervals + For Time",
      prepCountdownSec = 10,
      stages = listOf(
        TimerStageConfig("1", "EMOM", TimerStageType.EMOM, rounds = 2, intervalSec = 60),
        TimerStageConfig("2", "Rest", TimerStageType.TRANSITION_REST, durationSec = 30),
        TimerStageConfig("3", "Sprint", TimerStageType.INTERVAL, rounds = 2, workSec = 20, restSec = 10),
        TimerStageConfig("4", "Finisher", TimerStageType.FOR_TIME, durationSec = 300)
      )
    )

    val inPrep = TimerEngine.evaluate(combined, elapsedMs = 4_000L, isRunning = true)
    assertEquals(ActivePhaseKind.PREP, inPrep.phaseKind)
    assertEquals(6, inPrep.displaySeconds)

    val inEmomRd2 = TimerEngine.evaluate(combined, elapsedMs = 75_000L, isRunning = true)
    assertEquals(ActivePhaseKind.WORK, inEmomRd2.phaseKind)
    assertEquals(0, inEmomRd2.stageIndex)
    assertEquals(2, inEmomRd2.currentRound)
    assertEquals(55, inEmomRd2.displaySeconds)

    val inTransition = TimerEngine.evaluate(combined, elapsedMs = 135_000L, isRunning = true)
    assertEquals(ActivePhaseKind.TRANSITION, inTransition.phaseKind)
    assertEquals(25, inTransition.displaySeconds)

    val inIntervalRest = TimerEngine.evaluate(combined, elapsedMs = 185_000L, isRunning = true)
    assertEquals(ActivePhaseKind.REST, inIntervalRest.phaseKind)
    assertEquals(1, inIntervalRest.currentRound)
    assertEquals(5, inIntervalRest.displaySeconds)

    val inForTime = TimerEngine.evaluate(combined, elapsedMs = 305_000L, isRunning = true)
    assertEquals(TimerStageType.FOR_TIME, inForTime.stageType)
    assertEquals(95, inForTime.displaySeconds)

    val finishedEarly = TimerEngine.evaluate(combined, elapsedMs = 305_000L, isRunning = true, earlyFinishedStagesSec = mapOf(3 to 95))
    assertTrue(finishedEarly.isCompleted)
    assertEquals(295, finishedEarly.totalWorkoutElapsedSec)

    val draft = TimerEngine.buildLogDraftFromRun(combined, finishedEarly)
    assertEquals("2", draft.intervalsText)
    assertEquals("20", draft.workSecText)
    assertEquals("10", draft.restSecText)
  }

  @Test
  fun `3xMax failure timer counts up open-ended work sets and auto-advances 1-minute rest breaks into next set`() {
    val set1Tick = FailureSetBarSnapshot.evaluateTick(phaseIndex = 0, prevPhaseElapsedMs = 64_900L, newPhaseElapsedMs = 65_200L)
    assertEquals(0, set1Tick.phaseIndex)
    assertEquals(SoundCueType.NONE, set1Tick.cue)
    val set1Snap = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 0, phaseElapsedMs = 65_200L, isRunning = true)
    assertEquals(1, set1Snap.currentSetNumber)
    assertFalse(set1Snap.isRestPhase)
    assertEquals(65, set1Snap.displaySeconds)

    val (rest1Phase, rest1StartCue) = FailureSetBarSnapshot.advanceManualPhase(0)
    assertEquals(1, rest1Phase)
    assertEquals(SoundCueType.LOW_BEEP, rest1StartCue)
    val rest1Mid = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 1, phaseElapsedMs = 30_000L, isRunning = true)
    assertTrue(rest1Mid.isRestPhase)
    assertEquals(30, rest1Mid.displaySeconds)
    assertEquals(0.5f, rest1Mid.restProgress, 0.001f)
    assertEquals(SoundCueType.LOW_BEEP, FailureSetBarSnapshot.evaluateTick(1, 56_900L, 57_100L).cue)

    val rolloverToSet2 = FailureSetBarSnapshot.evaluateTick(1, 59_950L, 60_050L)
    assertEquals(2, rolloverToSet2.phaseIndex)
    assertEquals(50L, rolloverToSet2.phaseElapsedMs)
    assertEquals(SoundCueType.HIGH_BEEP, rolloverToSet2.cue)

    val set2Snap = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 2, phaseElapsedMs = 50L, isRunning = true)
    assertEquals(2, set2Snap.currentSetNumber)
    assertFalse(set2Snap.isRestPhase)

    assertEquals(3, FailureSetBarSnapshot.advanceManualPhase(2).first)
    val rolloverToSet3 = FailureSetBarSnapshot.evaluateTick(3, 59_900L, 60_000L)
    assertEquals(4, rolloverToSet3.phaseIndex)
    assertEquals(SoundCueType.HIGH_BEEP, rolloverToSet3.cue)

    val (donePhase, doneCue) = FailureSetBarSnapshot.advanceManualPhase(4)
    assertEquals(5, donePhase)
    assertEquals(SoundCueType.FINISH_BEEP, doneCue)
    val doneSnap = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = donePhase, phaseElapsedMs = 0L, isRunning = true)
    assertTrue(doneSnap.isCompleted)
    assertFalse(doneSnap.isRunning)
  }

  @Test
  fun `timer duration roundtrip and comma decimals work under European locales without losing totalDurationSec`() {
    val prevLocale = Locale.getDefault()
    try {
      Locale.setDefault(Locale.GERMANY)
      val preset = TimerPreset("amrap_test", "AMRAP 10:00", stages = listOf(TimerStageConfig("s1", "AMRAP 10:00", TimerStageType.AMRAP, durationSec = 600)))
      val draft = TimerEngine.buildLogDraftFromRun(preset, TimerRuntimeSnapshot(preset.name, totalWorkoutElapsedSec = 270, isCompleted = true))
      assertEquals("4.5", draft.durationMinText)
      assertEquals(270, draft.toLoggedEntry("2026-11-27").totalDurationSec)
      assertEquals(270, draft.copy(durationMinText = "4,5").toLoggedEntry("2026-11-27").totalDurationSec)
      assertEquals(138, parseDurationToSeconds("2,3m"))
      assertEquals("3:00", formatSecondsShort(180))
      assertEquals("3:05", formatSecondsShort(185))
    } finally {
      Locale.setDefault(prevLocale)
    }
  }

  @Test
  fun `buildPresetFromIntervalDraft synthesizes interval presets for short intervals and zone 1-2 cardio`() {
    val seed = buildFixtureSeed()
    val a2Preset = TimerEngine.buildPresetFromIntervalDraft(
      WorkoutDraftBuilder.buildDrafts(seed.templates.getValue("A_2"), WorkoutTimeMode.FULL, seed.baselines).first { it.itemId == "a2_intervals_short" }
    )
    assertEquals("linked_a2_intervals_short", a2Preset.id)
    assertEquals("Intervals (short)", a2Preset.name)
    assertEquals(10, a2Preset.prepCountdownSec)
    val a2Stage = a2Preset.stages.single()
    assertEquals(TimerStageType.INTERVAL, a2Stage.type)
    assertEquals(8, a2Stage.rounds)
    assertEquals(30, a2Stage.workSec)
    assertEquals(90, a2Stage.restSec)
    assertEquals("8 × 0:30/1:30", a2Stage.label)

    val a4Preset = TimerEngine.buildPresetFromIntervalDraft(
      WorkoutDraftBuilder.buildDrafts(seed.templates.getValue("A_4"), WorkoutTimeMode.FULL, seed.baselines).first { it.itemId == "a4_zone_1_2_cardio" }
    )
    assertEquals("linked_a4_zone_1_2_cardio", a4Preset.id)
    assertEquals("Zone 1–2 Cardio", a4Preset.name)
    val a4Stage = a4Preset.stages.single()
    assertEquals(TimerStageType.INTERVAL, a4Stage.type)
    assertEquals(1, a4Stage.rounds)
    assertEquals(3600, a4Stage.workSec)
    assertEquals(0, a4Stage.restSec)
    assertEquals("1 × 60:00", a4Stage.label)

    val fallbackPreset = TimerEngine.buildPresetFromIntervalDraft(
      DraftEntryInput("adhoc_erg", "  ", BlockKind.INTERVAL, durationMinText = "2,5")
    )
    assertEquals("Intervals", fallbackPreset.name)
    assertEquals(1, fallbackPreset.stages.single().rounds)
    assertEquals(150, fallbackPreset.stages.single().workSec)
    assertEquals(0, fallbackPreset.stages.single().restSec)
  }

  @Test
  fun `mergeRunIntoLinkedDraft preserves canonical itemId and updates latestByItem on SessionStateReducer commit`() {
    val seed = buildFixtureSeed()
    val a2Draft = WorkoutDraftBuilder.buildDrafts(seed.templates.getValue("A_2"), WorkoutTimeMode.FULL, seed.baselines).first { it.itemId == "a2_intervals_short" }
    val preset = TimerEngine.buildPresetFromIntervalDraft(a2Draft)
    val editedRunDraft = TimerEngine.buildLogDraftFromRun(preset, TimerRuntimeSnapshot(preset.name, totalWorkoutElapsedSec = 870, isCompleted = true))
      .copy(itemId = "a2_intervals_short", avgPowerText = "315", difficultyNote = "Held negative splits", progressionSignal = ProgressionSignal.PLUS)

    val mergedDraft = TimerEngine.mergeRunIntoLinkedDraft(a2Draft, editedRunDraft)
    assertEquals("a2_intervals_short", mergedDraft.itemId)
    assertEquals(BlockKind.INTERVAL, mergedDraft.kind)
    assertTrue(mergedDraft.isCompleted)
    assertEquals("8", mergedDraft.intervalsText)
    assertEquals("30", mergedDraft.workSecText)
    assertEquals("90", mergedDraft.restSecText)
    assertEquals("315", mergedDraft.avgPowerText)
    assertEquals("14.5", mergedDraft.durationMinText)
    assertEquals("Held negative splits", mergedDraft.difficultyNote)
    assertEquals(ProgressionSignal.PLUS, mergedDraft.progressionSignal)

    val (afterSave, savedSession) = SessionStateReducer.commitSession(
      seedState(seed), "sess_linked_a2", "2026-11-29", 1_700_100_000_000L, "A_2", "Short Intervals", listOf(mergedDraft)
    )!!
    assertEquals("A_2", savedSession.sourceSlotId)
    assertEquals("a2_intervals_short", savedSession.entries.single().itemId)
    val latest = afterSave.latestByItem.getValue("a2_intervals_short")
    assertEquals(315, latest.avgPowerWatts)
    assertEquals(870, latest.totalDurationSec)
    assertEquals(ProgressionSignal.PLUS, latest.progressionSignal)
    assertEquals("Held negative splits", latest.difficultyNote)
  }

  @Test
  fun `dense 5D and 3xMax timers enforce 10s prep countdown and emit 10s double-beep warnings at full minutes and rest ends`() {
    val prepStart = DenseBarSnapshot.compute("Back Squat", elapsedMs = 0L, totalMinutes = 5, isRunning = true, prepCountdownSec = 10)
    assertTrue(prepStart.isPrepPhase)
    assertEquals(10, prepStart.secondsRemainingInMinute)
    assertEquals(10, prepStart.countdownBannerSeconds)

    assertEquals(SoundCueType.LOW_BEEP, DenseBarSnapshot.cueForSecondTransition(6_900L, 7_100L, 5, prepCountdownSec = 10))
    assertEquals(SoundCueType.HIGH_BEEP, DenseBarSnapshot.cueForSecondTransition(9_900L, 10_100L, 5, prepCountdownSec = 10))
    assertEquals(SoundCueType.TEN_SEC_WARNING, DenseBarSnapshot.cueForSecondTransition(59_900L, 60_100L, 5, prepCountdownSec = 10))
    assertEquals(SoundCueType.LOW_BEEP, DenseBarSnapshot.cueForSecondTransition(67_900L, 68_100L, 5, prepCountdownSec = 10))
    assertEquals(SoundCueType.HIGH_BEEP, DenseBarSnapshot.cueForSecondTransition(69_900L, 70_100L, 5, prepCountdownSec = 10))

    val failPrep = FailureSetBarSnapshot.compute("KB Swings", phaseIndex = -1, phaseElapsedMs = 0L, isRunning = true, prepCountdownSec = 10)
    assertTrue(failPrep.isPrepPhase)
    assertEquals(10, failPrep.displaySeconds)
    assertEquals(10, failPrep.countdownBannerSeconds)

    val prepEnd = FailureSetBarSnapshot.evaluateTick(-1, 9_900L, 10_050L, prepCountdownSec = 10)
    assertEquals(0, prepEnd.phaseIndex)
    assertEquals(SoundCueType.HIGH_BEEP, prepEnd.cue)
    assertEquals(SoundCueType.TEN_SEC_WARNING, FailureSetBarSnapshot.evaluateTick(0, 49_900L, 50_100L).cue)
    assertEquals(SoundCueType.HIGH_BEEP, FailureSetBarSnapshot.evaluateTick(0, 59_900L, 60_100L).cue)
    assertEquals(SoundCueType.TEN_SEC_WARNING, FailureSetBarSnapshot.evaluateTick(1, 49_900L, 50_100L, restDurationSec = 60).cue)
  }

  @Test
  fun `wod timer engine emits 10s warning double-beeps and visual countdowns at prep intermediate full minutes 0-rest intervals and for-time`() {
    fun assertCueAt(preset: TimerPreset, beforeMs: Long, afterMs: Long, expectedCue: SoundCueType, expectedBanner: Int? = null) {
      val before = TimerEngine.evaluate(preset, beforeMs, isRunning = true)
      val after = TimerEngine.evaluate(preset, afterMs, isRunning = true)
      if (expectedBanner != null) assertEquals(expectedBanner, after.countdownBannerSeconds)
      assertEquals(expectedCue, TimerEngine.detectCueBetween(before, after))
    }

    val longIntervals = TimerPreset("p_long", "Long Intervals", 10, listOf(TimerStageConfig("s1", "4m/90s", TimerStageType.INTERVAL, rounds = 2, workSec = 240, restSec = 90)))
    assertCueAt(longIntervals, 59_900L, 60_100L, SoundCueType.TEN_SEC_WARNING, expectedBanner = 10)
    assertCueAt(longIntervals, 69_900L, 70_100L, SoundCueType.HIGH_BEEP)
    assertCueAt(longIntervals, 269_900L, 270_100L, SoundCueType.TEN_SEC_WARNING, expectedBanner = 10)
    assertCueAt(longIntervals, 279_900L, 280_100L, SoundCueType.HIGH_BEEP)
    assertCueAt(longIntervals, 329_900L, 330_100L, SoundCueType.TEN_SEC_WARNING, expectedBanner = 10)

    val zeroRest = TimerPreset("p_zero", "Zero Rest", 10, listOf(TimerStageConfig("s1", "2x40s", TimerStageType.INTERVAL, rounds = 2, workSec = 40, restSec = 0)))
    val r1End = TimerEngine.evaluate(zeroRest, 49_900L, isRunning = true)
    val r2Start = TimerEngine.evaluate(zeroRest, 50_100L, isRunning = true)
    assertEquals(1, r1End.currentRound)
    assertEquals(2, r2Start.currentRound)
    assertEquals(SoundCueType.HIGH_BEEP, TimerEngine.detectCueBetween(r1End, r2Start))

    val forTime = TimerPreset("p_ft", "For Time 5m", 10, listOf(TimerStageConfig("s1", "5m Cap", TimerStageType.FOR_TIME, durationSec = 300)))
    val ftPrep = TimerEngine.evaluate(forTime, 0L, isRunning = true)
    assertEquals(ActivePhaseKind.PREP, ftPrep.phaseKind)
    assertEquals(10, ftPrep.countdownBannerSeconds)
    assertCueAt(forTime, 59_900L, 60_100L, SoundCueType.TEN_SEC_WARNING, expectedBanner = 10)
    assertCueAt(forTime, 69_900L, 70_100L, SoundCueType.HIGH_BEEP)
  }

  @Test
  fun `sound cue player synthesizes unclipped 44_1kHz PCM buffers with silence padding and multi-beep gaps`() {
    assertTrue(SoundCuePlayer.synthesizeCuePcm(SoundCueType.NONE).isEmpty())
    val leadSamples = (SoundCuePlayer.SAMPLE_RATE * 20) / 1000
    val tailSamples = (SoundCuePlayer.SAMPLE_RATE * 160) / 1000

    val low = SoundCuePlayer.synthesizeCuePcm(SoundCueType.LOW_BEEP)
    val tenSec = SoundCuePlayer.synthesizeCuePcm(SoundCueType.TEN_SEC_WARNING)
    val high = SoundCuePlayer.synthesizeCuePcm(SoundCueType.HIGH_BEEP)
    val finish = SoundCuePlayer.synthesizeCuePcm(SoundCueType.FINISH_BEEP)

    assertEquals(listOf(13_230, 18_962, 18_963, 39_688), listOf(low.size, tenSec.size, high.size, finish.size))

    listOf(low, tenSec, high, finish).forEach { pcm ->
      assertTrue((0 until leadSamples).all { pcm[it] == 0.toShort() })
      assertTrue(((pcm.size - tailSamples) until pcm.size).all { pcm[it] == 0.toShort() })
      val peak = pcm.maxOf { abs(it.toInt()) }
      assertTrue("Peak amplitude $peak should be loud (>20000)", peak > 20_000)
      assertTrue("Peak amplitude $peak must not clip (<Short.MAX_VALUE)", peak < Short.MAX_VALUE.toInt())
    }

    fun slice(pcm: ShortArray, startMs: Int, endMs: Int) =
      ((SoundCuePlayer.SAMPLE_RATE * startMs) / 1000) until ((SoundCuePlayer.SAMPLE_RATE * endMs) / 1000)
    fun hasAudio(pcm: ShortArray, startMs: Int, endMs: Int) = slice(pcm, startMs, endMs).any { pcm[it] != 0.toShort() }
    fun isSilent(pcm: ShortArray, startMs: Int, endMs: Int) = slice(pcm, startMs, endMs).all { pcm[it] == 0.toShort() }

    assertTrue(hasAudio(tenSec, 25, 110) && isSilent(tenSec, 120, 170) && hasAudio(tenSec, 180, 265))
    assertTrue(hasAudio(finish, 25, 150) && isSilent(finish, 160, 215) && hasAudio(finish, 225, 350) && isSilent(finish, 360, 415) && hasAudio(finish, 425, 735))
  }

  @Test
  fun `normal strength rest countdown computes active final-10s adjustments cue resets and completion`() {
    val start120 = RestBarSnapshot.compute("Cossack Squat", 120_000L, 120_000L, true)
    assertTrue(start120.isVisible && start120.isRunning && !start120.isCompleted)
    assertEquals(120, start120.remainingSeconds)
    assertEquals(0f, start120.progress, 0.001f)
    assertNull(start120.countdownBannerSeconds)

    val mid120 = RestBarSnapshot.compute("Cossack Squat", 120_000L, 60_000L, true)
    assertEquals(60, mid120.remainingSeconds)
    assertEquals(0.5f, mid120.progress, 0.001f)
    assertNull(RestBarSnapshot.compute("Seated Good Mornings", 90_000L, 11_000L, true).countdownBannerSeconds)

    val finalTen = RestBarSnapshot.compute("Seated Good Mornings", 90_000L, 10_000L, true)
    assertEquals(10, finalTen.countdownBannerSeconds)
    assertFalse(finalTen.isCompleted)

    val (c10, s10) = RestBarSnapshot.evaluateCue(10_050L, 9_950L, RestBarSnapshot.Companion.RestCueState())
    assertEquals(SoundCueType.TEN_SEC_WARNING, c10)
    val (c9, s9) = RestBarSnapshot.evaluateCue(9_950L, 8_950L, s10)
    assertEquals(SoundCueType.NONE, c9)

    val extendedMs = RestBarSnapshot.adjustRemainingMs(8_000L, 15, isCompleted = false)
    assertEquals(23_000L, extendedMs)
    val cueState = s9.resetForRemainingMs(extendedMs)
    assertFalse(cueState.firedTenSecWarning || cueState.firedFinishBeep || cueState.lastLowBeepSec != null)

    val (c10Again, s10Again) = RestBarSnapshot.evaluateCue(10_050L, 9_950L, cueState)
    assertEquals(SoundCueType.TEN_SEC_WARNING, c10Again)
    val (c3, s3) = RestBarSnapshot.evaluateCue(3_050L, 2_950L, s10Again)
    val (c2, s2) = RestBarSnapshot.evaluateCue(2_050L, 1_950L, s3)
    val (c1, s1) = RestBarSnapshot.evaluateCue(1_050L, 950L, s2)
    val (cDone, sDone) = RestBarSnapshot.evaluateCue(50L, 0L, s1)
    assertEquals(listOf(SoundCueType.LOW_BEEP, SoundCueType.LOW_BEEP, SoundCueType.LOW_BEEP, SoundCueType.FINISH_BEEP), listOf(c3, c2, c1, cDone))
    assertTrue(sDone.firedFinishBeep)

    val resetUpTo3s = RestBarSnapshot.Companion.RestCueState(firedTenSecWarning = true, lastLowBeepSec = 2).resetForRemainingMs(2_500L)
    assertNull(resetUpTo3s.lastLowBeepSec)
    val (c2Replay, s2Replay) = RestBarSnapshot.evaluateCue(2_050L, 1_950L, resetUpTo3s)
    assertEquals(SoundCueType.LOW_BEEP, c2Replay)
    assertEquals(SoundCueType.LOW_BEEP, RestBarSnapshot.evaluateCue(1_050L, 950L, s2Replay).first)
    assertEquals(3, RestBarSnapshot.Companion.RestCueState(firedTenSecWarning = true, lastLowBeepSec = 3).resetForRemainingMs(1_500L).lastLowBeepSec)

    assertEquals(45_000L, RestBarSnapshot.adjustRemainingMs(60_000L, -15, false))
    assertEquals(1_000L, RestBarSnapshot.adjustRemainingMs(8_000L, -15, false))
    assertEquals(1_000L, RestBarSnapshot.adjustRemainingMs(500L, -15, false))

    val expanded = RestBarSnapshot.compute("Cossack Squat", 120_000L, 135_000L, true)
    assertEquals(135, expanded.remainingSeconds)
    assertEquals(135, expanded.totalDurationSec)
    assertEquals(0f, expanded.progress, 0.001f)

    val completed = RestBarSnapshot.compute("Cossack Squat", 120_000L, 0L, true)
    assertTrue(completed.isCompleted && !completed.isRunning && completed.countdownBannerSeconds == null)
    assertEquals(0L, RestBarSnapshot.adjustRemainingMs(0L, -15, true))
    val reopenedMs = RestBarSnapshot.adjustRemainingMs(0L, 15, true)
    assertEquals(15_000L, reopenedMs)
    assertFalse(sDone.resetForRemainingMs(reopenedMs).firedFinishBeep)

    val malformed = RestBarSnapshot.compute("Edge", 0L, -5_000L, true)
    assertTrue(malformed.isCompleted && malformed.remainingSeconds == 0)
    assertEquals(1f, malformed.progress, 0.001f)
  }

  @Test
  fun `timer visual tone resolves semantic Red Work and Blue Rest across all 4 modes including paused and final 10s rest`() {
    val wodBase = TimerRuntimeSnapshot(presetName = "Tabata", stageType = TimerStageType.INTERVAL, currentRound = 2, totalRounds = 8)
    assertEquals(TimerVisualTone.PREP, TimerVisualTheme.resolveTone(wodBase.copy(phaseKind = ActivePhaseKind.PREP, isRunning = true)))
    assertEquals(TimerVisualTone.WORK, TimerVisualTheme.resolveTone(wodBase.copy(phaseKind = ActivePhaseKind.WORK, isRunning = true)))
    assertEquals(TimerVisualTone.WORK, TimerVisualTheme.resolveTone(wodBase.copy(phaseKind = ActivePhaseKind.WORK, isRunning = false)))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(wodBase.copy(phaseKind = ActivePhaseKind.REST, isRunning = true)))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(wodBase.copy(phaseKind = ActivePhaseKind.REST, isRunning = false)))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(wodBase.copy(phaseKind = ActivePhaseKind.TRANSITION, isRunning = true)))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(wodBase.copy(phaseKind = ActivePhaseKind.TRANSITION, isRunning = false)))
    assertEquals(TimerVisualTone.COMPLETE, TimerVisualTheme.resolveTone(wodBase.copy(phaseKind = ActivePhaseKind.COMPLETE, isRunning = false, isCompleted = true)))

    val densePrep = DenseBarSnapshot.compute("Back Squat", elapsedMs = 2_000L, totalMinutes = 5, isRunning = true, prepCountdownSec = 10)
    val denseWork = DenseBarSnapshot.compute("Back Squat", elapsedMs = 75_000L, totalMinutes = 5, isRunning = true, prepCountdownSec = 10)
    val denseDone = DenseBarSnapshot.compute("Back Squat", elapsedMs = 310_000L, totalMinutes = 5, isRunning = true, prepCountdownSec = 10)
    assertEquals(TimerVisualTone.PREP, TimerVisualTheme.resolveTone(densePrep))
    assertEquals(TimerVisualTone.WORK, TimerVisualTheme.resolveTone(denseWork))
    assertEquals(TimerVisualTone.WORK, TimerVisualTheme.resolveTone(denseWork.copy(isRunning = false)))
    assertEquals(TimerVisualTone.COMPLETE, TimerVisualTheme.resolveTone(denseDone))

    val failPrep = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = -1, phaseElapsedMs = 3_000L, isRunning = true)
    val failWork = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 2, phaseElapsedMs = 25_000L, isRunning = true)
    val failRest = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 1, phaseElapsedMs = 30_000L, isRunning = true)
    val failDone = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 5, phaseElapsedMs = 0L, isRunning = false)
    assertEquals(TimerVisualTone.PREP, TimerVisualTheme.resolveTone(failPrep))
    assertEquals(TimerVisualTone.WORK, TimerVisualTheme.resolveTone(failWork))
    assertEquals(TimerVisualTone.WORK, TimerVisualTheme.resolveTone(failWork.copy(isRunning = false)))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(failRest))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(failRest.copy(isRunning = false)))
    assertEquals(TimerVisualTone.COMPLETE, TimerVisualTheme.resolveTone(failDone))

    val restMid = RestBarSnapshot.compute("Bench Press", totalDurationMs = 120_000L, remainingMs = 60_000L, isRunning = true)
    val restFinal5 = RestBarSnapshot.compute("Bench Press", totalDurationMs = 120_000L, remainingMs = 5_000L, isRunning = true)
    val restDone = RestBarSnapshot.compute("Bench Press", totalDurationMs = 120_000L, remainingMs = 0L, isRunning = false)
    assertEquals(5, restFinal5.countdownBannerSeconds)
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(restMid))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(restMid.copy(isRunning = false)))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveTone(restFinal5))
    assertEquals(TimerVisualTone.COMPLETE, TimerVisualTheme.resolveTone(restDone))

    val wodPreset = TimerPreset("tabata", "Tabata", stages = listOf(TimerStageConfig("s1", "Tabata", TimerStageType.INTERVAL, rounds = 8, workSec = 20, restSec = 10)))
    assertEquals(TimerVisualTone.WORK, TimerVisualTheme.resolveActiveTone(ActiveTimerUiState.Wod(wodPreset, wodBase.copy(phaseKind = ActivePhaseKind.WORK), true, null, true)))
    assertEquals(TimerVisualTone.WORK, TimerVisualTheme.resolveActiveTone(ActiveTimerUiState.Dense(denseWork, true)))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveActiveTone(ActiveTimerUiState.Failure(failRest, true)))
    assertEquals(TimerVisualTone.REST, TimerVisualTheme.resolveActiveTone(ActiveTimerUiState.NormalRest(restFinal5, false)))
    assertEquals(TimerVisualTone.COMPLETE, TimerVisualTheme.resolveActiveTone(ActiveTimerUiState.NormalRest(restDone, false)))
    assertEquals(TimerVisualTone.PREP, TimerVisualTheme.resolveActiveTone(ActiveTimerUiState.Idle))

    assertNull(TimerVisualTheme.resolveCounter(ActiveTimerUiState.Idle))
    assertEquals(TimerCounterDisplay("SET", "2 / 8", "2/8"), TimerVisualTheme.resolveCounter(ActiveTimerUiState.Wod(wodPreset, wodBase, true, null, true)))
    assertEquals(TimerCounterDisplay("MIN", "2 / 5", "Min 2/5"), TimerVisualTheme.resolveCounter(ActiveTimerUiState.Dense(denseWork, true)))
    assertEquals(TimerCounterDisplay("SET", "1 / 3", "Set 1/3"), TimerVisualTheme.resolveCounter(ActiveTimerUiState.Failure(failRest, true)))
    assertNull(TimerVisualTheme.resolveCounter(ActiveTimerUiState.NormalRest(restMid, false)))
  }

  @Test
  fun `timer counter resolution produces prominent labels compact pills null for rest-only timers and clamps malformed counts`() {
    assertEquals(TimerCounterDisplay("SET", "3 / 8", "3/8"), TimerVisualTheme.resolveCounter(TimerRuntimeSnapshot(stageType = TimerStageType.INTERVAL, currentRound = 3, totalRounds = 8)))
    assertEquals(TimerCounterDisplay("ROUND", "2 / 5", "2/5"), TimerVisualTheme.resolveCounter(TimerRuntimeSnapshot(stageType = TimerStageType.EMOM, currentRound = 2, totalRounds = 5)))
    assertEquals(TimerCounterDisplay("ROUNDS", "4", "Rd 4"), TimerVisualTheme.resolveCounter(TimerRuntimeSnapshot(stageType = TimerStageType.AMRAP, manualCounter = 4)))
    assertEquals(TimerCounterDisplay("ROUNDS", "7", "Rd 7"), TimerVisualTheme.resolveCounter(TimerRuntimeSnapshot(stageType = TimerStageType.FOR_TIME, manualCounter = 7)))
    assertNull(TimerVisualTheme.resolveCounter(TimerRuntimeSnapshot(stageType = TimerStageType.TRANSITION_REST, currentRound = 1, totalRounds = 1)))

    val denseMin3 = DenseBarSnapshot.compute("Back Squat", elapsedMs = 135_000L, totalMinutes = 5, isRunning = true)
    assertEquals(TimerCounterDisplay("MIN", "3 / 5", "Min 3/5"), TimerVisualTheme.resolveCounter(denseMin3))
    val failSet2 = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 2, phaseElapsedMs = 15_000L, totalSets = 3, isRunning = true)
    assertEquals(TimerCounterDisplay("SET", "2 / 3", "Set 2/3"), TimerVisualTheme.resolveCounter(failSet2))
    assertNull(TimerVisualTheme.resolveCounter(RestBarSnapshot.compute("Bench Press", 90_000L, 45_000L, true)))

    assertEquals(TimerCounterDisplay("SET", "1 / 1", "1/1"), TimerVisualTheme.resolveCounter(TimerRuntimeSnapshot(stageType = TimerStageType.INTERVAL, currentRound = -4, totalRounds = 0)))
    assertEquals(TimerCounterDisplay("ROUND", "5 / 5", "5/5"), TimerVisualTheme.resolveCounter(TimerRuntimeSnapshot(stageType = TimerStageType.EMOM, currentRound = 99, totalRounds = 5)))
    assertEquals(TimerCounterDisplay("ROUNDS", "0", "Rd 0"), TimerVisualTheme.resolveCounter(TimerRuntimeSnapshot(stageType = TimerStageType.AMRAP, manualCounter = -12)))
    assertEquals(TimerCounterDisplay("MIN", "1 / 1", "Min 1/1"), TimerVisualTheme.resolveCounter(DenseBarSnapshot(currentMinuteNumber = 0, totalMinutes = -2)))
    assertEquals(TimerCounterDisplay("SET", "3 / 3", "Set 3/3"), TimerVisualTheme.resolveCounter(FailureSetBarSnapshot(currentSetNumber = 9, totalSets = 3)))
  }

  @Test
  fun `circular sweep angle clamps safely and semantic timer palettes are distinct with Red Work and Blue Rest dominance`() {
    assertEquals(0f, timerSweepAngleDegrees(0f), 0.001f)
    assertEquals(90f, timerSweepAngleDegrees(0.25f), 0.001f)
    assertEquals(180f, timerSweepAngleDegrees(0.5f), 0.001f)
    assertEquals(360f, timerSweepAngleDegrees(1f), 0.001f)
    assertEquals(0f, timerSweepAngleDegrees(-0.2f), 0.001f)
    assertEquals(360f, timerSweepAngleDegrees(1.5f), 0.001f)
    assertEquals(0f, timerSweepAngleDegrees(Float.NaN), 0.001f)
    assertEquals(360f, timerSweepAngleDegrees(Float.POSITIVE_INFINITY), 0.001f)
    assertEquals(0f, timerSweepAngleDegrees(Float.NEGATIVE_INFINITY), 0.001f)

    val palettes = TimerVisualTone.entries.associateWith { TimerVisualTheme.paletteFor(it) }
    assertEquals(4, palettes.values.map { it.canvasColor }.toSet().size)
    assertEquals(4, palettes.values.map { it.cardColor }.toSet().size)
    assertEquals(4, palettes.values.map { it.ringAccentColor }.toSet().size)

    val work = palettes.getValue(TimerVisualTone.WORK)
    assertTrue("WORK canvas must be red-dominant", work.canvasColor.red > work.canvasColor.blue)
    assertTrue("WORK card must be red-dominant", work.cardColor.red > work.cardColor.blue)
    assertTrue("WORK ring accent must be red-dominant", work.ringAccentColor.red > work.ringAccentColor.blue)

    val rest = palettes.getValue(TimerVisualTone.REST)
    assertTrue("REST canvas must be blue-dominant", rest.canvasColor.blue > rest.canvasColor.red)
    assertTrue("REST card must be blue-dominant", rest.cardColor.blue > rest.cardColor.red)
    assertTrue("REST ring accent must be blue-dominant", rest.ringAccentColor.blue > rest.ringAccentColor.red)

    assertTrue(TimerVisualTheme.CountdownPillContainerColor != work.cardColor)
    assertTrue(TimerVisualTheme.CountdownPillContainerColor != work.canvasColor)
  }

  @Test
  fun `timer notification model builds mode-specific lock-screen actions and retains paused timers`() {
    val wodPreset = TimerPreset("amrap", "AMRAP 10:00", stages = listOf(TimerStageConfig("s1", "AMRAP 10:00", TimerStageType.AMRAP, durationSec = 600)))
    val failWork = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 2, phaseElapsedMs = 25_000L, totalSets = 3, isRunning = true)
    val failWorkModel = buildTimerNotificationModel(ActiveTimerUiState.Failure(failWork, true))!!
    assertEquals("3×Max • Goblet Squat", failWorkModel.title)
    assertEquals("Set 2/3 to failure • 0:25", failWorkModel.content)
    assertEquals(
      listOf(
        TimerNotificationButton(TimerNotificationAction.TOGGLE_PAUSE, "Pause"),
        TimerNotificationButton(TimerNotificationAction.ADVANCE_FAILURE, "Failure -> Rest"),
        TimerNotificationButton(TimerNotificationAction.STOP, "Stop")
      ),
      failWorkModel.actions
    )

    val failRestPaused = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 1, phaseElapsedMs = 30_000L, totalSets = 3, isRunning = false)
    val failRestModel = buildTimerNotificationModel(ActiveTimerUiState.Failure(failRestPaused, false))!!
    assertTrue(failRestModel.content.startsWith("Paused • "))
    assertEquals(
      listOf(
        TimerNotificationButton(TimerNotificationAction.TOGGLE_PAUSE, "Resume"),
        TimerNotificationButton(TimerNotificationAction.ADVANCE_FAILURE, "Skip Rest"),
        TimerNotificationButton(TimerNotificationAction.STOP, "Stop")
      ),
      failRestModel.actions
    )

    val failPrep = FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = -1, phaseElapsedMs = 3_000L, isRunning = true)
    assertEquals("Skip Prep", buildTimerNotificationModel(ActiveTimerUiState.Failure(failPrep, true))!!.actions[1].label)

    val restActive = RestBarSnapshot.compute("Bench Press", totalDurationMs = 120_000L, remainingMs = 90_000L, isRunning = true)
    val restModel = buildTimerNotificationModel(ActiveTimerUiState.NormalRest(restActive, false))!!
    assertEquals("Rest • Bench Press", restModel.title)
    assertEquals("1:30 left", restModel.content)
    assertEquals(
      listOf(
        TimerNotificationButton(TimerNotificationAction.TOGGLE_PAUSE, "Pause"),
        TimerNotificationButton(TimerNotificationAction.ADD_REST_15S, "+15s"),
        TimerNotificationButton(TimerNotificationAction.STOP, "Stop")
      ),
      restModel.actions
    )
    assertTrue(buildTimerNotificationModel(ActiveTimerUiState.NormalRest(restActive.copy(isRunning = false), false))!!.content.startsWith("Paused • "))

    val wodAmrap = TimerRuntimeSnapshot("AMRAP 10:00", ActivePhaseKind.WORK, stageLabel = "AMRAP 10:00", stageType = TimerStageType.AMRAP, displaySeconds = 300, manualCounter = 4, isRunning = true)
    val wodAmrapModel = buildTimerNotificationModel(ActiveTimerUiState.Wod(wodPreset, wodAmrap, true, null, true))!!
    assertEquals("5:00 • 4 rds", wodAmrapModel.content)
    assertEquals(TimerNotificationButton(TimerNotificationAction.WOD_INCREMENT_ROUND, "+1 Rd"), wodAmrapModel.actions[1])
    assertEquals(TimerNotificationButton(TimerNotificationAction.WOD_NEXT_STAGE, "Next"), buildTimerNotificationModel(ActiveTimerUiState.Wod(wodPreset, wodAmrap.copy(phaseKind = ActivePhaseKind.PREP), true, null, true))!!.actions[1])

    val wodForTimePaused = TimerRuntimeSnapshot("For Time", ActivePhaseKind.WORK, stageLabel = "Finisher", stageType = TimerStageType.FOR_TIME, displaySeconds = 95, isRunning = false)
    val wodFtModel = buildTimerNotificationModel(ActiveTimerUiState.Wod(wodPreset, wodForTimePaused, false, null, false))!!
    assertEquals("Paused • 1:35 • For Time", wodFtModel.content)
    assertEquals(listOf("Resume", "Next", "Stop"), wodFtModel.actions.map { it.label })

    val denseActive = DenseBarSnapshot.compute("Back Squat", elapsedMs = 75_000L, totalMinutes = 5, isRunning = true, prepCountdownSec = 10)
    val denseModel = buildTimerNotificationModel(ActiveTimerUiState.Dense(denseActive, true))!!
    assertEquals(listOf(TimerNotificationAction.TOGGLE_PAUSE, TimerNotificationAction.STOP), denseModel.actions.map { it.action })
    assertEquals("Resume", buildTimerNotificationModel(ActiveTimerUiState.Dense(denseActive.copy(isRunning = false), false))!!.actions.first().label)
  }

  @Test
  fun `timer notification model returns null when completed or idle and sanitizes malformed inputs`() {
    val wodPreset = TimerPreset("done", "Done", stages = emptyList())
    assertNull(buildTimerNotificationModel(ActiveTimerUiState.Idle))
    assertNull(buildTimerNotificationModel(ActiveTimerUiState.Dense(DenseBarSnapshot.compute("Back Squat", 300_000L, 5, isRunning = true), true)))
    assertNull(buildTimerNotificationModel(ActiveTimerUiState.Failure(FailureSetBarSnapshot.compute("Goblet Squat", phaseIndex = 5, phaseElapsedMs = 0L, isRunning = false), true)))
    assertNull(buildTimerNotificationModel(ActiveTimerUiState.NormalRest(RestBarSnapshot.compute("Bench Press", 120_000L, 0L, isRunning = false), false)))
    assertNull(buildTimerNotificationModel(ActiveTimerUiState.Wod(wodPreset, TimerRuntimeSnapshot("Done", ActivePhaseKind.COMPLETE, isCompleted = true), true, null, true)))
    assertNull(buildTimerNotificationModel(ActiveTimerUiState.Wod(wodPreset, TimerRuntimeSnapshot("Malformed", ActivePhaseKind.COMPLETE, isCompleted = false), true, null, true)))
    assertNull(buildTimerNotificationModel(ActiveTimerUiState.Dense(DenseBarSnapshot(isVisible = false, isRunning = true), false)))

    val malformedWod = buildTimerNotificationModel(ActiveTimerUiState.Wod(wodPreset, TimerRuntimeSnapshot("", ActivePhaseKind.WORK, stageLabel = " ", stageType = TimerStageType.AMRAP, displaySeconds = -12, manualCounter = -3, isRunning = true), true, null, true))!!
    assertEquals("Workout Timer", malformedWod.title)
    assertEquals("0:00 • 0 rds", malformedWod.content)
    assertTrue(malformedWod.actions.size <= 3)

    assertNull(TimerNotificationAction.fromIntentAction(null))
    assertNull(TimerNotificationAction.fromIntentAction(""))
    assertNull(TimerNotificationAction.fromIntentAction("com.cyril.workouttracker.UNKNOWN"))
    assertEquals(TimerNotificationAction.entries.size, TimerNotificationAction.entries.map { it.intentAction }.toSet().size)
    TimerNotificationAction.entries.forEach { assertEquals(it, TimerNotificationAction.fromIntentAction(it.intentAction)) }
  }

  @Test
  fun `normalizeStandaloneTimerLog prevents blank title from dropping session and HR summary`() {
    val preset = TimerPreset("ft_1", "For Time", stages = listOf(TimerStageConfig("s1", "For Time", TimerStageType.FOR_TIME, durationSec = 600)))
    val blankDraft = TimerEngine.buildLogDraftFromRun(preset, TimerRuntimeSnapshot("For Time", totalWorkoutElapsedSec = 255, isCompleted = true))
      .copy(exerciseName = "   ", isCompleted = false)
    val (cleanTitle, cleanDraft) = TimerEngine.normalizeStandaloneTimerLog("   ", blankDraft)
    assertEquals("Timer Session", cleanTitle)
    assertEquals("Timer Session", cleanDraft.exerciseName)
    assertTrue(cleanDraft.isCompleted)

    val hr = HeartRateSessionSummary(avgHrBpm = 158, peakHrBpm = 182, hrZoneSec = listOf(10, 40, 80, 95, 30))
    val (_, saved) = SessionStateReducer.commitSession(
      seedState(), "sess_timer_blank", "2026-12-05", 50_000L, null, cleanTitle, listOf(cleanDraft), hr
    )!!
    assertEquals("Timer Session", saved.title)
    assertEquals("Timer Session", saved.entries.single().exerciseName)
    assertEquals(255, saved.entries.single().totalDurationSec)
    assertEquals(158, saved.avgHrBpm)
    assertEquals(182, saved.peakHrBpm)

    val (keptTitle, keptDraft) = TimerEngine.normalizeStandaloneTimerLog("Cindy", blankDraft.copy(exerciseName = ""))
    assertEquals("Cindy", keptTitle)
    assertEquals("Cindy", keptDraft.exerciseName)
  }

  @Test
  fun `buildLogDraftFromRun preserves sub-6-second finish precision while keeping clean 0_1-min multiples`() {
    val preset = TimerPreset("ft_prec", "For Time", stages = listOf(TimerStageConfig("s1", "For Time", TimerStageType.FOR_TIME, durationSec = 600)))
    val d255 = TimerEngine.buildLogDraftFromRun(preset, TimerRuntimeSnapshot(preset.name, totalWorkoutElapsedSec = 255, isCompleted = true))
    assertEquals("4.25", d255.durationMinText)
    assertEquals(255, d255.toLoggedEntry("2026-12-05").totalDurationSec)

    val d2 = TimerEngine.buildLogDraftFromRun(preset, TimerRuntimeSnapshot(preset.name, totalWorkoutElapsedSec = 2, isCompleted = true))
    assertEquals("0.03", d2.durationMinText)
    assertEquals(2, d2.toLoggedEntry("2026-12-05").totalDurationSec)

    val d600 = TimerEngine.buildLogDraftFromRun(preset, TimerRuntimeSnapshot(preset.name, totalWorkoutElapsedSec = 600, isCompleted = true))
    assertEquals("10.0", d600.durationMinText)
    assertEquals(600, d600.toLoggedEntry("2026-12-05").totalDurationSec)
  }
}
