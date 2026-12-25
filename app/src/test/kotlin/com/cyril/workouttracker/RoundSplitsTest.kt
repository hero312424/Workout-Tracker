package com.cyril.workouttracker

import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.hr.HeartRateMonitorCoordinator
import com.cyril.workouttracker.timer.ActivePhaseKind
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.RoundSplits
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoundSplitsTest {
  private fun wod(name: String, format: WodFormat, splits: List<Int>, rounds: Int? = splits.size, dur: Int? = splits.sum(), hr: List<Int> = emptyList()) =
    LoggedEntry("i", name, BlockKind.WOD, wodConfig = WodConfig(format = format), wodCompletedRounds = rounds, totalDurationSec = dur, roundSplitsSec = splits, roundAvgHrBpm = hr)

  private fun sessions(vararg e: LoggedEntry) = listOf(WorkoutSession("s", "2026-01-01", 1L, title = "t", entries = e.toList()))

  @Test
  fun `ghost picks best matching run by canonical name and format, ignoring splitless and other formats`() {
    val s = sessions(
      wod("Fran", WodFormat.FOR_TIME, listOf(70, 80)),
      wod("  fran ", WodFormat.FOR_TIME, listOf(60, 70)),
      wod("Fran", WodFormat.AMRAP, listOf(10, 10)),
      wod("Fran", WodFormat.FOR_TIME, emptyList())
    )
    assertEquals(listOf(60, 130), RoundSplits.bestGhostCumulativeSec(s, "FRAN", WodFormat.FOR_TIME))
    assertEquals(emptyList<Int>(), RoundSplits.bestGhostCumulativeSec(s, "Cindy", WodFormat.FOR_TIME))
    assertEquals(emptyList<Int>(), RoundSplits.bestGhostCumulativeSec(s, "", WodFormat.FOR_TIME))
    assertEquals(emptyList<Int>(), RoundSplits.bestGhostCumulativeSec(s, "Fran", null))
  }

  @Test
  fun `AMRAP ghost prefers most rounds`() {
    val s = sessions(wod("Cindy", WodFormat.AMRAP, listOf(60, 60), dur = 1200), wod("Cindy", WodFormat.AMRAP, listOf(50, 50, 50), dur = 1200))
    assertEquals(listOf(50, 100, 150), RoundSplits.bestGhostCumulativeSec(s, "Cindy", WodFormat.AMRAP))
  }

  @Test
  fun `ghost delta is null without rounds or beyond ghost`() {
    assertNull(RoundSplits.ghostDeltaSec(emptyList(), listOf(60)))
    assertNull(RoundSplits.ghostDeltaSec(listOf(60, 120), listOf(60)))
  }

  @Test
  fun `history line shows splits, hr and fade, or splits only without strap`() {
    assertEquals("R1 1:12 (152 bpm) · R2 1:18 (161 bpm) · Fade +8%", RoundSplits.historyLine(wod("F", WodFormat.FOR_TIME, listOf(72, 78), hr = listOf(152, 161))))
    assertEquals("R1 1:12 · R2 1:18 · Fade +8%", RoundSplits.historyLine(wod("F", WodFormat.FOR_TIME, listOf(72, 78))))
    assertEquals("R1 1:12", RoundSplits.historyLine(wod("F", WodFormat.FOR_TIME, listOf(72))))
    assertNull(RoundSplits.historyLine(wod("F", WodFormat.FOR_TIME, emptyList())))
  }

  @Test
  fun `WOD with 10s prep ignores round taps and resting HR during prep and measures splits from GO`() {
    var nowMs = 1_000L
    WorkoutTimerCoordinator.resetForTest(clock = { nowMs }, cueSink = { _, _ -> }, serviceSync = { }, jobFactory = { Job() })
    try {
      val ft = TimerPreset("ft_prep", "FT", prepCountdownSec = 10, stages = listOf(TimerStageConfig("s1", "For Time", TimerStageType.FOR_TIME, durationSec = 900)))
      HeartRateMonitorCoordinator.resetSessionHr()
      WorkoutTimerCoordinator.startWodPreset(null, ft, isStandalone = false, ghostCumSec = listOf(60, 130))

      // State 1: During 10s Get Ready countdown, +1 Rd tap is ignored and resting HR is discarded on GO
      HeartRateMonitorCoordinator.recordSessionHrForTest(105, 1_000L, 190)
      nowMs += 4_000L
      WorkoutTimerCoordinator.stepTick()
      WorkoutTimerCoordinator.incrementManualRound()
      val duringPrep = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod
      assertEquals(ActivePhaseKind.PREP, duringPrep.snapshot.phaseKind)
      assertEquals(0, duringPrep.snapshot.manualCounter)
      assertEquals(emptyList<Int>(), duringPrep.roundCumSec)

      // State 2: Cross 10s prep -> WORK, then tap +1 Rd at 1:00 and 2:10 workout time
      nowMs += 6_000L
      WorkoutTimerCoordinator.stepTick()
      HeartRateMonitorCoordinator.recordSessionHrForTest(155, 12_000L, 190)
      nowMs += 60_000L
      WorkoutTimerCoordinator.stepTick()
      WorkoutTimerCoordinator.incrementManualRound()
      HeartRateMonitorCoordinator.recordSessionHrForTest(168, 80_000L, 190)
      nowMs += 70_000L
      WorkoutTimerCoordinator.stepTick()
      WorkoutTimerCoordinator.incrementManualRound()

      val afterRounds = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod
      assertEquals(2, afterRounds.snapshot.manualCounter)
      assertEquals(listOf(60, 130), afterRounds.roundCumSec)
      assertEquals(listOf(60, 70), RoundSplits.splitsFromCumulative(afterRounds.roundCumSec))
      assertEquals(listOf(155, 168), afterRounds.roundAvgHrBpm)
      assertEquals(0, RoundSplits.ghostDeltaSec(afterRounds.roundCumSec, afterRounds.ghostCumSec))
    } finally {
      HeartRateMonitorCoordinator.resetSessionHr()
      WorkoutTimerCoordinator.resetForTest()
    }
  }

  @Test
  fun `For Time Finish auto-appends final lap split only when N minus 1 splits were tapped`() {
    var nowMs = 1_000L
    WorkoutTimerCoordinator.resetForTest(clock = { nowMs }, cueSink = { _, _ -> }, serviceSync = { }, jobFactory = { Job() })
    try {
      val ft3 = TimerPreset(
        "ft_3r", "Helen", prepCountdownSec = 10,
        stages = listOf(TimerStageConfig("s1", "3R For Time", TimerStageType.FOR_TIME, rounds = 3, durationSec = 900, wodConfig = WodConfig(format = WodFormat.FOR_TIME, rounds = 3, timeCapSec = 900)))
      )
      // State 1: 2 intermediate taps (60s, 125s) + Finish at 185s -> appends final R3 split (185s) & HR
      HeartRateMonitorCoordinator.resetSessionHr()
      WorkoutTimerCoordinator.startWodPreset(null, ft3, isStandalone = false)
      nowMs += 10_000L; WorkoutTimerCoordinator.stepTick()
      HeartRateMonitorCoordinator.recordSessionHrForTest(150, 20_000L, 190)
      nowMs += 60_000L; WorkoutTimerCoordinator.incrementManualRound()
      HeartRateMonitorCoordinator.recordSessionHrForTest(162, 90_000L, 190)
      nowMs += 65_000L; WorkoutTimerCoordinator.incrementManualRound()
      HeartRateMonitorCoordinator.recordSessionHrForTest(174, 150_000L, 190)
      nowMs += 60_000L; WorkoutTimerCoordinator.finishCurrentStageEarly(null)
      val autoDone = WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod
      assertEquals(3, autoDone.snapshot.manualCounter)
      assertEquals(listOf(60, 70 - 5, 60), RoundSplits.splitsFromCumulative(autoDone.roundCumSec))
      assertEquals(listOf(150, 162, 174), autoDone.roundAvgHrBpm)

      // State 2: 0 intermediate taps + Finish -> no phantom split
      WorkoutTimerCoordinator.startWodPreset(null, ft3, isStandalone = false)
      nowMs += 55_000L; WorkoutTimerCoordinator.finishCurrentStageEarly(null)
      assertEquals(emptyList<Int>(), (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).roundCumSec)

      // State 3: All 3 rounds already tapped before Finish -> no duplicate 4th split
      WorkoutTimerCoordinator.startWodPreset(null, ft3, isStandalone = false)
      nowMs += 10_000L; WorkoutTimerCoordinator.stepTick()
      repeat(3) { nowMs += 40_000L; WorkoutTimerCoordinator.incrementManualRound() }
      nowMs += 5_000L; WorkoutTimerCoordinator.finishCurrentStageEarly(null)
      assertEquals(listOf(40, 80, 120), (WorkoutTimerCoordinator.timerState.value as ActiveTimerUiState.Wod).roundCumSec)
    } finally {
      HeartRateMonitorCoordinator.resetSessionHr()
      WorkoutTimerCoordinator.resetForTest()
    }
  }
}
