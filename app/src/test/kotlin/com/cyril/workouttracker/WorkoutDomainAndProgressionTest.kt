package com.cyril.workouttracker

import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DateSlotOverride
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.ExerciseProgressionAnalyzer
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionMetricKind
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SeedTemplates
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetLogHelper
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.TemplateQuickImportParser
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WeekScheduleCalculator
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.data.parseDurationToSeconds
import com.cyril.workouttracker.data.parseMinutesToSeconds
import com.cyril.workouttracker.timer.LiveTimerAdjuster
import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutDomainAndProgressionTest {

  @Test
  fun `week schedule alternates A and B every Monday and supports flipping cycle parity`() {
    val anchor = "2026-11-16"
    assertEquals(WeekParity.A, WeekScheduleCalculator.parityForDate(LocalDate.parse("2026-11-16"), anchor))
    assertEquals(WeekParity.A, WeekScheduleCalculator.parityForDate(LocalDate.parse("2026-11-22"), anchor))
    assertEquals(WeekParity.B, WeekScheduleCalculator.parityForDate(LocalDate.parse("2026-11-23"), anchor))
    assertEquals(WeekParity.B, WeekScheduleCalculator.parityForDate(LocalDate.parse("2026-11-29"), anchor))
    assertEquals(WeekParity.A, WeekScheduleCalculator.parityForDate(LocalDate.parse("2026-11-30"), anchor))
    assertEquals(WeekParity.B, WeekScheduleCalculator.parityForDate(LocalDate.parse("2026-11-09"), anchor))

    val shifted = WeekScheduleCalculator.anchorForDesiredParity(LocalDate.parse("2026-11-25"), anchor, WeekParity.A)
    assertEquals(WeekParity.A, WeekScheduleCalculator.parityForDate(LocalDate.parse("2026-11-25"), shifted))
    assertEquals(WeekParity.B, WeekScheduleCalculator.parityForDate(LocalDate.parse("2026-11-30"), shifted))
  }

  @Test
  fun `partial workout commit updates only completed items and preserves skipped baselines`() {
    val seed = buildFixtureSeed()
    val initialState = seedState(seed)
    val monA = seed.templates.getValue("A_1")
    val drafts = monA.items.map { item ->
      when (item.exerciseName) {
        "Foot Juggling" -> DraftEntryInput(item.id, item.exerciseName, item.kind, isCompleted = true)
        "Back Squat" -> strengthDraft(item.id, item.exerciseName, SetMode.DENSE, "5", "(10, 1, 3)", "106.5", ProgressionSignal.EQUAL, note = "Heavy last min")
        else -> DraftEntryInput(item.id, item.exerciseName, item.kind, isCompleted = false, weightText = "999", progressionSignal = ProgressionSignal.MINUS)
      }
    }

    val (afterSave, savedSession) = SessionStateReducer.commitSession(initialState, "s_partial_1", "2026-11-16", 1_700_000_000_000L, "A_1", "Monday A", drafts)!!
    assertEquals(2, savedSession.entries.size)

    val backSquatId = monA.items.first { it.exerciseName == "Back Squat" }.id
    val goodMorningId = monA.items.first { it.exerciseName == "Seated Good Mornings" }.id
    assertEquals("106.5", afterSave.latestByItem.getValue(backSquatId).weightKg)
    assertEquals(ProgressionSignal.EQUAL, afterSave.latestByItem.getValue(backSquatId).progressionSignal)
    assertEquals("60", afterSave.latestByItem.getValue(goodMorningId).weightKg)
    assertEquals(ProgressionSignal.PLUS, afterSave.latestByItem.getValue(goodMorningId).progressionSignal)

    val afterDelete = SessionStateReducer.deleteSession(afterSave, "s_partial_1", nowEpochMs = 1_700_000_005_000L)
    assertEquals("104", afterDelete.latestByItem.getValue(backSquatId).weightKg)
    assertEquals(ProgressionSignal.PLUS, afterDelete.latestByItem.getValue(backSquatId).progressionSignal)
    assertEquals(1_700_000_005_000L, afterDelete.deletedSessionIds["s_partial_1"])
  }

  @Test
  fun `quick import parser handles skill items, normal sets, hyphenated names, and 5D dense lines`() {
    val items = TemplateQuickImportParser.parseLines(
      slotId = "A_1",
      rawMultiline = """
        Foot Juggling
        ATG Split Squat — 5D ×3 @ 50, +
        Cossack Squat — 2×10 @ 40, +
        Pull-Up — 5D ×5
        Step-Up
        Pull-Up - 3×8
      """.trimIndent()
    )
    assertEquals(6, items.size)
    assertEquals(BlockKind.SKILL_PREP, items[0].kind)
    assertEquals(SetMode.DENSE, items[1].defaultSetMode)
    assertEquals(5, items[1].defaultSets)
    assertEquals(SetMode.NORMAL, items[2].defaultSetMode)
    assertEquals(2, items[2].defaultSets)
    assertEquals("Pull-Up", items[3].exerciseName)
    assertEquals(SetMode.DENSE, items[3].defaultSetMode)
    assertEquals("5", items[3].defaultReps)
    assertEquals("Step-Up", items[4].exerciseName)
    assertEquals(BlockKind.SKILL_PREP, items[4].kind)
    assertEquals("Pull-Up", items[5].exerciseName)
    assertEquals(3, items[5].defaultSets)
    assertEquals("8", items[5].defaultReps)
  }

  @Test
  fun `clean seed contains 14 empty Week A-B day slots zero baselines and 4 starter timer presets`() {
    val clean = SeedTemplates.buildCleanSeed()
    assertEquals(14, clean.templates.size)
    assertTrue(clean.templates.values.all { it.items.isEmpty() && it.updatedAtEpochMs == 0L })
    assertTrue(clean.baselines.isEmpty())
    assertEquals(4, clean.timerPresets.size)
    assertEquals("Monday A", clean.templates.getValue("A_1").title)
    assertEquals("Friday B", clean.templates.getValue("B_5").title)
  }

  @Test
  fun `per-date slot overrides apply only to target date and reset automatically on subsequent weeks`() {
    val anchor = "2026-11-16"
    val overrides = mapOf(
      "2026-11-24" to DateSlotOverride("2026-11-24", "A_1", 100L),
      "2026-11-28" to DateSlotOverride("2026-11-28", "B_5", 200L)
    )

    assertEquals("A_1", WeekScheduleCalculator.effectiveSlotForDate(LocalDate.parse("2026-11-24"), anchor, overrides))
    assertTrue(WeekScheduleCalculator.hasActiveOverride(LocalDate.parse("2026-11-24"), anchor, overrides))
    assertEquals("B_5", WeekScheduleCalculator.effectiveSlotForDate(LocalDate.parse("2026-11-28"), anchor, overrides))
    assertEquals("A_2", WeekScheduleCalculator.effectiveSlotForDate(LocalDate.parse("2026-12-01"), anchor, overrides))
    assertFalse(WeekScheduleCalculator.hasActiveOverride(LocalDate.parse("2026-12-01"), anchor, overrides))
    assertEquals("B_2", WeekScheduleCalculator.effectiveSlotForDate(LocalDate.parse("2026-12-08"), anchor, overrides))

    val merged = SessionStateReducer.mergeStates(
      PersistedAppState(dateSlotOverrides = overrides),
      PersistedAppState(dateSlotOverrides = mapOf("2026-11-24" to DateSlotOverride("2026-11-24", "", 500L)))
    )
    assertEquals("B_2", WeekScheduleCalculator.effectiveSlotForDate(LocalDate.parse("2026-11-24"), anchor, merged.dateSlotOverrides))
    assertFalse(WeekScheduleCalculator.hasActiveOverride(LocalDate.parse("2026-11-24"), anchor, merged.dateSlotOverrides))
  }

  @Test
  fun `half sets mode halves only normal strength sets leaves intervals and 5D untouched and restores full sets next session`() {
    val state = seedState()
    val lowerA = state.templates.getValue("A_1")
    val halfDrafts = WorkoutDraftBuilder.buildDrafts(lowerA, WorkoutTimeMode.HALF_SETS, state.latestByItem)

    val cossackHalf = halfDrafts.first { it.exerciseName == "Cossack Squat" }
    val backSquatHalf = halfDrafts.first { it.exerciseName == "Back Squat" }
    assertEquals("1", cossackHalf.setsText)
    assertEquals("5", backSquatHalf.setsText)
    assertEquals(SetMode.DENSE, backSquatHalf.setMode)
    assertTrue(halfDrafts.any { it.exerciseName == "Foot Juggling" })
    assertTrue(halfDrafts.any { it.exerciseName == "Jumps" })

    val shortInt = state.templates.getValue("A_2")
    assertEquals("8", WorkoutDraftBuilder.buildDrafts(shortInt, WorkoutTimeMode.HALF_SETS, state.latestByItem).single().intervalsText)
    assertEquals(listOf(WorkoutTimeMode.FULL), WorkoutDraftBuilder.availableTimeModes(shortInt))

    val (afterHalfCommit, savedSession) = SessionStateReducer.commitSession(
      state, "s_half", "2026-11-22", 10_000L, "A_1",
      WorkoutDraftBuilder.buildSessionTitle(lowerA.title, WorkoutTimeMode.HALF_SETS),
      listOf(cossackHalf.copy(isCompleted = true, weightText = "42.5", progressionSignal = ProgressionSignal.PLUS))
    )!!
    assertEquals("Lower A • ½ Sets", savedSession.title)

    val cossackFull = WorkoutDraftBuilder.buildDrafts(lowerA, WorkoutTimeMode.FULL, afterHalfCommit.latestByItem)
      .first { it.exerciseName == "Cossack Squat" }
    assertEquals("2", cossackFull.setsText)
    assertEquals("45", cossackFull.weightText)
  }

  @Test
  fun `plyo and 5D mode filters strictly to explosive plyos and dense lifts excluding juggling balance and normal strength`() {
    val seed = buildFixtureSeed()
    assertEquals(
      listOf("Back Squat", "Jumps"),
      WorkoutDraftBuilder.buildDrafts(seed.templates.getValue("A_1"), WorkoutTimeMode.PLYO_AND_5D, seed.baselines).map { it.exerciseName }
    )
    assertEquals(
      listOf("Speed Drop Lunges", "Bounds", "Sprints", "Snatch Grip DL", "Nordic Hamstring Curl"),
      WorkoutDraftBuilder.buildDrafts(seed.templates.getValue("B_3"), WorkoutTimeMode.PLYO_AND_5D, seed.baselines).map { it.exerciseName }
    )
  }

  @Test
  fun `quick kb mode swaps barbell 5D lifts to shared 3xMax KB equivalents keeps bodyweight 5D lifts and isolates barbell weights`() {
    val base = seedState()

    val lowerAKb = WorkoutDraftBuilder.buildDrafts(base.templates.getValue("A_1"), WorkoutTimeMode.QUICK_KB, base.latestByItem)
    assertEquals(1, lowerAKb.size)
    assertEquals("Goblet Squat", lowerAKb.single().exerciseName)
    assertEquals(SetMode.THREE_X_MAX, lowerAKb.single().setMode)
    assertEquals("3", lowerAKb.single().setsText)

    val lowerBKb = WorkoutDraftBuilder.buildDrafts(base.templates.getValue("B_1"), WorkoutTimeMode.QUICK_KB, base.latestByItem)
    assertEquals(1, lowerBKb.size)
    assertEquals("ATG Split Squat", lowerBKb.single().exerciseName)
    assertEquals(SetMode.DENSE, lowerBKb.single().setMode)
    assertEquals("5", lowerBKb.single().repsText)
    assertEquals("", lowerBKb.single().weightText)

    val upperAKb = WorkoutDraftBuilder.buildDrafts(base.templates.getValue("A_5"), WorkoutTimeMode.QUICK_KB, base.latestByItem)
    assertEquals(listOf("ATG Dip on Bars", "Pull Up / Chin Up"), upperAKb.map { it.exerciseName })
    assertTrue(upperAKb.all { it.setMode == SetMode.DENSE })

    val upperBKb = WorkoutDraftBuilder.buildDrafts(base.templates.getValue("B_5"), WorkoutTimeMode.QUICK_KB, base.latestByItem)
    assertEquals(listOf("KB Overhead Press", "KB Row"), upperBKb.map { it.exerciseName })
    assertTrue(upperBKb.all { it.setMode == SetMode.THREE_X_MAX })

    val hingeAKb = WorkoutDraftBuilder.buildDrafts(base.templates.getValue("A_3"), WorkoutTimeMode.QUICK_KB, base.latestByItem)
    assertEquals("KB Swings", hingeAKb.single().exerciseName)
    val (afterHingeAKb, _) = SessionStateReducer.commitSession(
      base, "s_kb_swings", "2026-11-22", 20_000L, "A_3",
      WorkoutDraftBuilder.buildSessionTitle("Hinge A", WorkoutTimeMode.QUICK_KB),
      listOf(hingeAKb.single().copy(isCompleted = true, weightText = "32", repsText = "28, 20, 15", progressionSignal = ProgressionSignal.PLUS))
    )!!

    val hingeBKb = WorkoutDraftBuilder.buildDrafts(afterHingeAKb.templates.getValue("B_3"), WorkoutTimeMode.QUICK_KB, afterHingeAKb.latestByItem)
    assertEquals(listOf("KB Swings", "Nordic Hamstring Curl"), hingeBKb.map { it.exerciseName })
    assertEquals("34.5", hingeBKb[0].weightText)
    assertEquals("28, 20, 15", hingeBKb[0].repsText)
    assertEquals(SetMode.DENSE, hingeBKb[1].setMode)
    assertEquals("110", afterHingeAKb.latestByItem.getValue("a3_rdl_stretch").weightKg)
    assertEquals("143", afterHingeAKb.latestByItem.getValue("b3_snatch_grip_dl").weightKg)
  }

  @Test
  fun `editing logged session updates fields removes entries down to minimum one and recomputes latestByItem baselines`() {
    val seed = buildFixtureSeed()
    val base = seedState(seed)
    val backSquat = seed.templates.getValue("A_1").items.first { it.exerciseName == "Back Squat" }
    val cossack = seed.templates.getValue("A_1").items.first { it.exerciseName == "Cossack Squat" }
    val shortInt = seed.templates.getValue("A_2").items.first()

    val (afterS1, _) = SessionStateReducer.commitSession(
      base, "s_1", "2026-11-16", 1_000L, "A_1", "Lower A",
      listOf(
        strengthDraft(backSquat.id, backSquat.exerciseName, SetMode.DENSE, "5", "3", "105", ProgressionSignal.EQUAL),
        strengthDraft(cossack.id, cossack.exerciseName, SetMode.NORMAL, "2", "10", "42", ProgressionSignal.PLUS)
      )
    )!!
    val (afterS2, s2) = SessionStateReducer.commitSession(
      afterS1, "s_2", "2026-11-20", 2_000L, "A_2", "Lower A + Int",
      listOf(
        strengthDraft(backSquat.id, backSquat.exerciseName, SetMode.DENSE, "5", "3", "108", ProgressionSignal.PLUS),
        intervalDraft(shortInt.id, shortInt.exerciseName, "8", "20", "10", "310", "4.0", ProgressionSignal.EQUAL)
      )
    )!!

    val oddDurationRoundtrip = intervalEntry(shortInt.id, shortInt.exerciseName, 6, 30, 15, 325, 95, "2026-11-20", ProgressionSignal.PLUS, "All out")
      .toDraftEntryInput().toLoggedEntry("2026-11-20")
    assertEquals(95, oddDurationRoundtrip.totalDurationSec)
    assertEquals(325, oddDurationRoundtrip.avgPowerWatts)

    val (afterEditS2, editedS2) = SessionStateReducer.editSession(
      afterS2, "s_2", "Lower A (Edited)",
      listOf(
        s2.entries[0].copy(weightKg = "106", setMode = SetMode.NORMAL, difficultyNote = "Tweaked depth", progressionSignal = ProgressionSignal.MINUS),
        s2.entries[1].copy(intervals = 10, avgPowerWatts = 325, totalDurationSec = 600, progressionSignal = ProgressionSignal.PLUS)
      ),
      updatedAtEpochMs = 9_000L
    )!!
    assertEquals(2_000L, editedS2.completedAtEpochMs)
    assertEquals("2026-11-20", editedS2.dateIso)
    assertEquals(9_000L, editedS2.updatedAtEpochMs)
    assertEquals("Lower A (Edited)", editedS2.title)
    assertEquals("106", afterEditS2.latestByItem.getValue(backSquat.id).weightKg)
    assertEquals(ProgressionSignal.MINUS, afterEditS2.latestByItem.getValue(backSquat.id).progressionSignal)
    assertEquals(325, afterEditS2.latestByItem.getValue(shortInt.id).avgPowerWatts)

    val s1 = afterEditS2.sessions.first { it.id == "s_1" }
    val (afterEditS1, _) = SessionStateReducer.editSession(
      afterEditS2, "s_1", s1.title,
      listOf(s1.entries[0].copy(weightKg = "105.5", progressionSignal = ProgressionSignal.PLUS), s1.entries[1]),
      updatedAtEpochMs = 10_000L
    )!!
    assertEquals("106", afterEditS1.latestByItem.getValue(backSquat.id).weightKg)

    val (afterRemove, trimmedS2) = SessionStateReducer.editSession(afterEditS1, "s_2", editedS2.title, listOf(editedS2.entries[1]), 11_000L)!!
    assertEquals(1, trimmedS2.entries.size)
    assertEquals("105.5", afterRemove.latestByItem.getValue(backSquat.id).weightKg)
    assertEquals(ProgressionSignal.PLUS, afterRemove.latestByItem.getValue(backSquat.id).progressionSignal)
    assertNull(SessionStateReducer.editSession(afterRemove, "s_2", editedS2.title, emptyList(), 12_000L))
  }

  @Test
  fun `exercise progression analyzer orders strength history chronologically computes best and delta and links A-B canonical names`() {
    val sessions = listOf(
      session("s3", "2026-11-29", 3_000L, "A_1", "Lower A", listOf(strengthEntry("a1_back_squat", "Back Squat", SetMode.DENSE, 5, "(10, 2, 3)", "108", ProgressionSignal.PLUS, "2026-11-29", "Strong drive"))),
      session("s1", "2026-11-16", 1_000L, "A_1", "Lower A", listOf(
        strengthEntry("a1_back_squat", "Back Squat", SetMode.DENSE, 5, "(10, 1, 3)", "104", ProgressionSignal.PLUS, "2026-11-16"),
        strengthEntry("a5_smith_curl", "Smith Curl", SetMode.NORMAL, 2, "5", null, ProgressionSignal.EQUAL, "2026-11-16")
      )),
      session("s2", "2026-11-23", 2_000L, "A_1", "Lower A", listOf(
        strengthEntry("a1_back_squat", "Back Squat", SetMode.DENSE, 5, "(10, 2, 2)", "106.5 / 110", ProgressionSignal.EQUAL, "2026-11-23"),
        strengthEntry("b5_smith_curl", "Smith Curl", SetMode.NORMAL, 2, "15", "5", ProgressionSignal.PLUS, "2026-11-23")
      ))
    )

    assertEquals(3, ExerciseProgressionAnalyzer.countForItem(sessions, "a1_back_squat", "Back Squat"))
    val squat = ExerciseProgressionAnalyzer.analyzeForItem(sessions, "a1_back_squat", "Back Squat", BlockKind.STRENGTH)
    assertEquals(3, squat.count)
    assertEquals(ProgressionMetricKind.WEIGHT_KG, squat.metricKind)
    assertEquals(listOf("2026-11-16", "2026-11-23", "2026-11-29"), squat.points.map { it.dateIso })
    assertEquals(listOf(104.0, 110.0, 108.0), squat.points.map { it.value })
    assertEquals("108 kg", squat.latestMetricLabel)
    assertEquals("110 kg", squat.bestMetricLabel)
    assertEquals("+4 kg", squat.deltaLabel)
    assertEquals(true, squat.deltaPositive)
    assertEquals("11-16 → 11-29", squat.dateSpanLabel)
    assertEquals(listOf("s3", "s2", "s1"), squat.entriesNewestFirst.map { it.sessionId })
    assertEquals("Strong drive", squat.entriesNewestFirst.first().note)

    val friASmith = ExerciseProgressionAnalyzer.analyzeForItem(sessions, "a5_smith_curl", "Smith Curl", BlockKind.STRENGTH)
    val friBSmith = ExerciseProgressionAnalyzer.analyzeForItem(sessions, "b5_smith_curl", "Smith Curl", BlockKind.STRENGTH)
    assertEquals(2, friASmith.count)
    assertEquals(ProgressionMetricKind.WEIGHT_KG, friASmith.metricKind)
    assertEquals("5 kg", friASmith.latestMetricLabel)
    assertNull(friASmith.deltaLabel)
    assertEquals(2, friBSmith.count)
    assertEquals(ProgressionMetricKind.WEIGHT_KG, friBSmith.metricKind)
    assertEquals("5 kg", friBSmith.latestMetricLabel)
  }

  @Test
  fun `exercise progression analyzer supports interval watts cardio duration search queries and empty or single-point states`() {
    val sessions = listOf(
      session("int_1", "2026-11-17", 1_000L, "A_2", "Short Intervals", listOf(intervalEntry("a2_intervals_short", "Intervals (short)", 8, 30, 90, 295, 870, "2026-11-17"))),
      session("int_2", "2026-11-24", 2_000L, "A_2", "Short Intervals", listOf(
        intervalEntry("a2_intervals_short", "Intervals (short)", 8, 30, 90, 315, 870, "2026-11-24"),
        intervalEntry("a4_zone_1_2_cardio", "Zone 1–2 Cardio", 1, 3600, 0, null, 3600, "2026-11-24")
      ))
    )

    val intervalMatch = ExerciseProgressionAnalyzer.analyzeForSearchQuery(sessions, "Intervals")!!
    assertEquals("Intervals (short)", intervalMatch.exerciseName)
    assertEquals(2, intervalMatch.count)
    assertEquals(ProgressionMetricKind.POWER_WATTS, intervalMatch.metricKind)
    assertEquals("315 W", intervalMatch.latestMetricLabel)
    assertEquals("315 W", intervalMatch.bestMetricLabel)
    assertEquals("+20 W", intervalMatch.deltaLabel)
    assertEquals(true, intervalMatch.deltaPositive)

    val cardioMatch = ExerciseProgressionAnalyzer.analyzeForSearchQuery(sessions, "Zone 1")!!
    assertEquals(1, cardioMatch.count)
    assertEquals(ProgressionMetricKind.DURATION_MIN, cardioMatch.metricKind)
    assertEquals("60 min", cardioMatch.latestMetricLabel)
    assertEquals("60 min", cardioMatch.bestMetricLabel)
    assertNull(cardioMatch.deltaLabel)

    assertNull(ExerciseProgressionAnalyzer.analyzeForSearchQuery(sessions, "   "))
    assertNull(ExerciseProgressionAnalyzer.analyzeForSearchQuery(sessions, "Unlogged Exercise"))
    val emptySummary = ExerciseProgressionAnalyzer.analyzeForItem(sessions, "b1_atg_split_squat", "ATG Split Squat", BlockKind.STRENGTH)
    assertEquals(0, emptySummary.count)
    assertTrue(emptySummary.points.isEmpty())
    assertTrue(emptySummary.entriesNewestFirst.isEmpty())
    assertEquals("—", emptySummary.latestMetricLabel)
    assertNull(emptySummary.deltaLabel)
  }

  @Test
  fun `per-set strength helper cascades Set 1 edits handles empty cell roundtrips and preserves WTV1`() {
    val initial = strengthDraft("a1_cossack", "Cossack Squat", SetMode.NORMAL, "2", "10", "40", completed = false)
    val cascaded = SetLogHelper.updateSetWeight(initial, 0, "42.5")
    assertEquals(listOf("42.5", "42.5"), cascaded.setLogs.map { it.weightKg })
    assertEquals("42.5", cascaded.weightText)

    val diverged = SetLogHelper.updateSetWeight(cascaded, 1, "45")
    assertEquals("42.5 / 45", diverged.weightText)
    val set1Only = SetLogHelper.updateSetWeight(diverged, 0, "47.5")
    assertEquals(listOf("47.5", "45"), set1Only.setLogs.map { it.weightKg })
    assertEquals("47.5 / 45", set1Only.weightText)

    val emptySet2Reps = SetLogHelper.updateSetReps(set1Only, 1, "")
    assertEquals("10, -", emptySet2Reps.repsText)
    assertEquals(listOf("10", ""), SetLogHelper.parseSetReps(2, emptySet2Reps.repsText))
    val emptySet2Weight = SetLogHelper.updateSetWeight(emptySet2Reps, 1, "")
    assertEquals("47.5 / -", emptySet2Weight.weightText)
    assertEquals(listOf("47.5", ""), SetLogHelper.parseSetWeights(2, emptySet2Weight.weightText))

    assertEquals("(10, 2)", SetLogHelper.formatSetReps(listOf("10, 2", "10, 2")))
    assertEquals(List(5) { "(10, 1, 3)" }, SetLogHelper.parseSetReps(5, "(10, 1, 3)"))

    val threeSets = SetLogHelper.addSet(set1Only)
    assertEquals(3, threeSets.setLogs.size)
    assertEquals("3", threeSets.setsText)
    val twoSets = SetLogHelper.removeLastSet(threeSets)
    assertEquals(2, twoSets.setLogs.size)

    val logged = twoSets.toLoggedEntry("2026-11-29")
    assertEquals(2, logged.setsCompleted)
    assertEquals("10", logged.repsCompleted)
    assertEquals("47.5 / 45", logged.weightKg)

    val state = PersistedAppState(
      settings = AppSettings(weightStepKg = 1.25, repStep = 2),
      sessions = listOf(WorkoutSession("s_perset", "2026-11-29", 50_000L, title = "Lower A", entries = listOf(logged)))
    )
    val decrypted = VaultCrypto.decryptState(VaultCrypto.encryptState(state, "test-passphrase-123"), "test-passphrase-123")
    assertEquals("47.5 / 45", decrypted.sessions.single().entries.single().weightKg)
    assertEquals(1.25, decrypted.settings.weightStepKg, 0.001)
    assertEquals(2, decrypted.settings.repStep)
  }

  @Test
  fun `auto progression applies weightStepKg to weighted lifts and repStep to unweighted bodyweight lifts`() {
    assertEquals("106.5" to "3", SetLogHelper.applyProgression("104", "3", ProgressionSignal.PLUS, 2.5, 1))
    assertEquals("41.25 / 43.75" to "10", SetLogHelper.applyProgression("40 / 42.5", "10", ProgressionSignal.PLUS, 1.25, 1))
    assertEquals("BW+22.5" to "5", SetLogHelper.applyProgression("BW+20", "5", ProgressionSignal.PLUS, 2.5, 1))
    assertEquals("0" to "5", SetLogHelper.applyProgression("1", "5", ProgressionSignal.MINUS, 2.5, 1))

    assertEquals("" to "6", SetLogHelper.applyProgression(null, "5", ProgressionSignal.PLUS, 2.5, 1))
    assertEquals("" to "9+", SetLogHelper.applyProgression("", "8+", ProgressionSignal.PLUS, 2.5, 1))
    assertEquals("" to "6+6", SetLogHelper.applyProgression("", "5+5", ProgressionSignal.PLUS, 2.5, 1))
    assertEquals("" to "11, 9+", SetLogHelper.applyProgression(null, "10, 8+", ProgressionSignal.PLUS, 2.5, 1))
    assertEquals("" to "1", SetLogHelper.applyProgression(null, "1", ProgressionSignal.MINUS, 2.5, 2))
    assertEquals("" to "max", SetLogHelper.applyProgression(null, "max", ProgressionSignal.PLUS, 2.5, 2))
    assertEquals("104" to "3", SetLogHelper.applyProgression("104", "3", ProgressionSignal.EQUAL, 2.5, 1))
    assertEquals("" to "5", SetLogHelper.applyProgression(null, "5", ProgressionSignal.NONE, 2.5, 1))

    val lowerA = buildFixtureSeed().templates.getValue("A_1")
    val strengthItems = lowerA.items.filter { it.kind == BlockKind.STRENGTH }
    val cossackItem = strengthItems.first { it.exerciseName == "Cossack Squat" }
    val bwItem = strengthItems.first { it.id != cossackItem.id }
    val latestMap = mapOf(
      cossackItem.id to strengthEntry(cossackItem.id, cossackItem.exerciseName, sets = 2, reps = "10", weight = "40", signal = ProgressionSignal.PLUS, date = "2026-11-28"),
      bwItem.id to strengthEntry(bwItem.id, bwItem.exerciseName, sets = 3, reps = "8", weight = null, signal = ProgressionSignal.PLUS, date = "2026-11-28")
    )
    val customLower = WorkoutDraftBuilder.buildDrafts(lowerA, WorkoutTimeMode.FULL, latestMap, weightStepKg = 1.25, repStep = 2)
    assertEquals("41.25", customLower.first { it.itemId == cossackItem.id }.weightText)
    assertEquals("10", customLower.first { it.itemId == bwItem.id }.repsText)
  }

  @Test
  fun `template quick import parser recognizes 3xMax alongside 5D and normal strength presets`() {
    val parsed = TemplateQuickImportParser.parseLines(
      "A_1",
      """
      Goblet Squat — 3×Max
      Back Squat — 5D ×3 @ 100
      Cossack Squat — 2×10 @ 40
      """.trimIndent()
    )
    assertEquals(3, parsed.size)
    assertEquals(SetMode.THREE_X_MAX, parsed[0].defaultSetMode)
    assertEquals(3, parsed[0].defaultSets)
    assertEquals("max", parsed[0].defaultReps)
    assertEquals(SetMode.DENSE, parsed[1].defaultSetMode)
    assertEquals(5, parsed[1].defaultSets)
    assertEquals("3", parsed[1].defaultReps)
    assertEquals(SetMode.NORMAL, parsed[2].defaultSetMode)
    assertEquals(2, parsed[2].defaultSets)
    assertEquals("10", parsed[2].defaultReps)
    assertTrue(SeedTemplates.defaultStarterTimerPresets().all { it.prepCountdownSec == 10 })
  }

  @Test
  fun `parenthesized cluster reps and tonnage handle uniform 5D clusters and multi-set differing clusters`() {
    val uniformDense = strengthEntry("a1_squat", "Back Squat", SetMode.DENSE, 5, "(10, 1, 3)", "100", note = "Deep")
    assertEquals(70, ExerciseProgressionAnalyzer.estimateTotalReps(uniformDense))
    assertEquals(7000.0, ExerciseProgressionAnalyzer.estimateVolumeKg(uniformDense)!!, 0.01)
    assertEquals("5D×(10, 1, 3) @ 100 kg", ExerciseProgressionAnalyzer.formatEntrySummary(uniformDense))
    assertEquals("5D×(10, 1, 3) @ 100 kg · Deep", ExerciseProgressionAnalyzer.formatEntrySummary(uniformDense, includeNote = true))

    val mixedClusters = strengthEntry("b1_split", "Split Squat", SetMode.NORMAL, 2, "(5, 5), (5, 3)", "80 / 90")
    assertEquals(18, ExerciseProgressionAnalyzer.estimateTotalReps(mixedClusters))
    assertEquals(80.0 * 10 + 90.0 * 8, ExerciseProgressionAnalyzer.estimateVolumeKg(mixedClusters)!!, 0.01)

    val plyoSummary = LoggedEntry("p1", "Pogo Jumps", BlockKind.PLYO, totalDurationSec = 95, difficultyNote = "Snappy")
    assertEquals("1:35", ExerciseProgressionAnalyzer.formatEntrySummary(plyoSummary))
    assertEquals("1:35 · Snappy", ExerciseProgressionAnalyzer.formatEntrySummary(plyoSummary, includeNote = true))
  }

  @Test
  fun `fail-safe duration weight parsing and AppSettings sanitized reject NaN Infinity and out-of-range inputs`() {
    listOf("NaN", "Infinity", "-Infinity", "-1", "1440.5", "1e309", "abc").forEach { bad ->
      assertNull("Expected null for $bad", parseMinutesToSeconds(bad))
    }
    assertEquals(0, parseMinutesToSeconds("0"))
    assertEquals(150, parseMinutesToSeconds("2,5"))
    assertEquals(86_400, parseMinutesToSeconds("1440"))

    listOf("-5", "-10s", "-1:30", "1:-5", "999999999999:00", "NaNm", "Infinitym").forEach { bad ->
      assertNull("Expected null for $bad", parseDurationToSeconds(bad))
    }
    assertEquals(90, parseDurationToSeconds("1:30"))
    assertEquals(45, parseDurationToSeconds("45s"))

    assertEquals(listOf(80.0), ExerciseProgressionAnalyzer.parseWeightValuesKg("NaN / Infinity / -15 / 1e400 / 80"))
    val hugeUnilateral = strengthEntry("u1", "Split", SetMode.NORMAL, 1, "2000000000+2000000000")
    assertEquals(Int.MAX_VALUE, ExerciseProgressionAnalyzer.estimateTotalReps(hugeUnilateral))
    val overflowUnilateral = strengthEntry("u2", "Split", SetMode.NORMAL, 1, "99999999999999999+1")
    assertEquals(1, ExerciseProgressionAnalyzer.estimateTotalReps(overflowUnilateral))

    val dirty = AppSettings(weightStepKg = Double.NaN, repStep = -5, normalRestSec = 999)
    val cleaned = dirty.sanitized()
    assertEquals(AppSettings.DEFAULT_WEIGHT_STEP_KG, cleaned.weightStepKg, 0.001)
    assertEquals(AppSettings.MIN_REP_STEP, cleaned.repStep)
    assertEquals(AppSettings.MAX_NORMAL_REST_SEC, cleaned.normalRestSec)
    assertEquals(AppSettings.MAX_WEIGHT_STEP_KG, AppSettings(weightStepKg = 99.0).sanitized().weightStepKg, 0.001)
    assertEquals(AppSettings.MIN_WEIGHT_STEP_KG, AppSettings(weightStepKg = -3.0).sanitized().weightStepKg, 0.001)

    val importedBadJson = """{"seededVersion":1,"settings":{"weightStepKg":999.0,"repStep":0,"normalRestSec":15,"updatedAtEpochMs":50}}"""
    val parsed = SessionStateReducer.parseImportJson(importedBadJson)
    assertEquals(AppSettings.MAX_WEIGHT_STEP_KG, parsed.settings.weightStepKg, 0.001)
    assertEquals(AppSettings.MIN_REP_STEP, parsed.settings.repStep)
    assertEquals(AppSettings.MIN_NORMAL_REST_SEC, parsed.settings.normalRestSec)
  }

  @Test
  fun `deterministic fuzzing hammers SetLogHelper and TemplateQuickImportParser with malformed inputs without uncaught crashes`() {
    val rng = Random(20261206L)
    val alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ()[]{},./-+×—–@• \t\n!?#$%^&*🔥äöüß"

    val deepParens = "(".repeat(200) + "10, 5+5" + ")".repeat(200)
    assertEquals(deepParens, SetLogHelper.applyProgression(null, deepParens, ProgressionSignal.PLUS).second)
    assertEquals("999999999999999999999999", SetLogHelper.applyProgression(null, "999999999999999999999999", ProgressionSignal.PLUS).second)
    assertEquals("99999999999999+99999999999999", SetLogHelper.applyProgression(null, "99999999999999+99999999999999", ProgressionSignal.PLUS).second)
    assertEquals("0", SetLogHelper.formatKg(Double.NaN))
    assertEquals("0", SetLogHelper.formatKg(Double.POSITIVE_INFINITY))
    assertEquals("102.5", SetLogHelper.applyProgression("100", "5", ProgressionSignal.PLUS, Double.NaN, 1).first)
    assertEquals("1e400", SetLogHelper.applyProgression("1e400", "5", ProgressionSignal.PLUS, 2.5, 1).first)
    assertEquals(64, SetLogHelper.parseSetReps(Int.MAX_VALUE, "10").size)
    assertEquals(1, SetLogHelper.parseSetWeights(-5, "50").size)

    val boundedImport = TemplateQuickImportParser.parseLines("A_1", "Squat — 9999999999999×10\nBench — 0×8\nRow — 50×5")
    assertEquals(listOf(null, null, 12), boundedImport.map { it.defaultSets })

    val fuzzedInputs = buildList {
      addAll(listOf("", "   ", "((((", "))))", ",,,,----////", "— — – -", "BW+" + "9".repeat(320)))
      repeat(113) {
        val len = rng.nextInt(1, 90)
        add(buildString(len) { repeat(len) { append(alphabet[rng.nextInt(alphabet.length)]) } })
      }
    }
    assertTrue("Expected >= 100 fuzz strings, got ${fuzzedInputs.size}", fuzzedInputs.size >= 100)

    fuzzedInputs.forEachIndexed { idx, raw ->
      val setsCount = listOf(-10, 0, 1, 5, 100)[idx % 5]
      val parsedReps = SetLogHelper.parseSetReps(setsCount, raw)
      assertTrue(parsedReps.size in 1..64)
      SetLogHelper.formatSetReps(parsedReps)
      val parsedWeights = SetLogHelper.parseSetWeights(setsCount, raw)
      assertTrue(parsedWeights.size in 1..64)
      SetLogHelper.formatSetWeights(parsedWeights)
      SetLogHelper.splitTopLevelCommas(raw)
      SetLogHelper.isSingleParenthesizedGroup(raw)
      SetLogHelper.applyProgression(raw, raw, ProgressionSignal.entries[idx % ProgressionSignal.entries.size], if (idx % 7 == 0) Double.NaN else 2.5, idx - 50)
      val draft = strengthDraft("fuzz_$idx", raw, SetMode.entries[idx % SetMode.entries.size], raw, raw, raw)
      SetLogHelper.removeLastSet(SetLogHelper.addSet(SetLogHelper.updateSetReps(SetLogHelper.updateSetWeight(draft, 0, raw), 0, raw), maxSets = 12))
      TemplateQuickImportParser.parseLines(raw, raw).forEach { item ->
        assertTrue(item.id.isNotBlank())
        item.defaultSets?.let { assertTrue("defaultSets out of bounds: $it", it in 1..12) }
      }
      val slug = TemplateQuickImportParser.slugify(raw)
      assertTrue(slug.isNotBlank() && slug.length <= 48)
    }

    val valid = TemplateQuickImportParser.parseLines("B_3", "Bounds\nIntervals (short) — 8×30/90\nSnatch Grip DL — 5D ×1 @ 143, +\nGoblet Squat — 3×Max")
    assertEquals(listOf(BlockKind.PLYO, BlockKind.INTERVAL, BlockKind.STRENGTH, BlockKind.STRENGTH), valid.map { it.kind })
    assertEquals(listOf(SetMode.NORMAL, SetMode.NORMAL, SetMode.DENSE, SetMode.THREE_X_MAX), valid.map { it.defaultSetMode })
  }

  @Test
  fun `resolveOrMigrateSlotDrafts and clearCompletedOrResetSlotDrafts handle migration, mode fallback, and multi-mode clearing`() {
    val state = seedState()
    val customKey = "CUSTOM_ACTIVE"
    val dirtyA1 = listOf(strengthDraft("a1_back_squat", "Back Squat", SetMode.DENSE, "5", "3", "110", completed = true))
    val dirtyA1Half = listOf(strengthDraft("a1_cossack_squat", "Cossack Squat", SetMode.NORMAL, "1", "10", "40", completed = true))
    val customDraft = listOf(WorkoutDraftBuilder.createAdHocDraftEntry("!!!", BlockKind.STRENGTH, SetMode.NORMAL))
    assertTrue(customDraft.first().itemId.startsWith("adhoc_custom_"))

    // Date migration carries active dirty draft from yesterday's key onto today's key
    val migrated = WorkoutDraftBuilder.resolveOrMigrateSlotDrafts(
      "2026-11-17|A_1|FULL", "A_1", WorkoutTimeMode.FULL, mapOf("2026-11-16|A_1|FULL" to dirtyA1), setOf("2026-11-16|A_1|FULL"), state, customKey
    )
    assertEquals(dirtyA1, migrated.drafts)
    assertEquals("2026-11-16|A_1|FULL", migrated.migratedFromKey); assertFalse(migrated.wasAlreadyCached)

    // Invalid time mode on INTERVAL-only A_2 falls back to FULL template items
    val fallback = WorkoutDraftBuilder.resolveOrMigrateSlotDrafts("2026-11-17|A_2|QUICK_KB", "A_2", WorkoutTimeMode.QUICK_KB, emptyMap(), emptySet(), state, customKey)
    assertEquals(listOf("a2_intervals_short"), fallback.drafts.map { it.itemId }); assertNull(fallback.migratedFromKey)

    // Clearing date|slot drops all time modes for that date+slot & clean previews, keeping other slots and CUSTOM_ACTIVE
    val allDrafts = mapOf(
      "2026-11-17|A_1|FULL" to dirtyA1, "2026-11-17|A_1|HALF_SETS" to dirtyA1Half,
      "2026-11-18|B_1|FULL" to dirtyA1, customKey to customDraft, "2026-11-19|A_3|FULL" to dirtyA1
    )
    val dirtyKeys = setOf("2026-11-17|A_1|FULL", "2026-11-17|A_1|HALF_SETS", "2026-11-18|B_1|FULL", customKey)
    val (afterSlotClear, afterSlotKeys) = WorkoutDraftBuilder.clearCompletedOrResetSlotDrafts("2026-11-17|A_1|FULL", "A_1", customKey, allDrafts, dirtyKeys)
    assertEquals(setOf("2026-11-18|B_1|FULL", customKey), afterSlotKeys)
    assertEquals(afterSlotKeys, afterSlotClear.keys)

    // Clearing CUSTOM_ACTIVE leaves scheduled slot drafts untouched
    val (afterCustomClear, afterCustomKeys) = WorkoutDraftBuilder.clearCompletedOrResetSlotDrafts(customKey, customKey, customKey, allDrafts, dirtyKeys)
    assertFalse(customKey in afterCustomKeys)
    assertTrue("2026-11-17|A_1|FULL" in afterCustomKeys && "2026-11-17|A_1|FULL" in afterCustomClear)
  }

  @Test
  fun `quick override logs stay isolated from weighted barbell baselines and progression sparklines`() {
    val base = seedState()
    val lowerB = base.templates.getValue("B_1")

    val (afterBarbell, _) = SessionStateReducer.commitSession(
      base, "s_barbell_b1", "2026-11-16", 10_000L, "B_1", "Lower B",
      listOf(strengthDraft("b1_atg_split_squat", "ATG Split Squat", SetMode.DENSE, "5", "3", "50", ProgressionSignal.EQUAL))
    )!!
    val quickDraft = WorkoutDraftBuilder.buildDrafts(
      lowerB, WorkoutTimeMode.QUICK_KB, afterBarbell.latestByItem, sessions = afterBarbell.sessions, seedBaselines = afterBarbell.seedBaselines
    ).single()
    assertEquals("quick_atg_split_squat", quickDraft.itemId)

    val (afterQuick, _) = SessionStateReducer.commitSession(
      afterBarbell, "s_quick_b1", "2026-11-23", 20_000L, "B_1", "Lower B • Quick KB",
      listOf(quickDraft.copy(isCompleted = true, weightText = "", repsText = "5", progressionSignal = ProgressionSignal.PLUS))
    )!!

    val nextFull = WorkoutDraftBuilder.buildDrafts(
      lowerB, WorkoutTimeMode.FULL, afterQuick.latestByItem, sessions = afterQuick.sessions, seedBaselines = afterQuick.seedBaselines
    ).single()
    assertEquals("50", nextFull.weightText)
    assertEquals("3", nextFull.repsText)

    val nextQuick = WorkoutDraftBuilder.buildDrafts(
      lowerB, WorkoutTimeMode.QUICK_KB, afterQuick.latestByItem, sessions = afterQuick.sessions, seedBaselines = afterQuick.seedBaselines
    ).single()
    assertEquals("", nextQuick.weightText)
    assertEquals("6", nextQuick.repsText)

    val barbellProg = ExerciseProgressionAnalyzer.analyzeForItem(afterQuick.sessions, "b1_atg_split_squat", "ATG Split Squat", BlockKind.STRENGTH)
    assertEquals(1, barbellProg.count)
    assertEquals("50 kg", barbellProg.latestMetricLabel)

    val quickProg = ExerciseProgressionAnalyzer.analyzeForItem(afterQuick.sessions, "quick_atg_split_squat", "ATG Split Squat", BlockKind.STRENGTH)
    assertEquals(1, quickProg.count)
    assertEquals(ProgressionMetricKind.TOTAL_REPS, quickProg.metricKind)

    val searchProg = ExerciseProgressionAnalyzer.analyzeForSearchQuery(afterQuick.sessions, "ATG Split Squat")!!
    assertEquals(1, searchProg.count)
    assertEquals("50 kg", searchProg.latestMetricLabel)
  }

  @Test
  fun `reconcileDirtyDraftsOnTemplateEdit preserves logged dirty items and adhoc movements while dropping clean or empty drafts`() {
    val state = seedState()
    val a1 = state.templates.getValue("A_1")
    val backSquat = a1.items.first { it.exerciseName == "Back Squat" }
    val cossack = a1.items.first { it.exerciseName == "Cossack Squat" }
    val newItem = TemplateItem("a1_calf_raise", "Standing Calf Raise", BlockKind.STRENGTH, SetMode.NORMAL, "3×12", 3, "12")
    val updatedA1 = a1.copy(items = listOf(cossack, newItem, backSquat))
    val updatedState = state.copy(templates = state.templates + ("A_1" to updatedA1))

    val dirtySquat = strengthDraft(backSquat.id, backSquat.exerciseName, SetMode.DENSE, "5", "3", "112.5", ProgressionSignal.PLUS, note = "PR", completed = true)
    val adhoc = WorkoutDraftBuilder.createAdHocDraftEntry("Band Pull-Apart", BlockKind.STRENGTH, SetMode.NORMAL)
    val otherSlotDraft = listOf(strengthDraft("b1_atg_split_squat", "ATG Split Squat", SetMode.DENSE, "5", "3", "55", completed = true))

    val draftsBySlot = mapOf(
      "2026-11-16|A_1|FULL" to listOf(dirtySquat, adhoc),
      "2026-11-16|A_1|HALF_SETS" to listOf(strengthDraft(cossack.id, cossack.exerciseName, SetMode.NORMAL, "1", "10", "40", completed = false)),
      "2026-11-17|B_1|FULL" to otherSlotDraft
    )
    val activeKeys = setOf("2026-11-16|A_1|FULL", "2026-11-17|B_1|FULL")

    val (reconciled, nextActive) = WorkoutDraftBuilder.reconcileDirtyDraftsOnTemplateEdit(updatedA1, updatedState, draftsBySlot, activeKeys)
    assertEquals(setOf("2026-11-16|A_1|FULL", "2026-11-17|B_1|FULL"), nextActive)
    assertFalse("2026-11-16|A_1|HALF_SETS" in reconciled)
    assertEquals(otherSlotDraft, reconciled["2026-11-17|B_1|FULL"])

    val a1Reconciled = reconciled.getValue("2026-11-16|A_1|FULL")
    assertEquals(listOf(cossack.id, newItem.id, backSquat.id, adhoc.itemId), a1Reconciled.map { it.itemId })
    val keptSquat = a1Reconciled.first { it.itemId == backSquat.id }
    assertTrue(keptSquat.isCompleted)
    assertEquals("112.5", keptSquat.weightText)
    assertEquals("PR", keptSquat.difficultyNote)
    assertEquals(adhoc, a1Reconciled.last())

    // Clearing all template items with no adhoc entries drops the newly empty dirty draft
    val emptiedA1 = a1.copy(items = emptyList())
    val (afterEmpty, afterEmptyKeys) = WorkoutDraftBuilder.reconcileDirtyDraftsOnTemplateEdit(
      emptiedA1, updatedState.copy(templates = state.templates + ("A_1" to emptiedA1)),
      mapOf("2026-11-16|A_1|FULL" to listOf(dirtySquat)), setOf("2026-11-16|A_1|FULL")
    )
    assertTrue(afterEmpty.isEmpty() && afterEmptyKeys.isEmpty())
  }

  @Test
  fun `today-only hydration resets to template default while save-default patches TemplateItem and keeps dirty drafts`() {
    val base = seedState()
    val hingeA = base.templates.getValue("A_3")
    val rdlTemplate = hingeA.items.first { it.id == "a3_rdl_stretch" }

    val initialDraft = WorkoutDraftBuilder.buildDrafts(hingeA, WorkoutTimeMode.FULL, base.latestByItem)
      .first { it.itemId == "a3_rdl_stretch" }
    assertEquals("60", initialDraft.workSecText)
    assertEquals("", initialDraft.intervalsText)

    val editedToday = initialDraft.copy(isCompleted = true, workSecText = "90")
    assertTrue(LiveTimerAdjuster.hasTimingDiffFromTemplate(editedToday, rdlTemplate, base.settings.normalRestSec))
    val loggedToday = editedToday.toLoggedEntry("2026-11-19")
    assertEquals(90, loggedToday.workSec)
    assertNull(loggedToday.totalDurationSec)

    val (afterTodayCommit, savedSession) = SessionStateReducer.commitSession(
      base, "s_hinge_today", "2026-11-19", 30_000L, "A_3", "Hinge A", listOf(editedToday)
    )!!
    assertEquals(90, savedSession.entries.single().workSec)

    val nextSessionDraft = WorkoutDraftBuilder.buildDrafts(
      hingeA, WorkoutTimeMode.FULL, afterTodayCommit.latestByItem, sessions = afterTodayCommit.sessions
    ).first { it.itemId == "a3_rdl_stretch" }
    assertEquals("60", nextSessionDraft.workSecText)
    assertEquals("5", nextSessionDraft.setsText)

    val sixByNinety = LiveTimerAdjuster.resizeDraftSetCount(editedToday, 6)
    assertEquals(6, sixByNinety.setLogs.size)
    assertEquals("6", sixByNinety.setsText)
    val patchedItem = LiveTimerAdjuster.patchTemplateItemFromDraft(rdlTemplate, sixByNinety, base.settings.normalRestSec)
    assertEquals(rdlTemplate.id, patchedItem.id)
    assertEquals(6, patchedItem.defaultSets)
    assertEquals(90, patchedItem.defaultWorkSec)
    assertFalse(LiveTimerAdjuster.hasTimingDiffFromTemplate(sixByNinety, patchedItem, base.settings.normalRestSec))

    val updatedHingeA = hingeA.copy(items = hingeA.items.map { if (it.id == patchedItem.id) patchedItem else it })
    val nextDefaultDraft = WorkoutDraftBuilder.buildDrafts(
      updatedHingeA, WorkoutTimeMode.FULL, afterTodayCommit.latestByItem, sessions = afterTodayCommit.sessions
    ).first { it.itemId == "a3_rdl_stretch" }
    assertEquals("6", nextDefaultDraft.setsText)
    assertEquals("90", nextDefaultDraft.workSecText)

    val weightedSix = SetLogHelper.updateSetWeight(sixByNinety, 0, "115")
    val resetDraft = LiveTimerAdjuster.resetDraftTimingToTemplate(weightedSix, rdlTemplate)
    assertEquals("5", resetDraft.setsText)
    assertEquals("60", resetDraft.workSecText)
    assertEquals("115", resetDraft.weightText)
  }
}
