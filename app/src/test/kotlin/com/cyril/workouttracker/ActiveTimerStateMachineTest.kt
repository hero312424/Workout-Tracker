package com.cyril.workouttracker

import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.hr.HeartRateSessionSummary
import com.cyril.workouttracker.timer.ActivePhaseKind
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.LinkedTimerOrigin
import com.cyril.workouttracker.timer.LiveTimerAdjuster
import com.cyril.workouttracker.hr.HeartRateMonitorCoordinator
import com.cyril.workouttracker.timer.RoundSplits
import com.cyril.workouttracker.timer.SoundCuePlayer
import com.cyril.workouttracker.timer.SoundCueType
import com.cyril.workouttracker.timer.TimerEngine
import com.cyril.workouttracker.timer.TimerNotificationAction
import com.cyril.workouttracker.timer.TimerRuntimeSnapshot
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveTimerStateMachineTest {

  private fun withCoordinatorHarness(block: (clock: () -> Long, advanceClock: (Long) -> Unit, cues: MutableList<SoundCueType>, jobs: MutableList<Job>) -> Unit) {
    var nowMs = 10_000L
    val cues = mutableListOf<SoundCueType>()
    val jobs = mutableListOf<Job>()
    WorkoutTimerCoordinator.resetForTest(
      clock = { nowMs },
      cueSink = { _, cue -> cues += cue },
      serviceSync = { },
      jobFactory = { Job().also { jobs += it } }
    )
    try {
      block({ nowMs }, { delta -> nowMs += delta }, cues, jobs)
    } finally {
      WorkoutTimerCoordinator.resetForTest()
    }
  }

  @Test
  fun `atomic cross-mode handoffs guarantee single active state single ticker and clean dismiss to Idle`() =
    withCoordinatorHarness { _, advanceClock, _, jobs ->
      assertEquals(ActiveTimerUiState.Idle, WorkoutTimerCoordinator.timerState.value)
      assertFalse(WorkoutTimerCoordinator.hasAnyRunningTimer)
      assertFalse(WorkoutTimerCoordinator.hasAnyActiveUncompletedTimer)
      WorkoutTimerCoordinator.expandFullScreenTimer()
      assertEquals(ActiveTimerUiState.Idle, WorkoutTimerCoordinator.timerState.value)
      assertFalse(WorkoutTimerCoordinator.handleNotificationAction(null, TimerNotificationAction.STOP.intentAction))

      val preset = TimerPreset("p1", "Intervals", prepCountdownSec = 10, stages = listOf(TimerStageConfig("s1", "8x30/90", TimerStageType.INTERVAL, rounds = 8, workSec = 30, restSec = 90)))
      val origin = LinkedTimerOrigin("2026-12-09|A_2|FULL", "a2_int", "Intervals", "250", "Crisp", ProgressionSignal.PLUS)
      WorkoutTimerCoordinator.startWodPreset(null, preset, isStandalone = false, origin = origin)

      val wodState = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod
      assertTrue(wodState.isFullScreenOpen && wodState.isRunning && !wodState.isCompleted)
      assertEquals(origin, wodState.linkedOrigin)
      assertEquals(1, jobs.count { it.isActive })

      // Cross-mode mutators for non-active modes are safe no-ops
      WorkoutTimerCoordinator.togglePauseDense(null)
      WorkoutTimerCoordinator.advanceFailurePhase(null)
      WorkoutTimerCoordinator.dismissDense(null)
      assertTrue(WorkoutTimerCoordinator.timerState.value is ActiveTimerUiState.Wod)

      // Atomic handoff Wod -> NormalRest clears preset/origin, opens minimized, cancels prior tickJob
      WorkoutTimerCoordinator.startNormalRestBar(null, "Bench Press", durationSec = 90)
      val restState = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.NormalRest
      assertFalse(restState.isFullScreenOpen)
      assertTrue(restState.isRunning)
      assertEquals(90, restState.snapshot.remainingSeconds)
      assertFalse(jobs[0].isActive)
      assertEquals(1, jobs.count { it.isActive })

      // Expand, adjust via notification action, then dismiss -> Idle
      WorkoutTimerCoordinator.expandFullScreenTimer()
      assertTrue(WorkoutTimerCoordinator.timerState.value.isFullScreenOpen)
      advanceClock(10_000L)
      assertTrue(WorkoutTimerCoordinator.handleNotificationAction(null, TimerNotificationAction.ADD_REST_15S.intentAction))
      assertEquals(95, (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.NormalRest).snapshot.remainingSeconds)
      WorkoutTimerCoordinator.stopAndClearWod(null) // wrong mode: safe no-op
      assertTrue(WorkoutTimerCoordinator.timerState.value is ActiveTimerUiState.NormalRest)

      WorkoutTimerCoordinator.dismissNormalRestBar(null)
      assertEquals(ActiveTimerUiState.Idle, WorkoutTimerCoordinator.timerState.value)
      assertEquals(0, jobs.count { it.isActive })
    }

  @Test
  fun `dense pause handoff to failure and advance to final set completes with stopped ticker`() =
    withCoordinatorHarness { _, advanceClock, _, jobs ->
      WorkoutTimerCoordinator.startDense5D(null, "Back Squat", totalMinutes = 5, prepCountdownSec = 10)
      assertTrue((WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Dense).isRunning)
      assertEquals(1, jobs.count { it.isActive })

      advanceClock(15_000L)
      assertTrue(WorkoutTimerCoordinator.stepTick())
      WorkoutTimerCoordinator.togglePauseDense(null)
      val pausedDense = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Dense
      assertFalse(pausedDense.isRunning)
      assertTrue(WorkoutTimerCoordinator.hasAnyActiveUncompletedTimer)
      assertEquals(0, jobs.count { it.isActive })

      // Advancing clock while paused does not tick
      advanceClock(60_000L)
      assertFalse(WorkoutTimerCoordinator.stepTick())

      // Atomic handoff Dense (paused) -> Failure (2 sets) and advance through Prep -> Set 1 -> Rest -> Set 2 -> Done
      WorkoutTimerCoordinator.startFailure3xMax(null, "Goblet Squat", totalSets = 2, restDurationSec = 60, prepCountdownSec = 10)
      assertTrue((WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Failure).snapshot.isPrepPhase)
      assertEquals(1, jobs.count { it.isActive })

      repeat(4) { WorkoutTimerCoordinator.advanceFailurePhase(null) }
      val doneFailure = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Failure
      assertTrue(doneFailure.snapshot.isCompleted && doneFailure.isCompleted)
      assertFalse(doneFailure.isRunning)
      assertFalse(WorkoutTimerCoordinator.hasAnyActiveUncompletedTimer)
      assertEquals(0, jobs.count { it.isActive })

      // Further mutators on completed Failure are no-ops, STOP dismisses to Idle
      WorkoutTimerCoordinator.togglePauseFailure(null)
      WorkoutTimerCoordinator.advanceFailurePhase(null)
      assertTrue(WorkoutTimerCoordinator.timerState.value is ActiveTimerUiState.Failure)
      assertTrue(WorkoutTimerCoordinator.handleNotificationAction(null, TimerNotificationAction.STOP.intentAction))
      assertEquals(ActiveTimerUiState.Idle, WorkoutTimerCoordinator.timerState.value)
    }

  @Test
  fun `malformed inputs clamp safely rest reopens on +15s after completion and invalid actions are rejected`() =
    withCoordinatorHarness { _, advanceClock, cues, jobs ->
      WorkoutTimerCoordinator.startDense5D(null, "Edge", totalMinutes = 0, prepCountdownSec = -5)
      val clampedDense = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Dense
      assertEquals(1, clampedDense.snapshot.totalMinutes)
      assertFalse(clampedDense.snapshot.isPrepPhase)
      assertEquals(SoundCueType.HIGH_BEEP, cues.last())

      advanceClock(60_000L)
      assertFalse(WorkoutTimerCoordinator.stepTick())
      assertTrue(WorkoutTimerCoordinator.timerState.value.isCompleted)
      assertEquals(0, jobs.count { it.isActive })

      // Rest with negative duration clamps to 1s, completes on tick, ignores -15s, reopens on +15s
      WorkoutTimerCoordinator.startNormalRestBar(null, "Rest Edge", durationSec = -10)
      assertEquals(1, (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.NormalRest).snapshot.remainingSeconds)
      advanceClock(1_000L)
      assertFalse(WorkoutTimerCoordinator.stepTick())
      assertTrue(WorkoutTimerCoordinator.timerState.value.isCompleted)
      WorkoutTimerCoordinator.adjustNormalRestBy(-15)
      assertTrue(WorkoutTimerCoordinator.timerState.value.isCompleted)
      WorkoutTimerCoordinator.adjustNormalRestBy(15)
      val reopened = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.NormalRest
      assertTrue(reopened.isRunning && !reopened.isCompleted && reopened.snapshot.remainingSeconds == 15)
      assertEquals(1, jobs.count { it.isActive })

      // Malformed empty-stage WOD + unknown notification action do not crash or mutate state
      WorkoutTimerCoordinator.startWodPreset(null, TimerPreset("empty", "Empty", prepCountdownSec = 0, stages = emptyList()))
      WorkoutTimerCoordinator.finishCurrentStageEarly(null)
      assertFalse(WorkoutTimerCoordinator.handleNotificationAction(null, "com.cyril.workouttracker.INVALID"))
    }

  @Test
  fun `incrementManualRound on paused AMRAP WOD is ignored`() {
    var syncCount = 0
    WorkoutTimerCoordinator.resetForTest(
      clock = { 10_000L },
      cueSink = { _, _ -> },
      serviceSync = { syncCount++ },
      jobFactory = { Job() }
    )
    try {
      val amrap = TimerPreset("amrap1", "AMRAP 10", prepCountdownSec = 0, stages = listOf(TimerStageConfig("s1", "AMRAP 10:00", TimerStageType.AMRAP, durationSec = 600)))
      WorkoutTimerCoordinator.startWodPreset(null, amrap)
      WorkoutTimerCoordinator.togglePauseWod(null)
      assertFalse((WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).isRunning)
      val syncsBefore = syncCount

      WorkoutTimerCoordinator.incrementManualRound()

      val after = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod
      assertFalse(after.isRunning)
      assertEquals(0, after.snapshot.manualCounter)
      assertTrue(after.roundCumSec.isEmpty())
      assertEquals(syncsBefore, syncCount)
    } finally {
      WorkoutTimerCoordinator.resetForTest()
    }
  }

  @Test
  fun `chained WOD notification Next emits STAGE_TRANSITION across stages and FINISH_BEEP on last stage`() =
    withCoordinatorHarness { _, advanceClock, cues, _ ->
      val chained = TimerPreset(
        id = "mix_1",
        name = "Mix",
        prepCountdownSec = 10,
        stages = listOf(
          TimerStageConfig("s1", "EMOM", TimerStageType.EMOM, rounds = 2, intervalSec = 60),
          TimerStageConfig("s2", "Tabata", TimerStageType.INTERVAL, rounds = 8, workSec = 20, restSec = 10)
        )
      )
      WorkoutTimerCoordinator.startWodPreset(null, chained)
      // Skip prep -> enters stage 0 with HIGH_BEEP
      assertTrue(WorkoutTimerCoordinator.handleNotificationAction(null, TimerNotificationAction.WOD_NEXT_STAGE.intentAction))
      assertEquals(0, (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).snapshot.stageIndex)
      assertEquals(SoundCueType.HIGH_BEEP, cues.last())

      // Advance 5s into stage 0 then skip to stage 1 -> STAGE_TRANSITION
      advanceClock(5_000L)
      assertTrue(WorkoutTimerCoordinator.handleNotificationAction(null, TimerNotificationAction.WOD_NEXT_STAGE.intentAction))
      assertEquals(1, (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).snapshot.stageIndex)
      assertEquals(SoundCueType.STAGE_TRANSITION, cues.last())

      // Skip final stage -> FINISH_BEEP + completed
      advanceClock(5_000L)
      assertTrue(WorkoutTimerCoordinator.handleNotificationAction(null, TimerNotificationAction.WOD_NEXT_STAGE.intentAction))
      assertTrue((WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).isCompleted)
      assertEquals(SoundCueType.FINISH_BEEP, cues.last())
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

  @Test
  fun `chained stage transition and halfway cues fire accurately and skip short or uncapped stages`() {
    val chained = TimerPreset(
      id = "chain_cues",
      name = "EMOM -> Tabata",
      prepCountdownSec = 10,
      stages = listOf(
        TimerStageConfig("s1", "EMOM 2m", TimerStageType.EMOM, rounds = 2, intervalSec = 60),
        TimerStageConfig("s2", "Tabata", TimerStageType.INTERVAL, rounds = 8, workSec = 20, restSec = 10)
      )
    )
    assertEquals(
      SoundCueType.HIGH_BEEP,
      TimerEngine.detectCueBetween(
        TimerEngine.evaluate(chained, 9_900L, true),
        TimerEngine.evaluate(chained, 10_100L, true)
      )
    )
    assertEquals(
      SoundCueType.STAGE_TRANSITION,
      TimerEngine.detectCueBetween(
        TimerEngine.evaluate(chained, 129_900L, true),
        TimerEngine.evaluate(chained, 130_100L, true)
      )
    )

    val amrap10 = TimerPreset("amrap10", "AMRAP 10", prepCountdownSec = 0, stages = listOf(TimerStageConfig("s1", "AMRAP 10", TimerStageType.AMRAP, durationSec = 600)))
    val beforeHalf = TimerEngine.evaluate(amrap10, 299_900L, true)
    val atHalf = TimerEngine.evaluate(amrap10, 300_100L, true)
    val afterHalf = TimerEngine.evaluate(amrap10, 300_200L, true)
    assertEquals(SoundCueType.HALFWAY, TimerEngine.detectCueBetween(beforeHalf, atHalf))
    assertEquals(SoundCueType.NONE, TimerEngine.detectCueBetween(atHalf, afterHalf))

    val forTime4 = TimerPreset("ft4", "For Time 4m", prepCountdownSec = 0, stages = listOf(TimerStageConfig("s1", "FT 4m", TimerStageType.FOR_TIME, durationSec = 240)))
    assertEquals(
      SoundCueType.HALFWAY,
      TimerEngine.detectCueBetween(
        TimerEngine.evaluate(forTime4, 119_900L, true),
        TimerEngine.evaluate(forTime4, 120_100L, true)
      )
    )

    val shortAmrap = TimerPreset("amrap60", "AMRAP 1m", prepCountdownSec = 0, stages = listOf(TimerStageConfig("s1", "AMRAP 1m", TimerStageType.AMRAP, durationSec = 60)))
    assertEquals(
      SoundCueType.NONE,
      TimerEngine.detectCueBetween(
        TimerEngine.evaluate(shortAmrap, 29_900L, true),
        TimerEngine.evaluate(shortAmrap, 30_100L, true)
      )
    )
    val uncappedFt = TimerPreset("ft0", "For Time", prepCountdownSec = 0, stages = listOf(TimerStageConfig("s1", "FT", TimerStageType.FOR_TIME, durationSec = 0)))
    assertEquals(
      SoundCueType.HIGH_BEEP,
      TimerEngine.detectCueBetween(
        TimerEngine.evaluate(uncappedFt, 1_799_900L, true),
        TimerEngine.evaluate(uncappedFt, 1_800_100L, true)
      )
    )
  }

  @Test
  fun `halfway and stage transition PCM buffers synthesize cleanly and audio focus always abandons`() {
    val leadSamples = (SoundCuePlayer.SAMPLE_RATE * 20) / 1000
    val tailSamples = (SoundCuePlayer.SAMPLE_RATE * 160) / 1000
    listOf(SoundCueType.HALFWAY, SoundCueType.STAGE_TRANSITION).forEach { cue ->
      val pcm = SoundCuePlayer.synthesizeCuePcm(cue)
      assertTrue(pcm.isNotEmpty())
      assertTrue((0 until leadSamples).all { pcm[it] == 0.toShort() })
      assertTrue(((pcm.size - tailSamples) until pcm.size).all { pcm[it] == 0.toShort() })
      val peak = pcm.maxOf { abs(it.toInt()) }
      assertTrue("Peak $peak must be audible and unclipped", peak in 20_001 until Short.MAX_VALUE.toInt())
    }

    var reqCount = 0
    var abandonCount = 0
    runBlocking {
      SoundCuePlayer.runWithAudioFocus(request = { reqCount++ }, abandon = { abandonCount++ }) { }
      assertEquals(1, reqCount)
      assertEquals(1, abandonCount)

      val thrown = runCatching {
        SoundCuePlayer.runWithAudioFocus(request = { reqCount++ }, abandon = { abandonCount++ }) {
          error("AudioTrack failure")
        }
      }
      assertTrue(thrown.isFailure)
      assertEquals(2, reqCount)
      assertEquals(2, abandonCount)

      val cancelled = runCatching {
        SoundCuePlayer.runWithAudioFocus(request = { reqCount++ }, abandon = { abandonCount++ }) {
          throw CancellationException("superseded")
        }
      }
      assertTrue(cancelled.exceptionOrNull() is CancellationException)
      assertEquals(3, reqCount)
      assertEquals(3, abandonCount)

      // Pre-cancelled coroutine must never acquire or abandon focus
      val preCancelled = runCatching {
        runBlocking {
          cancel()
          SoundCuePlayer.runWithAudioFocus(request = { reqCount++ }, abandon = { abandonCount++ }) { }
        }
      }
      assertTrue(preCancelled.exceptionOrNull() is CancellationException)
      assertEquals(3, reqCount)
      assertEquals(3, abandonCount)
    }
  }

  @Test
  fun `live in-place Dense 5D and Failure 3xMax cadence and round adjustment preserves phase and clamps edges`() {
    var nowMs = 1_000L
    val cues = mutableListOf<SoundCueType>()
    WorkoutTimerCoordinator.resetForTest(
      clock = { nowMs },
      cueSink = { _, cue -> cues += cue },
      serviceSync = { },
      jobFactory = { Job() }
    )
    try {
      WorkoutTimerCoordinator.startDense5D(null, "RDL", totalMinutes = 5, prepCountdownSec = 0, intervalSec = 60)
      nowMs += 80_000L
      WorkoutTimerCoordinator.stepTick()
      val before = (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Dense).snapshot
      assertEquals(2, before.currentMinuteNumber)
      assertEquals(40, before.secondsRemainingInMinute)

      val adjusted = WorkoutTimerCoordinator.adjustDenseLive(null, deltaRounds = 1, deltaIntervalSec = 15)!!
      assertEquals(2, adjusted.snapshot.currentMinuteNumber)
      assertEquals(6, adjusted.snapshot.totalMinutes)
      assertEquals(75, adjusted.snapshot.intervalSec)
      assertEquals(55, adjusted.snapshot.secondsRemainingInMinute)

      cues.clear()
      nowMs += 44_000L
      WorkoutTimerCoordinator.stepTick()
      nowMs += 1_000L
      WorkoutTimerCoordinator.stepTick()
      assertTrue("Expected TEN_SEC_WARNING at 65s into 75s round, got $cues", SoundCueType.TEN_SEC_WARNING in cues)

      cues.clear()
      val completed = WorkoutTimerCoordinator.updateDenseConfig(null, totalMinutes = 1, intervalSec = 75)!!
      assertTrue(completed.isCompleted)
      assertEquals(listOf(SoundCueType.FINISH_BEEP), cues)

      cues.clear()
      WorkoutTimerCoordinator.startFailure3xMax(null, "KB Swings", totalSets = 3, restDurationSec = 60, prepCountdownSec = 0)
      WorkoutTimerCoordinator.advanceFailurePhase(null)
      nowMs += 20_000L
      WorkoutTimerCoordinator.stepTick()
      val beforeFail = (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Failure).snapshot
      assertTrue(beforeFail.isRestPhase)
      assertEquals(40, beforeFail.displaySeconds)

      val adjFail = WorkoutTimerCoordinator.adjustFailureLive(null, deltaSets = 1, deltaRestSec = -15)!!
      assertEquals(4, adjFail.snapshot.totalSets)
      assertEquals(45, adjFail.snapshot.restDurationSec)
      assertEquals(25, adjFail.snapshot.displaySeconds)

      val clampedFail = WorkoutTimerCoordinator.updateFailureConfig(null, totalSets = 99, restDurationSec = -50)!!
      assertEquals(12, clampedFail.snapshot.totalSets)
      assertEquals(15, clampedFail.snapshot.restDurationSec)
    } finally {
      WorkoutTimerCoordinator.resetForTest()
    }
  }

  @Test
  fun `live in-place EMOM and INTERVAL mutation preserves round and syncs bidirectionally with draft`() {
    var nowMs = 5_000L
    WorkoutTimerCoordinator.resetForTest(
      clock = { nowMs },
      cueSink = { _, _ -> },
      serviceSync = { },
      jobFactory = { Job() }
    )
    try {
      val emomPreset = TimerPreset(
        id = "linked_emom", name = "EMOM", prepCountdownSec = 0,
        stages = listOf(TimerStageConfig("s1", "EMOM 10 × 1:00", TimerStageType.EMOM, rounds = 10, intervalSec = 60))
      )
      val emomOrigin = LinkedTimerOrigin("2026-11-16|A_1|FULL", "wod_1", "EMOM")
      WorkoutTimerCoordinator.startWodPreset(null, emomPreset, isStandalone = false, origin = emomOrigin)
      nowMs += 135_000L
      WorkoutTimerCoordinator.stepTick()
      val beforeEmom = (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).snapshot
      assertEquals(3, beforeEmom.currentRound)
      assertEquals(45, beforeEmom.displaySeconds)

      val updatedEmom = WorkoutTimerCoordinator.updateWodActiveStage(null) {
        LiveTimerAdjuster.refreshStageLabel(it.copy(rounds = 12, intervalSec = 75))
      }!!
      assertEquals(3, updatedEmom.snapshot.currentRound)
      assertEquals(12, updatedEmom.snapshot.totalRounds)
      assertEquals(60, updatedEmom.snapshot.displaySeconds)
      assertEquals(12, updatedEmom.preset.stages[0].rounds)
      assertEquals(75, updatedEmom.preset.stages[0].intervalSec)

      val intervalDraft = DraftEntryInput(
        itemId = "a2_int", exerciseName = "Airbike", kind = BlockKind.INTERVAL,
        intervalsText = "8", workSecText = "30", restSecText = "90"
      )
      val intPreset = TimerEngine.buildPresetFromIntervalDraft(intervalDraft, prepCountdownSec = 0)
      val intOrigin = LinkedTimerOrigin("2026-11-17|A_2|FULL", "a2_int", "Airbike")
      WorkoutTimerCoordinator.startWodPreset(null, intPreset, isStandalone = false, origin = intOrigin)
      nowMs += 180_000L
      WorkoutTimerCoordinator.stepTick()
      val beforeInt = (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).snapshot
      assertEquals(ActivePhaseKind.REST, beforeInt.phaseKind)
      assertEquals(2, beforeInt.currentRound)
      assertEquals(60, beforeInt.displaySeconds)

      val updatedInt = WorkoutTimerCoordinator.updateWodActiveStage(null) { stage ->
        val nextWork = LiveTimerAdjuster.stepDurationSec(stage.workSec, true, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC)
        val nextRest = LiveTimerAdjuster.stepDurationSec(stage.restSec, false, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC)
        LiveTimerAdjuster.refreshStageLabel(stage.copy(workSec = nextWork, restSec = nextRest))
      }!!
      assertEquals(ActivePhaseKind.REST, updatedInt.snapshot.phaseKind)
      assertEquals(2, updatedInt.snapshot.currentRound)
      assertEquals(45, updatedInt.snapshot.displaySeconds)

      nowMs += 45_000L
      WorkoutTimerCoordinator.stepTick()
      val round3Work = (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).snapshot
      assertEquals(ActivePhaseKind.WORK, round3Work.phaseKind)
      assertEquals(3, round3Work.currentRound)
      assertEquals(35, round3Work.displaySeconds)

      val syncedDraft = LiveTimerAdjuster.applyActiveTimerToDraft(intervalDraft, updatedInt)
      assertEquals("35", syncedDraft.workSecText)
      assertEquals("75", syncedDraft.restSecText)

      assertEquals(60, LiveTimerAdjuster.stepDurationSec(45, true, 5))
      assertEquals(45, LiveTimerAdjuster.stepDurationSec(60, false, 5))
      assertEquals(5, LiveTimerAdjuster.stepDurationSec(5, false, 5))
      assertEquals(0, LiveTimerAdjuster.stepDurationSec(0, false, 0))
    } finally {
      WorkoutTimerCoordinator.resetForTest()
    }
  }

  @Test
  fun `non-timing draft edit preserves notification-adjusted NormalRest while timing edit updates it`() {
    var nowMs = 1_000L
    WorkoutTimerCoordinator.resetForTest(
      clock = { nowMs },
      cueSink = { _, _ -> },
      serviceSync = { },
      jobFactory = { Job() }
    )
    try {
      val draftKey = "2026-11-16|A_1|FULL"
      val initialDraft = DraftEntryInput(
        itemId = "a1_bench", exerciseName = "Bench Press", kind = BlockKind.STRENGTH,
        setsText = "3", repsText = "8", weightText = "80", restSecText = "60"
      )
      WorkoutTimerCoordinator.startNormalRestBar(null, "Bench Press", durationSec = 60, origin = LinkedTimerOrigin(draftKey, "a1_bench", "Bench Press"))
      WorkoutTimerCoordinator.adjustNormalRestBy(15)
      assertEquals(75, (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.NormalRest).targetDurationSec)

      // Editing weight only must NOT revert the notification-adjusted 75s rest target back to 60s
      val weightEdited = initialDraft.copy(weightText = "82.5")
      LiveTimerAdjuster.syncDraftToActiveTimer(null, draftKey, weightEdited, globalNormalRestSec = 120, previous = initialDraft)
      assertEquals(75, (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.NormalRest).targetDurationSec)

      // Explicitly editing restSecText DOES update the active linked timer
      val restEdited = weightEdited.copy(restSecText = "90")
      LiveTimerAdjuster.syncDraftToActiveTimer(null, draftKey, restEdited, globalNormalRestSec = 120, previous = weightEdited)
      assertEquals(90, (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.NormalRest).targetDurationSec)
    } finally {
      WorkoutTimerCoordinator.resetForTest()
    }
  }

  @Test
  fun `round taps record splits and ghost delta and HR averages per round`() =
    withCoordinatorHarness { _, advanceClock, _, _ ->
      val ft = TimerPreset("ft1", "FT", prepCountdownSec = 0, stages = listOf(TimerStageConfig("s1", "For Time", TimerStageType.FOR_TIME, durationSec = 900)))
      HeartRateMonitorCoordinator.resetSessionHr()
      WorkoutTimerCoordinator.startWodPreset(null, ft, isStandalone = false, ghostCumSec = listOf(65, 130))
      HeartRateMonitorCoordinator.recordSessionHrForTest(150, 1_000L, 190)
      advanceClock(60_000L)
      WorkoutTimerCoordinator.incrementManualRound()
      HeartRateMonitorCoordinator.recordSessionHrForTest(165, 2_000L, 190)
      advanceClock(70_000L)
      WorkoutTimerCoordinator.incrementManualRound()
      val st = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod
      assertEquals(listOf(60, 130), st.roundCumSec)
      assertEquals(listOf(60, 70), RoundSplits.splitsFromCumulative(st.roundCumSec))
      assertEquals(listOf(150, 165), st.roundAvgHrBpm)
      assertEquals(0, RoundSplits.ghostDeltaSec(st.roundCumSec, st.ghostCumSec))
      assertEquals(-5, RoundSplits.ghostDeltaSec(listOf(60), st.ghostCumSec))
      assertEquals(10, RoundSplits.ghostDeltaSec(listOf(75), st.ghostCumSec))
      HeartRateMonitorCoordinator.resetSessionHr()
    }

  @Test
  fun `same-second round taps stay at least 1 s apart and no HR sensor yields zero averages`() =
    withCoordinatorHarness { _, advanceClock, _, _ ->
      val ft = TimerPreset("ft2", "FT", prepCountdownSec = 0, stages = listOf(TimerStageConfig("s1", "For Time", TimerStageType.FOR_TIME, durationSec = 900)))
      HeartRateMonitorCoordinator.resetSessionHr()
      WorkoutTimerCoordinator.startWodPreset(null, ft, isStandalone = false)
      advanceClock(5_000L)
      WorkoutTimerCoordinator.incrementManualRound()
      WorkoutTimerCoordinator.incrementManualRound()
      val st = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod
      assertEquals(listOf(5, 6), st.roundCumSec)
      assertEquals(listOf(0, 0), st.roundAvgHrBpm)
    }
}
