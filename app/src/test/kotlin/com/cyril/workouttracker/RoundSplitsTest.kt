package com.cyril.workouttracker

import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.timer.RoundSplits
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
}
