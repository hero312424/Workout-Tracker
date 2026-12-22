package com.cyril.workouttracker

import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.MovementPrAnalyzer
import com.cyril.workouttracker.data.SetLogInput
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.WodMovement
import com.cyril.workouttracker.data.WorkoutSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovementPrAnalyzerTest {

  private fun session(id: String, dateIso: String, epochMs: Long, vararg entries: LoggedEntry) =
    WorkoutSession(id = id, dateIso = dateIso, completedAtEpochMs = epochMs, title = "Session $id", entries = entries.toList())

  private fun strengthEntry(
    itemId: String,
    name: String,
    sets: Int?,
    reps: String?,
    weight: String?
  ) = LoggedEntry(
    itemId = itemId,
    exerciseName = name,
    kind = BlockKind.STRENGTH,
    setMode = SetMode.NORMAL,
    setsCompleted = sets,
    repsCompleted = reps,
    weightKg = weight
  )

  @Test
  fun `epley e1rm rep-max table and 0_5kg percentage strip compute accurately across sessions`() {
    assertEquals(100.0, MovementPrAnalyzer.computeEpleyE1rm(100.0, 1)!!, 1e-6)
    assertEquals(116.6666667, MovementPrAnalyzer.computeEpleyE1rm(100.0, 5)!!, 1e-4)
    assertEquals(116.5, MovementPrAnalyzer.roundToHalfKg(MovementPrAnalyzer.computeEpleyE1rm(100.0, 5)!!), 1e-6)
    assertNull(MovementPrAnalyzer.computeEpleyE1rm(100.0, 16))

    val sessions = listOf(
      session("s1", "2026-11-10", 1_000L, strengthEntry("a1_squat", "Back Squat", 3, "5", "100")),
      session("s2", "2026-11-17", 2_000L, strengthEntry("b1_squat", "  back  squat ", 3, "3", "110"))
    )
    val pr = MovementPrAnalyzer.analyzeStrengthPrs(sessions, "a1_squat", "Back Squat")

    assertEquals(2, pr.sessionCount)
    assertEquals(121.0, pr.bestE1rmKg!!, 1e-6)
    assertEquals(110.0, pr.bestE1rmWeightKg!!, 1e-6)
    assertEquals(3, pr.bestE1rmReps)
    assertEquals("2026-11-17", pr.bestE1rmDateIso)

    val byBucket = pr.repMaxPrs.associateBy { it.targetReps }
    assertEquals(110.0, byBucket.getValue(1).weightKg, 1e-6)
    assertEquals("1+", byBucket.getValue(1).label)
    assertEquals(110.0, byBucket.getValue(3).weightKg, 1e-6)
    assertEquals(100.0, byBucket.getValue(5).weightKg, 1e-6)
    assertNull(byBucket[10])

    val pctMap = pr.percentageLoads.associate { it.percent to it.loadKg }
    assertEquals(listOf(95, 90, 85, 80, 75, 70, 60), pr.percentageLoads.map { it.percent })
    assertEquals(97.0, pctMap.getValue(80), 1e-6)
    assertEquals(115.0, pctMap.getValue(95), 1e-6)
    assertEquals(72.5, pctMap.getValue(60), 1e-6)
  }

  @Test
  fun `bodyweight movements never emit bogus 0kg e1rm or percentage strips`() {
    val sessions = listOf(
      session("s1", "2026-11-10", 1_000L, strengthEntry("pu", "Pull-Ups", 3, "12", "BW")),
      session("s2", "2026-11-14", 2_000L, strengthEntry("pu", "Pull-Ups", 3, "15, 12, 10", ""))
    )
    val pr = MovementPrAnalyzer.analyzeStrengthPrs(sessions, "pu", "Pull-Ups")

    assertEquals(2, pr.sessionCount)
    assertNull(pr.bestE1rmKg)
    assertNull(pr.bestWeightKg)
    assertEquals(15, pr.bestBodyweightReps)
    assertEquals("2026-11-14", pr.bestBodyweightDateIso)
    assertTrue(pr.repMaxPrs.isEmpty())
    assertTrue(pr.percentageLoads.isEmpty())
  }

  @Test
  fun `live new strength PR fires strictly on prior history beats and never on brand-new movements`() {
    val prior = listOf(
      session("s1", "2026-11-10", 1_000L, strengthEntry("a1_squat", "Back Squat", 3, "3", "110"))
    )
    val beatingDraft = DraftEntryInput(
      itemId = "a1_squat",
      exerciseName = "Back Squat",
      kind = BlockKind.STRENGTH,
      setsText = "3",
      repsText = "3",
      weightText = "115"
    )
    val matchingDraft = beatingDraft.copy(weightText = "110")
    val brandNewDraft = DraftEntryInput(
      itemId = "new_ohp",
      exerciseName = "Overhead Press",
      kind = BlockKind.STRENGTH,
      setsText = "3",
      repsText = "5",
      weightText = "60"
    )

    assertTrue(MovementPrAnalyzer.isNewStrengthPr(beatingDraft, prior))
    assertFalse(MovementPrAnalyzer.isNewStrengthPr(matchingDraft, prior))
    assertFalse(MovementPrAnalyzer.isNewStrengthPr(brandNewDraft, prior))
    assertFalse(MovementPrAnalyzer.isNewStrengthPr(beatingDraft, emptyList()))

    // Bodyweight PR check
    val bwPrior = listOf(session("bw1", "2026-11-10", 1_000L, strengthEntry("pu", "Pull-Ups", 3, "12", "BW")))
    val bwBeat = DraftEntryInput(
      itemId = "pu",
      exerciseName = "Pull-Ups",
      kind = BlockKind.STRENGTH,
      setLogs = listOf(SetLogInput(reps = "13", weightKg = "BW"))
    )
    assertTrue(MovementPrAnalyzer.isNewStrengthPr(bwBeat, bwPrior))
    assertFalse(MovementPrAnalyzer.isNewStrengthPr(bwBeat.copy(setLogs = listOf(SetLogInput("12", "BW"))), bwPrior))
  }

  @Test
  fun `repeat WOD benchmark timeline marks fastest FOR_TIME and highest AMRAP rounds as personal best`() {
    val forTimeCfg = WodConfig(format = WodFormat.FOR_TIME, rounds = 5)
    val amrapCfg = WodConfig(format = WodFormat.AMRAP, durationSec = 720)
    val emomCfg = WodConfig(
      format = WodFormat.EMOM,
      rounds = 10,
      movements = listOf(WodMovement("m1", "KB Swing", "15", "24"))
    )
    val sessions = listOf(
      session(
        "ft1", "2026-11-01", 1_000L,
        LoggedEntry("w_ft", "Fran", BlockKind.WOD, totalDurationSec = 620, wodConfig = forTimeCfg)
      ),
      session(
        "ft2", "2026-11-20", 2_000L,
        LoggedEntry("w_ft", "  fran ", BlockKind.WOD, totalDurationSec = 540, wodConfig = forTimeCfg)
      ),
      session(
        "am1", "2026-11-05", 1_500L,
        LoggedEntry("w_am", "Cindy", BlockKind.WOD, wodCompletedRounds = 7, wodConfig = amrapCfg)
      ),
      session(
        "am2", "2026-11-25", 3_000L,
        LoggedEntry("w_am", "Cindy", BlockKind.WOD, wodCompletedRounds = 9, wodConfig = amrapCfg)
      ),
      session(
        "em1", "2026-11-02", 1_100L,
        LoggedEntry("w_em", "Swing EMOM", BlockKind.WOD, wodCompletedRounds = 8, wodConfig = emomCfg)
      ),
      session(
        "em2", "2026-11-18", 2_100L,
        LoggedEntry("w_em", "Swing EMOM", BlockKind.WOD, wodCompletedRounds = 10, wodConfig = emomCfg)
      )
    )

    val ftPoints = MovementPrAnalyzer.analyzeWodBenchmarks(sessions, "w_ft", "Fran")
    assertEquals(2, ftPoints.size)
    assertEquals("10:20", ftPoints[0].scoreLabel)
    assertFalse(ftPoints[0].isPersonalBest)
    assertEquals("9:00", ftPoints[1].scoreLabel)
    assertTrue(ftPoints[1].isPersonalBest)

    val amPoints = MovementPrAnalyzer.analyzeWodBenchmarks(sessions, "w_am", "Cindy")
    assertEquals(2, amPoints.size)
    assertFalse(amPoints[0].isPersonalBest)
    assertTrue(amPoints[1].isPersonalBest)
    assertEquals("9 rds", amPoints[1].scoreLabel)

    val emPoints = MovementPrAnalyzer.analyzeWodBenchmarks(sessions, "w_em", "Swing EMOM")
    assertEquals(2, emPoints.size)
    assertFalse(emPoints[0].isPersonalBest)
    assertTrue(emPoints[1].isPersonalBest)
  }

  @Test
  fun `adversarial malformed inputs high-rep sets and empty history are handled safely`() {
    val emptyPr = MovementPrAnalyzer.analyzeStrengthPrs(emptyList(), "a1", "Back Squat")
    assertEquals(0, emptyPr.sessionCount)
    assertNull(emptyPr.bestE1rmKg)
    assertTrue(emptyPr.repMaxPrs.isEmpty())
    assertTrue(MovementPrAnalyzer.analyzeWodBenchmarks(emptyList(), "w1", "Fran").isEmpty())

    val adversarial = listOf(
      session(
        "bad1", "2026-11-01", 1_000L,
        strengthEntry("sq", "Back Squat", 3, "0, -5, max", "-100 / abc / NaN"),
        strengthEntry("sq", "Back Squat", 1, "20", "60"), // >15 reps: excluded from e1RM, valid 10+ RM
        strengthEntry("kb_sq", "Back Squat", 3, "5", "999") // Quick KB isolated: must not pollute standard squat
      )
    )
    val pr = MovementPrAnalyzer.analyzeStrengthPrs(adversarial, "sq", "Back Squat")
    assertNull(pr.bestE1rmKg)
    assertNull(pr.bestBodyweightReps)
    assertTrue(pr.percentageLoads.isEmpty())
    assertNotNull(pr.repMaxPrs.firstOrNull { it.targetReps == 10 })
    assertEquals(60.0, pr.repMaxPrs.first { it.targetReps == 10 }.weightKg, 1e-6)
  }

  @Test
  fun `cluster sets BW-to-weighted and 3xMax progressions and mixed EMOM benchmarks work accurately`() {
    // 1. Parenthesized 5D cluster sets "(10, 1, 3)" and multi-cluster "(5, 5), (5, 3)"
    val clusterSessions = listOf(
      session("c1", "2026-11-10", 1_000L, strengthEntry("a1_sq", "Back Squat", 5, "(10, 1, 3)", "106.5")),
      session("c2", "2026-11-12", 2_000L, strengthEntry("a1_sq", "Back Squat", 2, "(5, 5), (5, 3)", "100"))
    )
    val clusterPr = MovementPrAnalyzer.analyzeStrengthPrs(clusterSessions, "a1_sq", "Back Squat")
    assertEquals(106.5 * (1.0 + 10.0 / 30.0), clusterPr.bestE1rmKg!!, 1e-4)
    assertEquals(106.5, clusterPr.repMaxPrs.first { it.targetReps == 10 }.weightKg, 1e-6)

    // 2. BW -> BW+10 and Quick KB 3xMax ("max" @ 24 -> 28) NEW PR transitions (2-state)
    val bwPrior = listOf(session("bw1", "2026-11-10", 1_000L, strengthEntry("pu", "Pull-Ups", 3, "12", "BW")))
    val bwWeightedBeat = DraftEntryInput("pu", "Pull-Ups", BlockKind.STRENGTH, setsText = "3", repsText = "5", weightText = "BW+10")
    val bwSame = DraftEntryInput("pu", "Pull-Ups", BlockKind.STRENGTH, setsText = "3", repsText = "12", weightText = "BW")
    assertTrue(MovementPrAnalyzer.isNewStrengthPr(bwWeightedBeat, bwPrior))
    assertFalse(MovementPrAnalyzer.isNewStrengthPr(bwSame, bwPrior))

    val kbPrior = listOf(session("kb1", "2026-11-10", 1_000L, strengthEntry("kb_gob", "Goblet Squat", 3, "max", "24")))
    val kbBeat = DraftEntryInput("kb_gob", "Goblet Squat", BlockKind.STRENGTH, setMode = SetMode.THREE_X_MAX, setsText = "3", repsText = "max", weightText = "28")
    val kbSame = kbBeat.copy(weightText = "24")
    assertTrue(MovementPrAnalyzer.isNewStrengthPr(kbBeat, kbPrior))
    assertFalse(MovementPrAnalyzer.isNewStrengthPr(kbSame, kbPrior))

    // 3. Mixed EMOM: rounds=8 vs rounds=null with 12 kg must NOT compare kg against rounds
    val emom12 = WodConfig(format = WodFormat.EMOM, rounds = 10, movements = listOf(WodMovement("m1", "KB Swing", "15", "12")))
    val emom24 = WodConfig(format = WodFormat.EMOM, rounds = 10, movements = listOf(WodMovement("m1", "KB Swing", "15", "24")))
    val emom32 = WodConfig(format = WodFormat.EMOM, rounds = 10, movements = listOf(WodMovement("m1", "KB Swing", "15", "32")))
    val mixedEmom = listOf(
      session("e1", "2026-11-01", 1_000L, LoggedEntry("w_e", "Mixed EMOM", BlockKind.WOD, wodCompletedRounds = 8, wodConfig = emom12)),
      session("e2", "2026-11-08", 2_000L, LoggedEntry("w_e", "Mixed EMOM", BlockKind.WOD, wodCompletedRounds = null, wodConfig = emom12))
    )
    val mixedPts = MovementPrAnalyzer.analyzeWodBenchmarks(mixedEmom, "w_e", "Mixed EMOM")
    assertTrue(mixedPts[0].isPersonalBest)
    assertFalse(mixedPts[1].isPersonalBest)

    // 4. Load-only EMOM: 24 kg -> 32 kg marks 32 kg PB with "@ 32 kg" (never "PB Done")
    val loadEmom = listOf(
      session("l1", "2026-11-01", 1_000L, LoggedEntry("w_l", "Load EMOM", BlockKind.WOD, wodConfig = emom24)),
      session("l2", "2026-11-08", 2_000L, LoggedEntry("w_l", "Load EMOM", BlockKind.WOD, wodConfig = emom32))
    )
    val loadPts = MovementPrAnalyzer.analyzeWodBenchmarks(loadEmom, "w_l", "Load EMOM")
    assertFalse(loadPts[0].isPersonalBest)
    assertTrue(loadPts[1].isPersonalBest)
    assertEquals("@ 32 kg", loadPts[1].scoreLabel)

    // 5. Same-session multi-attempt WOD distinguishes winning entryIndex from losing attempt
    val ftCfg = WodConfig(format = WodFormat.FOR_TIME, rounds = 5)
    val sameSessionEntries = listOf(
      com.cyril.workouttracker.data.ExerciseHistoryEntry("s_same", "2026-11-15", "WOD Day", "9:00", "", com.cyril.workouttracker.data.ProgressionSignal.NONE,
        LoggedEntry("w_ft", "Fran", BlockKind.WOD, totalDurationSec = 540, wodConfig = ftCfg)),
      com.cyril.workouttracker.data.ExerciseHistoryEntry("s_same", "2026-11-15", "WOD Day", "10:20", "", com.cyril.workouttracker.data.ProgressionSignal.NONE,
        LoggedEntry("w_ft", "Fran", BlockKind.WOD, totalDurationSec = 620, wodConfig = ftCfg))
    )
    val samePts = MovementPrAnalyzer.analyzeWodBenchmarks(sameSessionEntries)
    assertEquals(listOf(0), samePts.filter { it.isPersonalBest }.map { it.entryIndex })
  }
}
