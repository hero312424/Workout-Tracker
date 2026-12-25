package com.cyril.workouttracker

import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.ExerciseCatalog
import com.cyril.workouttracker.data.ExerciseProgressionAnalyzer
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionMetricKind
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetLogHelper
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.TemplateQuickImportParser
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.data.WorkoutTimeMode
import kotlin.random.Random
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressionSignalAndNotesTest {

  private val json = Json { ignoreUnknownKeys = true }

  @Test
  fun `AppSettings defaultStrengthProgressionSignal sanitizes invalid values and round-trips via VaultCrypto`() {
    val plusState = PersistedAppState(
      settings = AppSettings(defaultStrengthProgressionSignal = ProgressionSignal.PLUS)
    )
    val encrypted = VaultCrypto.encryptState(plusState, "test-passphrase")
    val decrypted = VaultCrypto.decryptState(encrypted, "test-passphrase")
    assertEquals(ProgressionSignal.PLUS, decrypted.settings.sanitized().defaultStrengthProgressionSignal)

    val legacyJson = """{"anchorMondayIso":"2026-11-16","weightStepKg":2.5,"repStep":1}"""
    val legacyDecoded = json.decodeFromString<AppSettings>(legacyJson).sanitized()
    assertEquals(ProgressionSignal.EQUAL, legacyDecoded.defaultStrengthProgressionSignal)

    val minusClamped = AppSettings(defaultStrengthProgressionSignal = ProgressionSignal.MINUS).sanitized()
    val noneClamped = AppSettings(defaultStrengthProgressionSignal = ProgressionSignal.NONE).sanitized()
    assertEquals(ProgressionSignal.EQUAL, minusClamped.defaultStrengthProgressionSignal)
    assertEquals(ProgressionSignal.EQUAL, noneClamped.defaultStrengthProgressionSignal)
  }

  @Test
  fun `buildDrafts quickKb and adHoc apply defaultStrengthSignal only to Strength items`() {
    val template = DayTemplate(
      slotId = "A_1",
      week = WeekParity.A,
      dayOfWeek = 1,
      title = "Mixed Day",
      items = listOf(
        TemplateItem("plyo_1", "Box Jump", BlockKind.PLYO),
        TemplateItem("str_normal", "Back Squat", BlockKind.STRENGTH, defaultSetMode = SetMode.NORMAL, defaultSets = 3, defaultReps = "5"),
        TemplateItem("str_dense", "Split Squat", BlockKind.STRENGTH, defaultSetMode = SetMode.DENSE, defaultSets = 5, defaultReps = "8", kbSwapName = "KB Goblet Squat"),
        TemplateItem("int_1", "Bike Intervals", BlockKind.INTERVAL, defaultIntervals = 6, defaultWorkSec = 30, defaultRestSec = 30)
      )
    )

    val plusDrafts = WorkoutDraftBuilder.buildDrafts(
      template = template,
      timeMode = WorkoutTimeMode.FULL,
      latestByItem = emptyMap(),
      defaultStrengthSignal = ProgressionSignal.PLUS
    ).associateBy { it.itemId }

    assertEquals(ProgressionSignal.EQUAL, plusDrafts.getValue("plyo_1").progressionSignal)
    assertEquals(ProgressionSignal.PLUS, plusDrafts.getValue("str_normal").progressionSignal)
    assertEquals(ProgressionSignal.PLUS, plusDrafts.getValue("str_dense").progressionSignal)
    assertEquals(ProgressionSignal.EQUAL, plusDrafts.getValue("int_1").progressionSignal)

    val quickKbPlus = WorkoutDraftBuilder.buildDrafts(
      template = template,
      timeMode = WorkoutTimeMode.QUICK_KB,
      latestByItem = emptyMap(),
      defaultStrengthSignal = ProgressionSignal.PLUS
    )
    assertEquals(1, quickKbPlus.size)
    assertEquals(ProgressionSignal.PLUS, quickKbPlus.single().progressionSignal)

    val plusState = PersistedAppState(
      settings = AppSettings(defaultStrengthProgressionSignal = ProgressionSignal.PLUS)
    )
    val adHocStrength = WorkoutDraftBuilder.createAdHocDraftEntry("Pull-Up", BlockKind.STRENGTH, SetMode.NORMAL, state = plusState)
    val adHocInterval = WorkoutDraftBuilder.createAdHocDraftEntry("Row Sprints", BlockKind.INTERVAL, SetMode.NORMAL, state = plusState)
    assertEquals(ProgressionSignal.PLUS, adHocStrength.progressionSignal)
    assertEquals(ProgressionSignal.EQUAL, adHocInterval.progressionSignal)

    val equalDrafts = WorkoutDraftBuilder.buildDrafts(
      template = template,
      timeMode = WorkoutTimeMode.FULL,
      latestByItem = emptyMap(),
      defaultStrengthSignal = ProgressionSignal.EQUAL
    ).associateBy { it.itemId }
    assertEquals(ProgressionSignal.EQUAL, equalDrafts.getValue("str_normal").progressionSignal)
    assertEquals(ProgressionSignal.EQUAL, equalDrafts.getValue("int_1").progressionSignal)
  }

  @Test
  fun `resolveLatestEntry returns only immediately previous session note and does not resurrect older notes`() {
    val base = PersistedAppState()
    val firstDraft = DraftEntryInput(
      itemId = "sq_1",
      exerciseName = "Back Squat",
      kind = BlockKind.STRENGTH,
      isCompleted = true,
      setMode = SetMode.NORMAL,
      setsText = "3",
      repsText = "5",
      weightText = "100",
      difficultyNote = "Pause 1s at bottom"
    )
    val (afterFirst, _) = SessionStateReducer.commitSession(
      base, "s_note_1", "2026-12-01", 10_000L, "A_1", "Lower A", listOf(firstDraft)
    )!!
    val latestAfterFirst = ExerciseCatalog.resolveLatestEntry("sq_1", "Back Squat", BlockKind.STRENGTH, afterFirst)
    assertNotNull(latestAfterFirst)
    assertEquals("Pause 1s at bottom", latestAfterFirst?.difficultyNote)

    val secondDraft = firstDraft.copy(difficultyNote = "")
    val (afterSecond, _) = SessionStateReducer.commitSession(
      afterFirst, "s_note_2", "2026-12-08", 20_000L, "A_1", "Lower A", listOf(secondDraft)
    )!!
    val latestAfterSecond = ExerciseCatalog.resolveLatestEntry("sq_1", "Back Squat", BlockKind.STRENGTH, afterSecond)
    assertNotNull(latestAfterSecond)
    assertEquals("", latestAfterSecond?.difficultyNote)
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
}
