package com.cyril.workouttracker

import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.ExerciseCatalog
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutTimeMode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
}
