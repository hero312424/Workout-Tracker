package com.cyril.workouttracker

import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.LinkedTimerOrigin
import com.cyril.workouttracker.timer.SoundCueType
import com.cyril.workouttracker.timer.TimerNotificationAction
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import kotlinx.coroutines.Job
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
  fun `incrementManualRound on paused AMRAP WOD updates counter and invokes serviceSync`() {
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
      assertEquals(1, after.snapshot.manualCounter)
      assertEquals(syncsBefore + 1, syncCount)
    } finally {
      WorkoutTimerCoordinator.resetForTest()
    }
  }
}
