package com.cyril.workouttracker

import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SeedTemplates
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WorkoutSession
import java.io.File
import java.nio.file.Files
import org.junit.Assert.fail

internal fun buildFixtureSeed(): SeedTemplates.SeedBundle {
  val baselines = linkedMapOf(
    "a1_cossack_squat" to strengthEntry("a1_cossack_squat", "Cossack Squat", SetMode.NORMAL, 2, "10", "40", ProgressionSignal.PLUS),
    "a1_seated_good_mornings" to strengthEntry("a1_seated_good_mornings", "Seated Good Mornings", SetMode.NORMAL, 2, "10", "60", ProgressionSignal.PLUS),
    "a1_back_squat" to strengthEntry("a1_back_squat", "Back Squat", SetMode.DENSE, 5, "(10, 1, 3)", "104", ProgressionSignal.PLUS),
    "b1_atg_split_squat" to strengthEntry("b1_atg_split_squat", "ATG Split Squat", SetMode.DENSE, 5, "3", "50", ProgressionSignal.PLUS),
    "a3_rdl_stretch" to strengthEntry("a3_rdl_stretch", "RDL Stretch Focused", SetMode.DENSE, 5, "3", "110"),
    "b3_snatch_grip_dl" to strengthEntry("b3_snatch_grip_dl", "Snatch Grip DL", SetMode.DENSE, 5, "1", "143", ProgressionSignal.PLUS)
  )
  val templates = mapOf(
    "A_1" to DayTemplate(
      "A_1", WeekParity.A, 1, "Lower A",
      listOf(
        TemplateItem("a1_foot_juggling", "Foot Juggling", BlockKind.SKILL_PREP),
        TemplateItem("a1_cossack_squat", "Cossack Squat", BlockKind.STRENGTH, SetMode.NORMAL, "2×10", 2, "10"),
        TemplateItem("a1_poliquin_step_up", "Poliquin Step Up", BlockKind.STRENGTH, SetMode.NORMAL, "2×25", 2, "25"),
        TemplateItem("a1_seated_good_mornings", "Seated Good Mornings", BlockKind.STRENGTH, SetMode.NORMAL, "2×10", 2, "10"),
        TemplateItem("a1_back_squat", "Back Squat", BlockKind.STRENGTH, SetMode.DENSE, "5D (10, 1, 3)", 5, "(10, 1, 3)", kbSwapName = "Goblet Squat"),
        TemplateItem("a1_jumps", "Jumps", BlockKind.PLYO)
      )
    ),
    "B_1" to DayTemplate(
      "B_1", WeekParity.B, 1, "Lower B",
      listOf(TemplateItem("b1_atg_split_squat", "ATG Split Squat", BlockKind.STRENGTH, SetMode.DENSE, "5D ×3", 5, "3", quickOverrideId = "quick_atg_split_squat", quickOverrideReps = "5"))
    ),
    "A_2" to DayTemplate(
      "A_2", WeekParity.A, 2, "Short Intervals",
      listOf(TemplateItem("a2_intervals_short", "Intervals (short)", BlockKind.INTERVAL, targetPrescription = "Short intervals", defaultIntervals = 8, defaultWorkSec = 30, defaultRestSec = 90))
    ),
    "B_2" to DayTemplate(
      "B_2", WeekParity.B, 2, "Long Intervals",
      listOf(TemplateItem("b2_intervals_long", "Intervals (long)", BlockKind.INTERVAL, targetPrescription = "Long intervals", defaultIntervals = 4, defaultWorkSec = 240, defaultRestSec = 180))
    ),
    "A_3" to DayTemplate(
      "A_3", WeekParity.A, 3, "Hinge A",
      listOf(TemplateItem("a3_rdl_stretch", "RDL Stretch Focused", BlockKind.STRENGTH, SetMode.DENSE, "5D ×3", 5, "3", kbSwapName = "KB Swings"))
    ),
    "B_3" to DayTemplate(
      "B_3", WeekParity.B, 3, "Hinge B",
      listOf(
        TemplateItem("b3_juggling_math", "Juggling + Math", BlockKind.SKILL_PREP),
        TemplateItem("b3_speed_drop_lunges", "Speed Drop Lunges", BlockKind.PLYO),
        TemplateItem("b3_bounds", "Bounds", BlockKind.PLYO),
        TemplateItem("b3_sprints", "Sprints", BlockKind.PLYO),
        TemplateItem("b3_snatch_grip_dl", "Snatch Grip DL", BlockKind.STRENGTH, SetMode.DENSE, "5D ×1", 5, "1", kbSwapName = "KB Swings"),
        TemplateItem("b3_nordic_hamstring_curl", "Nordic Hamstring Curl", BlockKind.STRENGTH, SetMode.DENSE, "5D ×5", 5, "5")
      )
    ),
    "A_4" to DayTemplate(
      "A_4", WeekParity.A, 4, "Zone 1–2",
      listOf(TemplateItem("a4_zone_1_2_cardio", "Zone 1–2 Cardio", BlockKind.INTERVAL, targetPrescription = "1h", defaultIntervals = 1, defaultWorkSec = 3600, defaultRestSec = 0))
    ),
    "B_4" to DayTemplate("B_4", WeekParity.B, 4, "Zone 1–2"),
    "A_5" to DayTemplate(
      "A_5", WeekParity.A, 5, "Upper A",
      listOf(
        TemplateItem("a5_atg_dip_bars", "ATG Dip on Bars", BlockKind.STRENGTH, SetMode.DENSE, "5D ×5", 5, "5"),
        TemplateItem("a5_pull_up_chin_up", "Pull Up / Chin Up", BlockKind.STRENGTH, SetMode.DENSE, "5D ×3+", 5, "3+")
      )
    ),
    "B_5" to DayTemplate(
      "B_5", WeekParity.B, 5, "Upper B",
      listOf(
        TemplateItem("b5_overhead_press", "Overhead Press", BlockKind.STRENGTH, SetMode.DENSE, "5D ×5", 5, "5", kbSwapName = "KB Overhead Press"),
        TemplateItem("b5_row_on_slings", "Row on slings", BlockKind.STRENGTH, SetMode.DENSE, "5D ×5", 5, "5", kbSwapName = "KB Row")
      )
    ),
    "A_6" to DayTemplate("A_6", WeekParity.A, 6, "Rest / Open"),
    "A_7" to DayTemplate("A_7", WeekParity.A, 7, "Rest / Open"),
    "B_6" to DayTemplate("B_6", WeekParity.B, 6, "Rest / Open"),
    "B_7" to DayTemplate("B_7", WeekParity.B, 7, "Rest / Open")
  )
  return SeedTemplates.SeedBundle(templates, baselines, SeedTemplates.defaultStarterTimerPresets())
}

