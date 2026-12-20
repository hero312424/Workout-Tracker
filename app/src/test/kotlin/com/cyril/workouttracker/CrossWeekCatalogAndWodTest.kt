package com.cyril.workouttracker

import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.EmomMode
import com.cyril.workouttracker.data.ExerciseCatalog
import com.cyril.workouttracker.data.ExerciseProgressionAnalyzer
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.WodMovement
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.data.formatSecondsToMinutesText
import com.cyril.workouttracker.timer.TimerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossWeekCatalogAndWodTest {

  @Test
  fun crossWeekCanonicalLinkingHydratesWeekBAndUnifiesHistory() {
    val weekASession = WorkoutSession(
      id = "s_week_a",
      dateIso = "2026-12-01",
      completedAtEpochMs = 1_000L,
      sourceSlotId = "A_1",
      title = "Week A Lower",
      entries = listOf(
        LoggedEntry(
          itemId = "a_1_back_squat_1111",
          exerciseName = "Back Squat",
          kind = BlockKind.STRENGTH,
          setMode = SetMode.NORMAL,
          setsCompleted = 4,
          repsCompleted = "5",
          weightKg = "100",
          difficultyNote = "Felt fast",
          progressionSignal = ProgressionSignal.PLUS,
          loggedDateIso = "2026-12-01"
        )
      )
    )
    val weekBItem = TemplateItem(
      id = "b_1_back_squat_9999",
      exerciseName = "  back  squat ",
      kind = BlockKind.STRENGTH,
      defaultSetMode = SetMode.NORMAL,
      defaultSets = 3,
      defaultReps = "5"
    )
    val weekBTemplate = DayTemplate(
      slotId = "B_1",
      week = WeekParity.B,
      dayOfWeek = 1,
      title = "Week B Lower",
      items = listOf(weekBItem)
    )
    val state = PersistedAppState(
      settings = AppSettings(weightStepKg = 2.5, repStep = 1),
      templates = mapOf("B_1" to weekBTemplate),
      sessions = listOf(weekASession),
      latestByItem = SessionStateReducer.recomputeLatestByItem(emptyMap(), listOf(weekASession))
    )

    val drafts = WorkoutDraftBuilder.buildDrafts(
      template = weekBTemplate,
      timeMode = WorkoutTimeMode.FULL,
      latestByItem = state.latestByItem,
      weightStepKg = state.settings.weightStepKg,
      repStep = state.settings.repStep,
      sessions = state.sessions,
      seedBaselines = state.seedBaselines
    )

    assertEquals(1, drafts.size)
    assertEquals("102.5", drafts.first().weightText)
    assertEquals("3", drafts.first().setsText)

    val resolvedLatest = ExerciseCatalog.resolveLatestEntry(weekBItem.id, weekBItem.exerciseName, weekBItem.kind, state)
    assertNotNull(resolvedLatest)
    assertEquals("Felt fast", resolvedLatest?.difficultyNote)

    assertEquals(
      1,
      ExerciseProgressionAnalyzer.countForItem(state.sessions, weekBItem.id, weekBItem.exerciseName, BlockKind.STRENGTH)
    )
    val summary = ExerciseProgressionAnalyzer.analyzeForItem(
      state.sessions, weekBItem.id, weekBItem.exerciseName, BlockKind.STRENGTH
    )
    assertEquals(1, summary.count)
    assertEquals("100 kg", summary.latestMetricLabel)
  }

  @Test
  fun wodAndQuickKbLogsNeverOverwriteStrengthBaseline() {
    val strengthSession = WorkoutSession(
      id = "s_str",
      dateIso = "2026-12-01",
      completedAtEpochMs = 1_000L,
      title = "Strength",
      entries = listOf(
        LoggedEntry(
          itemId = "a_1_back_squat",
          exerciseName = "Back Squat",
          kind = BlockKind.STRENGTH,
          setMode = SetMode.NORMAL,
          setsCompleted = 3,
          repsCompleted = "5",
          weightKg = "100",
          progressionSignal = ProgressionSignal.PLUS,
          loggedDateIso = "2026-12-01"
        )
      )
    )
    val wodConfig = WodConfig(
      format = WodFormat.EMOM,
      emomMode = EmomMode.ALL_PER_INTERVAL,
      rounds = 10,
      intervalSec = 60,
      movements = listOf(WodMovement("m1", "Back Squat", reps = "5", weightKg = "40"))
    )
    val wodAndKbSession = WorkoutSession(
      id = "s_wod_kb",
      dateIso = "2026-12-02",
      completedAtEpochMs = 2_000L,
      title = "Metcon + KB",
      entries = listOf(
        LoggedEntry(
          itemId = "a_2_emom_metcon",
          exerciseName = "Back Squat",
          kind = BlockKind.WOD,
          wodConfig = wodConfig,
          loggedDateIso = "2026-12-02"
        ),
        LoggedEntry(
          itemId = "kb_back_squat",
          exerciseName = "Back Squat",
          kind = BlockKind.STRENGTH,
          setMode = SetMode.THREE_X_MAX,
          setsCompleted = 3,
          repsCompleted = "12",
          weightKg = "24",
          progressionSignal = ProgressionSignal.MINUS,
          loggedDateIso = "2026-12-02"
        )
      )
    )
    val state = PersistedAppState(
      sessions = listOf(wodAndKbSession, strengthSession),
      latestByItem = SessionStateReducer.recomputeLatestByItem(emptyMap(), listOf(strengthSession, wodAndKbSession))
    )

    val strengthTemplate = DayTemplate(
      slotId = "B_1",
      week = WeekParity.B,
      dayOfWeek = 1,
      title = "Week B",
      items = listOf(
        TemplateItem("b_1_back_squat", "Back Squat", BlockKind.STRENGTH, defaultSets = 3, defaultReps = "5"),
        TemplateItem(
          id = "b_2_emom_metcon",
          exerciseName = "Back Squat",
          kind = BlockKind.WOD,
          wodConfig = WodConfig(
            format = WodFormat.EMOM,
            rounds = 10,
            intervalSec = 60,
            movements = listOf(WodMovement("m1", "Back Squat", reps = "5", weightKg = ""))
          )
        )
      )
    )

    val drafts = WorkoutDraftBuilder.buildDrafts(
      template = strengthTemplate,
      timeMode = WorkoutTimeMode.FULL,
      latestByItem = state.latestByItem,
      sessions = state.sessions,
      seedBaselines = state.seedBaselines
    )

    assertEquals("102.5", drafts[0].weightText)
    assertEquals("40", drafts[1].wodConfig?.movements?.firstOrNull()?.weightKg)
    assertEquals("24", ExerciseCatalog.resolveLatestEntry("kb_back_squat", "Back Squat", BlockKind.STRENGTH, state)?.weightKg)
  }

  @Test
  fun exerciseCatalogRanksActiveDraftsThenRecentSessionsThenAlphabeticalTemplatesAndFilters() {
    val state = PersistedAppState(
      templates = mapOf(
        "A_1" to DayTemplate(
          slotId = "A_1",
          week = WeekParity.A,
          dayOfWeek = 1,
          title = "Upper",
          items = listOf(
            TemplateItem("i1", "Pull-Up", BlockKind.STRENGTH),
            TemplateItem("i2", "Front Squat", BlockKind.STRENGTH),
            TemplateItem("i3", "   ", BlockKind.STRENGTH)
          ),
          archivedItems = listOf(TemplateItem("i4", "Back Squat", BlockKind.STRENGTH))
        )
      ),
      sessions = listOf(
        WorkoutSession(
          id = "s1",
          dateIso = "2026-12-10",
          completedAtEpochMs = 5_000L,
          title = "Pull",
          entries = listOf(
            LoggedEntry("e1", "Deadlift", BlockKind.STRENGTH),
            LoggedEntry("e2", "  ring   dip ", BlockKind.STRENGTH)
          )
        )
      )
    )
    val activeDrafts = listOf(
      DraftEntryInput(itemId = "d1", exerciseName = "Ring Dip", kind = BlockKind.STRENGTH)
    )

    val catalog = ExerciseCatalog.buildCatalog(state, activeDrafts)
    assertEquals(
      listOf("Ring Dip", "Deadlift", "Back Squat", "Front Squat", "Pull-Up"),
      catalog.map { it.displayName }
    )

    val squatMatches = ExerciseCatalog.filterCatalog(catalog, "squat")
    assertEquals(listOf("Back Squat", "Front Squat"), squatMatches.map { it.displayName })
    assertEquals(catalog, ExerciseCatalog.filterCatalog(catalog, "   "))
  }

  @Test
  fun wodEmomAllPerIntervalAndAlternatingStationMathAndGrouping() {
    val allEmomDraft = DraftEntryInput(
      itemId = "w_all",
      exerciseName = "Squat + DL EMOM",
      kind = BlockKind.WOD,
      wodConfig = WodConfig(
        format = WodFormat.EMOM,
        emomMode = EmomMode.ALL_PER_INTERVAL,
        rounds = 10,
        intervalSec = 60,
        movements = listOf(
          WodMovement("m1", "Squats", reps = "5"),
          WodMovement("m2", "Deadlifts", reps = "5")
        )
      )
    )
    val allPreset = TimerEngine.buildPresetFromWodDraft(allEmomDraft, prepCountdownSec = 0)
    val round1All = TimerEngine.evaluate(allPreset, elapsedMs = 1_000L, isRunning = true)
    val round6All = TimerEngine.evaluate(allPreset, elapsedMs = 5 * 60_000L + 1_000L, isRunning = true)
    assertEquals(listOf("5 Squats", "5 Deadlifts"), round1All.activeMovementLines)
    assertEquals(listOf("5 Squats", "5 Deadlifts"), round6All.activeMovementLines)

    val altEmomDraft = DraftEntryInput(
      itemId = "w_alt",
      exerciseName = "3-Station EMOM",
      kind = BlockKind.WOD,
      wodConfig = WodConfig(
        format = WodFormat.EMOM,
        emomMode = EmomMode.ALTERNATING,
        rounds = 12,
        intervalSec = 60,
        movements = listOf(
          WodMovement("m1", "Back Squat", reps = "5", weightKg = "60", stationIndex = 0),
          WodMovement("m1b", "Box Jump", reps = "6", stationIndex = 0),
          WodMovement("m2", "DL", reps = "5", stationIndex = 1),
          WodMovement("m3", "Pushups", reps = "15", stationIndex = 2)
        )
      )
    )
    val altPreset = TimerEngine.buildPresetFromWodDraft(altEmomDraft, prepCountdownSec = 0)
    val r1 = TimerEngine.evaluate(altPreset, elapsedMs = 1_000L, isRunning = true)
    val r3 = TimerEngine.evaluate(altPreset, elapsedMs = 2 * 60_000L + 1_000L, isRunning = true)
    val r4 = TimerEngine.evaluate(altPreset, elapsedMs = 3 * 60_000L + 1_000L, isRunning = true)

    assertEquals(listOf("A: 5 Back Squat @ 60kg", "A: 6 Box Jump"), r1.activeMovementLines)
    assertEquals(listOf("B: 5 DL"), r1.nextMovementLines)
    assertEquals(listOf("C: 15 Pushups"), r3.activeMovementLines)
    assertEquals(listOf("A: 5 Back Squat @ 60kg", "A: 6 Box Jump"), r3.nextMovementLines)
    assertEquals(listOf("A: 5 Back Squat @ 60kg", "A: 6 Box Jump"), r4.activeMovementLines)
  }

  @Test
  fun wodForTimeAmrapAndMalformedEmptyWodTimerRoundTrip() {
    val amrapDraft = DraftEntryInput(
      itemId = "w_amrap",
      exerciseName = "Cindy Variant",
      kind = BlockKind.WOD,
      wodConfig = WodConfig(
        format = WodFormat.AMRAP,
        durationSec = 600,
        movements = listOf(
          WodMovement("m1", "Pull-Up", reps = "5"),
          WodMovement("m2", "Push-Up", reps = "10", weightKg = "10")
        )
      )
    )
    val amrapPreset = TimerEngine.buildPresetFromWodDraft(amrapDraft, prepCountdownSec = 0)
    assertEquals(TimerStageType.AMRAP, amrapPreset.stages.first().type)
    val completedSnap = TimerEngine.evaluate(amrapPreset, elapsedMs = 600_000L, isRunning = false, manualCounter = 11)
    val runDraft = TimerEngine.buildLogDraftFromRun(amrapPreset, completedSnap)
      .copy(difficultyNote = "Paced steady", progressionSignal = ProgressionSignal.PLUS)
    val merged = TimerEngine.mergeRunIntoLinkedDraft(amrapDraft, runDraft)

    assertEquals(BlockKind.WOD, merged.kind)
    assertEquals("11", merged.wodCompletedRoundsText)
    assertEquals("10.0", merged.durationMinText)
    assertEquals("10", merged.wodConfig?.movements?.get(1)?.weightKg)
    assertEquals("Paced steady", merged.difficultyNote)
    assertEquals(ProgressionSignal.PLUS, merged.progressionSignal)

    // Adversarial malformed WOD: 0 movements + invalid negative values
    val malformedDraft = DraftEntryInput(
      itemId = "w_bad",
      exerciseName = "",
      kind = BlockKind.WOD,
      wodConfig = WodConfig(
        format = WodFormat.FOR_TIME,
        rounds = -3,
        intervalSec = 0,
        timeCapSec = -10,
        durationSec = 2,
        movements = emptyList()
      )
    )
    val malformedPreset = TimerEngine.buildPresetFromWodDraft(malformedDraft, prepCountdownSec = 0)
    val snap = TimerEngine.evaluate(malformedPreset, elapsedMs = 5_000L, isRunning = true)
    assertEquals(1, snap.totalRounds)
    assertTrue(snap.activeMovementLines.isEmpty())
    assertFalse(snap.isCompleted)
  }

  @Test
  fun templateArchiveAndWtencRoundTripWithLegacyBackwardsCompat() {
    val activeItem = TemplateItem("a_1_sq", "Back Squat", BlockKind.STRENGTH, defaultSets = 3)
    val archivedItem = TemplateItem("a_1_dl", "Deadlift", BlockKind.STRENGTH, defaultSets = 3)
    val wodItem = TemplateItem(
      id = "a_1_wod",
      exerciseName = "Friday EMOM",
      kind = BlockKind.WOD,
      wodConfig = WodConfig(
        format = WodFormat.EMOM,
        emomMode = EmomMode.ALTERNATING,
        rounds = 8,
        intervalSec = 60,
        movements = listOf(WodMovement("m1", "Burpees", reps = "10", stationIndex = 0))
      )
    )
    val template = DayTemplate(
      slotId = "A_1",
      week = WeekParity.A,
      dayOfWeek = 1,
      title = "Day 1",
      items = listOf(activeItem, wodItem),
      archivedItems = listOf(archivedItem),
      updatedAtEpochMs = 5_000L
    )
    val drafts = WorkoutDraftBuilder.buildDrafts(template, WorkoutTimeMode.FULL, emptyMap())
    assertEquals(listOf("a_1_sq", "a_1_wod"), drafts.map { it.itemId })

    val restoredTemplate = template.copy(items = template.items + archivedItem, archivedItems = emptyList())
    val restoredDrafts = WorkoutDraftBuilder.buildDrafts(restoredTemplate, WorkoutTimeMode.FULL, emptyMap())
    assertEquals(3, restoredDrafts.size)

    val wodSession = WorkoutSession(
      id = "s_wod",
      dateIso = "2026-12-12",
      completedAtEpochMs = 9_000L,
      title = "Day 1",
      entries = listOf(
        LoggedEntry(
          itemId = "a_1_wod",
          exerciseName = "Friday EMOM",
          kind = BlockKind.WOD,
          wodConfig = wodItem.wodConfig,
          wodCompletedRounds = 8,
          totalDurationSec = 480,
          loggedDateIso = "2026-12-12"
        )
      )
    )
    val state = PersistedAppState(
      templates = mapOf("A_1" to template),
      sessions = listOf(wodSession)
    )
    val encrypted = VaultCrypto.encryptState(state, "test-passphrase-123")
    val decrypted = VaultCrypto.decryptState(encrypted, "test-passphrase-123")
    assertEquals(1, decrypted.templates["A_1"]?.archivedItems?.size)
    assertEquals("Deadlift", decrypted.templates["A_1"]?.archivedItems?.first()?.exerciseName)
    assertEquals(BlockKind.WOD, decrypted.sessions.first().entries.first().kind)
    assertEquals(8, decrypted.sessions.first().entries.first().wodCompletedRounds)

    // Legacy v1 JSON lacking wodConfig and archivedItems deserializes cleanly and merges
    val legacyJson = """{"seededVersion":1,"templates":{"A_1":{"slotId":"A_1","week":"A","dayOfWeek":1,"title":"Old","items":[],"updatedAtEpochMs":1000}},"sessions":[]}"""
    val legacyState = SessionStateReducer.parseImportJson(legacyJson)
    val merged = SessionStateReducer.mergeStates(legacyState, decrypted)
    assertEquals(1, merged.templates["A_1"]?.archivedItems?.size)
    assertEquals(1, merged.sessions.size)
    assertTrue(SessionStateReducer.exportCsv(merged).contains("Alt EMOM"))
  }

  @Test
  fun adHocDraftPrefillsCrossWeekProgressionAndHistorySearchIsolatesWodFromStrength() {
    val strengthSession = WorkoutSession(
      id = "s_str",
      dateIso = "2026-12-01",
      completedAtEpochMs = 1_000L,
      title = "Lower A",
      entries = listOf(
        LoggedEntry(
          itemId = "a_1_back_squat",
          exerciseName = "Back Squat",
          kind = BlockKind.STRENGTH,
          setMode = SetMode.NORMAL,
          setsCompleted = 3,
          repsCompleted = "5",
          weightKg = "100",
          progressionSignal = ProgressionSignal.PLUS,
          loggedDateIso = "2026-12-01"
        )
      )
    )
    val wodSession = WorkoutSession(
      id = "s_wod",
      dateIso = "2026-12-02",
      completedAtEpochMs = 2_000L,
      title = "Metcon",
      entries = listOf(
        LoggedEntry(
          itemId = "a_2_wod",
          exerciseName = "Back Squat",
          kind = BlockKind.WOD,
          wodConfig = WodConfig(
            format = WodFormat.EMOM,
            rounds = 8,
            intervalSec = 60,
            movements = listOf(WodMovement("m1", "Back Squat", reps = "5", weightKg = "40"))
          ),
          loggedDateIso = "2026-12-02"
        )
      )
    )
    val state = PersistedAppState(
      settings = AppSettings(weightStepKg = 2.5, repStep = 1),
      sessions = listOf(wodSession, strengthSession),
      latestByItem = SessionStateReducer.recomputeLatestByItem(emptyMap(), listOf(strengthSession, wodSession))
    )

    val adHocStrength = WorkoutDraftBuilder.createAdHocDraftEntry("Back Squat", BlockKind.STRENGTH, SetMode.NORMAL, state = state)
    assertEquals("102.5", adHocStrength.weightText)
    assertEquals("5", adHocStrength.repsText)
    assertTrue(adHocStrength.isCompleted)

    val adHocWod = WorkoutDraftBuilder.createAdHocDraftEntry(
      name = "Back Squat",
      kind = BlockKind.WOD,
      setMode = SetMode.NORMAL,
      wodConfig = WodConfig(movements = listOf(WodMovement("m1", "Back Squat", reps = "5", weightKg = ""))),
      state = state
    )
    assertEquals("40", adHocWod.wodConfig?.movements?.firstOrNull()?.weightKg)

    // Catalog upgrades WOD-named key to non-WOD when a standard movement shares the name
    val catalog = ExerciseCatalog.buildCatalog(state)
    assertEquals(BlockKind.STRENGTH, catalog.first { it.key == "back squat" }.lastKind)

    // History search isolates Strength from WOD even with double spaces in query
    val searchSummary = ExerciseProgressionAnalyzer.analyzeForSearchQuery(state.sessions, "  back   squat ")
    assertNotNull(searchSummary)
    assertEquals(BlockKind.STRENGTH, searchSummary?.kind)
    assertEquals(1, searchSummary?.count)
    assertEquals("100 kg", searchSummary?.latestMetricLabel)

    // Decimal minutes formatting preserves half-minute AMRAP/cap durations
    assertEquals("7.5", formatSecondsToMinutesText(450))
    assertEquals("0.5", formatSecondsToMinutesText(30))
  }
}
