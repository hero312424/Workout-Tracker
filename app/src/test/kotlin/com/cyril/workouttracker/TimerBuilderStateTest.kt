package com.cyril.workouttracker

import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.ui.timer.BuilderTab
import com.cyril.workouttracker.ui.timer.TimerBuilderState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerBuilderStateTest {

  private fun tabataPreset(id: String = "preset_abc", name: String = "Tabata", updatedAt: Long = 1_000L) = TimerPreset(
    id = id,
    name = name,
    prepCountdownSec = 10,
    stages = listOf(
      TimerStageConfig("s1", "Intervals 8 × 20s/10s", TimerStageType.INTERVAL, rounds = 8, workSec = 20, restSec = 10)
    ),
    updatedAtEpochMs = updatedAt
  )

  @Test
  fun `in-place update preserves selected ID, stamps updatedAt, and replaces preset without duplicating`() {
    val p1 = tabataPreset(id = "preset_abc", name = "Tabata", updatedAt = 1_000L)
    val p2 = tabataPreset(id = "preset_other", name = "EMOM 5", updatedAt = 1_200L)
    val base = seedState(buildFixtureSeed()).copy(timerPresets = listOf(p1, p2))

    val edited = TimerBuilderState()
      .loadPreset(p1)
      .copy(intRounds = "10")
      .toPreset(
        preserveSelectedId = true,
        existingPresetIds = setOf(p1.id, p2.id),
        nowEpochMs = 5_000L
      )

    assertEquals("preset_abc", edited.id)
    assertEquals("Tabata", edited.name)
    assertEquals(5_000L, edited.updatedAtEpochMs)
    assertEquals(10, edited.stages.single().rounds)
    assertEquals(20, edited.stages.single().workSec)
    assertEquals(10, edited.stages.single().restSec)

    val saved = SessionStateReducer.saveTimerPreset(base, edited, nowEpochMs = 5_000L)
    assertEquals(2, saved.timerPresets.size)
    val stored = saved.timerPresets.single { it.id == "preset_abc" }
    assertEquals(10, stored.stages.single().rounds)
    assertEquals(5_000L, stored.updatedAtEpochMs)

    // Merge parity: newer in-place update wins over stale remote copy in both merge directions without duplicating
    for (merged in listOf(SessionStateReducer.mergeStates(base, saved), SessionStateReducer.mergeStates(saved, base))) {
      assertEquals(2, merged.timerPresets.size)
      assertEquals(10, merged.timerPresets.single { it.id == "preset_abc" }.stages.single().rounds)
      assertEquals(5_000L, merged.timerPresets.single { it.id == "preset_abc" }.updatedAtEpochMs)
    }
  }

  @Test
  fun `save as new generates fresh ID and preserves original preset`() {
    val p1 = tabataPreset(id = "preset_abc", name = "Tabata", updatedAt = 1_000L)
    val base = seedState(buildFixtureSeed()).copy(timerPresets = listOf(p1))

    val cloned = TimerBuilderState()
      .loadPreset(p1)
      .copy(presetName = "Tabata Long", intRounds = "12")
      .toPreset(
        preserveSelectedId = false,
        existingPresetIds = setOf(p1.id),
        nowEpochMs = 6_000L
      )

    assertNotEquals("preset_abc", cloned.id)
    assertTrue(cloned.id.startsWith("preset_"))
    assertEquals("Tabata Long", cloned.name)
    assertEquals(6_000L, cloned.updatedAtEpochMs)
    assertEquals(12, cloned.stages.single().rounds)

    val saved = SessionStateReducer.saveTimerPreset(base, cloned, nowEpochMs = 6_000L)
    assertEquals(2, saved.timerPresets.size)
    assertEquals(8, saved.timerPresets.single { it.id == "preset_abc" }.stages.single().rounds)
    assertEquals(12, saved.timerPresets.single { it.id == cloned.id }.stages.single().rounds)
  }

  @Test
  fun `stale deleted selection, cleared selection, and blank ID fall back to fresh UUID`() {
    val p1 = tabataPreset(id = "preset_abc")
    val loaded = TimerBuilderState().loadPreset(p1)

    // Stale/deleted preset ID not present in existingPresetIds
    val fromDeleted = loaded.toPreset(
      preserveSelectedId = true,
      existingPresetIds = setOf("other_id"),
      nowEpochMs = 7_000L
    )
    assertNotEquals("preset_abc", fromDeleted.id)
    assertTrue(fromDeleted.id.startsWith("preset_"))
    assertEquals(7_000L, fromDeleted.updatedAtEpochMs)

    // Deselected state (selectedPresetId == null)
    val fromCleared = loaded.copy(selectedPresetId = null).toPreset(
      preserveSelectedId = true,
      existingPresetIds = setOf("preset_abc"),
      nowEpochMs = 7_500L
    )
    assertNotEquals("preset_abc", fromCleared.id)
    assertTrue(fromCleared.id.startsWith("preset_"))

    // Adversarial blank selectedPresetId
    val fromBlank = loaded.copy(selectedPresetId = "   ").toPreset(
      preserveSelectedId = true,
      existingPresetIds = setOf("   "),
      nowEpochMs = 7_600L
    )
    assertNotEquals("   ", fromBlank.id)
    assertTrue(fromBlank.id.startsWith("preset_"))

    // Omitting existingPresetIds (emptySet, e.g. Start Timer) keeps valid selectedPresetId
    val forStart = loaded.toPreset(preserveSelectedId = true, nowEpochMs = 8_000L)
    assertEquals("preset_abc", forStart.id)
    assertEquals(8_000L, forStart.updatedAtEpochMs)
  }

  @Test
  fun `combined preset round-trip update and malformed numeric inputs clamp safely`() {
    val combined = TimerPreset(
      id = "preset_combo",
      name = "WOD Mix",
      prepCountdownSec = 15,
      stages = listOf(
        TimerStageConfig("c1", "EMOM 5×60s", TimerStageType.EMOM, rounds = 5, intervalSec = 60),
        TimerStageConfig("c2", "Rest", TimerStageType.TRANSITION_REST, durationSec = 45),
        TimerStageConfig("c3", "AMRAP 8m", TimerStageType.AMRAP, durationSec = 480)
      ),
      updatedAtEpochMs = 2_000L
    )

    val loadedCombined = TimerBuilderState().loadPreset(combined)
    assertEquals(BuilderTab.COMBINED, loadedCombined.tab)
    val updatedCombined = loadedCombined.copy(
      prepSec = "999",
      combinedStages = loadedCombined.combinedStages.dropLast(1)
    ).toPreset(preserveSelectedId = true, existingPresetIds = setOf("preset_combo"), nowEpochMs = 9_000L)
    assertEquals("preset_combo", updatedCombined.id)
    assertEquals(60, updatedCombined.prepCountdownSec)
    assertEquals(2, updatedCombined.stages.size)

    // Malformed strings fall back / clamp safely and blank name uses generated label
    val malformed = TimerBuilderState(
      selectedPresetId = null,
      tab = BuilderTab.INTERVALS,
      prepSec = "-5",
      presetName = "   ",
      intRounds = "not-a-num",
      intWork = "0",
      intRest = "-10"
    ).toPreset(preserveSelectedId = false, nowEpochMs = 9_500L)
    assertEquals(0, malformed.prepCountdownSec)
    assertEquals(8, malformed.stages.single().rounds)
    assertEquals(5, malformed.stages.single().workSec)
    assertEquals(90, malformed.stages.single().restSec)
    assertTrue(malformed.name.startsWith("Intervals"))
  }

  @Test
  fun `loading non-6-second FOR_TIME and AMRAP presets preserves exact seconds on round-trip`() {
    val forTime45 = TimerPreset(
      id = "ft_45",
      name = "Sprint Cap",
      stages = listOf(TimerStageConfig("s1", "For Time", TimerStageType.FOR_TIME, durationSec = 45))
    )
    val loadedFt = TimerBuilderState().loadPreset(forTime45)
    assertEquals("0.75", loadedFt.forTimeCapMin)
    assertEquals(45, loadedFt.toPreset(preserveSelectedId = true).stages.single().durationSec)

    val amrap255 = TimerPreset(
      id = "amrap_255",
      name = "AMRAP 4:15",
      stages = listOf(TimerStageConfig("s1", "AMRAP", TimerStageType.AMRAP, durationSec = 255))
    )
    val loadedAmrap = TimerBuilderState().loadPreset(amrap255)
    assertEquals("4.25", loadedAmrap.amrapMin)
    assertEquals(255, loadedAmrap.toPreset(preserveSelectedId = true).stages.single().durationSec)
  }

  @Test
  fun `tabata shortcut and combined stage reorder duplicate and 12-stage cap behave deterministically`() {
    val tabataBuilder = TimerBuilderState(tab = BuilderTab.EMOM, presetName = "My Tabata").applyTabataDefaults()
    assertEquals(BuilderTab.INTERVALS, tabataBuilder.tab)
    assertEquals("8", tabataBuilder.intRounds)
    assertEquals("20", tabataBuilder.intWork)
    assertEquals("10", tabataBuilder.intRest)
    val tabataPreset = tabataBuilder.toPreset()
    assertEquals("My Tabata", tabataPreset.name)
    assertEquals(8, tabataPreset.stages.single().rounds)
    assertEquals(20, tabataPreset.stages.single().workSec)
    assertEquals(10, tabataPreset.stages.single().restSec)

    val s1 = TimerStageConfig("s1", "EMOM 5m", TimerStageType.EMOM, rounds = 5, intervalSec = 60)
    val s2 = TimerStageConfig("s2", "Rest", TimerStageType.TRANSITION_REST, durationSec = 60)
    val twoStage = TimerBuilderState(tab = BuilderTab.COMBINED, combinedStages = listOf(s1, s2))
    assertEquals(360, twoStage.totalCombinedDurationSec())

    val withTabata = twoStage.addTabataStage()
    assertEquals(3, withTabata.combinedStages.size)
    val added = withTabata.combinedStages.last()
    assertEquals(TimerStageType.INTERVAL, added.type)
    assertEquals("Tabata", added.label)
    assertEquals(8, added.rounds)
    assertEquals(20, added.workSec)
    assertEquals(10, added.restSec)
    assertEquals(360 + 230, withTabata.totalCombinedDurationSec())

    // Reorder & out-of-bounds no-ops
    val moved = twoStage.moveStage(1, -1)
    assertEquals(listOf("s2", "s1"), moved.combinedStages.map { it.id })
    assertEquals(twoStage.combinedStages, twoStage.moveStage(0, -1).combinedStages)
    assertEquals(twoStage.combinedStages, twoStage.moveStage(1, 1).combinedStages)
    assertEquals(twoStage.combinedStages, twoStage.moveStage(-1, 1).combinedStages)
    assertEquals(twoStage.combinedStages, twoStage.moveStage(9, -1).combinedStages)

    // Duplicate preserves config with fresh ID and inserts right after source
    val duplicated = moved.duplicateStage(0)
    assertEquals(3, duplicated.combinedStages.size)
    assertEquals("Rest", duplicated.combinedStages[1].label)
    assertEquals(60, duplicated.combinedStages[1].durationSec)
    assertNotEquals(duplicated.combinedStages[0].id, duplicated.combinedStages[1].id)
    assertEquals(moved.combinedStages, moved.duplicateStage(-1).combinedStages)

    // Cap at 12 stages for both addTabataStage and duplicateStage
    var capped = twoStage
    repeat(15) { capped = capped.addTabataStage() }
    assertEquals(TimerBuilderState.MAX_COMBINED_STAGES, capped.combinedStages.size)
    assertEquals(TimerBuilderState.MAX_COMBINED_STAGES, capped.duplicateStage(0).combinedStages.size)
  }
}