internal fun seedState(seed: SeedTemplates.SeedBundle = buildFixtureSeed(), version: Int = 1) = PersistedAppState(
  seededVersion = version,
  templates = seed.templates,
  seedBaselines = seed.baselines,
  latestByItem = seed.baselines,
  timerPresets = seed.timerPresets
)

internal fun strengthEntry(
  id: String,
  name: String,
  mode: SetMode = SetMode.NORMAL,
  sets: Int = 2,
  reps: String = "10",
  weight: String? = null,
  signal: ProgressionSignal = ProgressionSignal.NONE,
  date: String = "Seed",
  note: String = ""
) = LoggedEntry(id, name, BlockKind.STRENGTH, mode, sets, reps, weight, difficultyNote = note, progressionSignal = signal, loggedDateIso = date)

internal fun intervalEntry(
  id: String,
  name: String,
  intervals: Int,
  workSec: Int,
  restSec: Int,
  watts: Int?,
  totalDurationSec: Int,
  date: String,
  signal: ProgressionSignal = ProgressionSignal.NONE,
  note: String = ""
) = LoggedEntry(id, name, BlockKind.INTERVAL, intervals = intervals, workSec = workSec, restSec = restSec, avgPowerWatts = watts, totalDurationSec = totalDurationSec, difficultyNote = note, progressionSignal = signal, loggedDateIso = date)

internal fun strengthDraft(
  id: String,
  name: String,
  mode: SetMode = SetMode.NORMAL,
  sets: String = "2",
  reps: String = "10",
  weight: String = "",
  signal: ProgressionSignal = ProgressionSignal.NONE,
  completed: Boolean = true,
  note: String = ""
) = DraftEntryInput(id, name, BlockKind.STRENGTH, completed, mode, sets, reps, weight, difficultyNote = note, progressionSignal = signal)

internal fun intervalDraft(
  id: String,
  name: String,
  intervals: String = "8",
  work: String = "20",
  rest: String = "10",
  watts: String = "",
  durationMin: String = "",
  signal: ProgressionSignal = ProgressionSignal.NONE,
  note: String = ""
) = DraftEntryInput(id, name, BlockKind.INTERVAL, true, intervalsText = intervals, workSecText = work, restSecText = rest, avgPowerText = watts, durationMinText = durationMin, difficultyNote = note, progressionSignal = signal)

internal inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
  try {
    block()
  } catch (t: Throwable) {
    if (t is T) return t
    fail("Expected ${T::class.simpleName}, got ${t::class.simpleName}: ${t.message}")
  }
  fail("Expected ${T::class.simpleName}, but no exception was thrown")
  throw AssertionError("unreachable")
}

internal inline fun withTempDir(prefix: String, block: (File) -> Unit) {
  val dir = Files.createTempDirectory(prefix).toFile()
  try {
    block(dir)
  } finally {
    dir.deleteRecursively()
  }
}

internal fun session(
  id: String,
  date: String,
  completedAt: Long,
  slotId: String? = null,
  title: String,
  entries: List<LoggedEntry>,
  updatedAt: Long = 0L
) = WorkoutSession(id, date, completedAt, updatedAt, slotId, title, entries)
