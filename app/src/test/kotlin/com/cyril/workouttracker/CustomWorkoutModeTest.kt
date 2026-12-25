package com.cyril.workouttracker

import com.cyril.workouttracker.data.ActiveWorkoutDraftsSnapshot
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CustomWorkoutMode
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.ui.train.resolveSlidingSegmentKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomWorkoutModeTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private val templateA1 = DayTemplate(
    slotId = "A_1",
    week = WeekParity.A,
    dayOfWeek = 1,
    title = "Strength A1",
    items = listOf(
      TemplateItem(id = "plyo_1", exerciseName = "Box Jump", kind = BlockKind.PLYO, defaultSets = 3, defaultReps = "5"),
      TemplateItem(id = "str_norm", exerciseName = "Back Squat", kind = BlockKind.STRENGTH, defaultSetMode = SetMode.NORMAL, defaultSets = 4, defaultReps = "5", targetPrescription = "4×5"),
      TemplateItem(id = "str_dense", exerciseName = "KB Press", kind = BlockKind.STRENGTH, defaultSetMode = SetMode.DENSE, defaultSets = 5, defaultReps = "5", targetPrescription = "5D ×5")
    )
  )

  private val templateB1 = DayTemplate(
    slotId = "B_1",
    week = WeekParity.B,
    dayOfWeek = 1,
    title = "Strength B1",
    items = listOf(
      TemplateItem(id = "str_b1", exerciseName = "Deadlift", kind = BlockKind.STRENGTH, defaultSetMode = SetMode.NORMAL, defaultSets = 3, defaultReps = "5", targetPrescription = "3×5")
    )
  )

  @Test
  fun customModeFilteringAndHalvingLeaveFullDraftsUntouched() {
    val plyoDense = CustomWorkoutMode(
      id = "pd",
      name = "Plyo + Dense",
      kinds = setOf(BlockKind.PLYO, BlockKind.STRENGTH),
      strengthSetModes = setOf(SetMode.DENSE),
      halveNormalSets = false
    )
    val quickNormal = CustomWorkoutMode(
      id = "qn",
      name = "Half Normal",
      kinds = setOf(BlockKind.STRENGTH),
      strengthSetModes = setOf(SetMode.NORMAL),
      halveNormalSets = true
    )

    val pdDrafts = WorkoutDraftBuilder.buildCustomDrafts(templateA1, plyoDense, emptyMap())
    assertEquals(listOf("plyo_1", "str_dense"), pdDrafts.map { it.itemId })

    val qnDrafts = WorkoutDraftBuilder.buildCustomDrafts(templateA1, quickNormal, emptyMap())
    assertEquals(listOf("str_norm"), qnDrafts.map { it.itemId })
    assertEquals("2", qnDrafts.single().setsText)

    val fullDrafts = WorkoutDraftBuilder.buildDrafts(templateA1, WorkoutTimeMode.FULL, emptyMap())
    assertEquals("4", fullDrafts.first { it.itemId == "str_norm" }.setsText)
    assertEquals(
      "2×5",
      WorkoutDraftBuilder.prescriptionForDraft(templateA1.items[1], qnDrafts.single(), WorkoutTimeMode.FULL, quickNormal)
    )
    assertEquals(
      "Strength A1 • Half Normal",
      WorkoutDraftBuilder.buildSessionTitle(templateA1.title, WorkoutTimeMode.FULL, quickNormal)
    )
  }

  @Test
  fun perDayAvailabilityAndFallbackResolveCorrectly() {
    val intervalOnly = CustomWorkoutMode(
      id = "int",
      name = "Intervals",
      kinds = setOf(BlockKind.INTERVAL)
    )
    val normalMode = CustomWorkoutMode(
      id = "norm",
      name = "Main Lifts",
      kinds = setOf(BlockKind.STRENGTH),
      strengthSetModes = setOf(SetMode.NORMAL)
    )
    val state = PersistedAppState(
      templates = mapOf("A_1" to templateA1, "B_1" to templateB1),
      customWorkoutModes = listOf(intervalOnly, normalMode)
    )

    assertEquals(listOf("norm"), WorkoutDraftBuilder.availableCustomModes(templateA1, state.customWorkoutModes).map { it.id })
    assertEquals("CUSTOM_norm", WorkoutDraftBuilder.draftKeySuffix(WorkoutTimeMode.FULL, normalMode))
    assertNull(WorkoutDraftBuilder.resolveEffectiveCustomMode(templateB1, state.customWorkoutModes, "int"))
    assertEquals(
      "FULL",
      WorkoutDraftBuilder.draftKeySuffix(
        WorkoutTimeMode.FULL,
        WorkoutDraftBuilder.resolveEffectiveCustomMode(templateB1, state.customWorkoutModes, "int")
      )
    )

    val resolvedFallback = WorkoutDraftBuilder.resolveOrMigrateSlotDrafts(
      draftKey = "2026-12-24|B_1|FULL",
      slotKey = "B_1",
      selectedTimeMode = WorkoutTimeMode.FULL,
      draftsBySlot = emptyMap(),
      activeDraftKeys = emptySet(),
      state = state,
      customSlotKey = "CUSTOM_ACTIVE",
      selectedCustomModeId = "int"
    )
    assertEquals(listOf("str_b1"), resolvedFallback.drafts.map { it.itemId })
  }

  @Test
  fun persistedStateAndSnapshotRoundTripAndLegacyDecode() {
    val mode = CustomWorkoutMode(
      id = "cm_abc",
      name = "Express",
      kinds = setOf(BlockKind.STRENGTH),
      strengthSetModes = setOf(SetMode.NORMAL),
      halveNormalSets = true,
      updatedAtEpochMs = 1_000L
    )
    val originalState = PersistedAppState(customWorkoutModes = listOf(mode))
    val encrypted = VaultCrypto.encryptState(originalState, "test-pass")
    val decryptedState = VaultCrypto.decryptState(encrypted, "test-pass")
    assertEquals(listOf(mode), decryptedState.customWorkoutModes)

    val snap = ActiveWorkoutDraftsSnapshot(selectedTimeMode = WorkoutTimeMode.FULL, selectedCustomModeId = "cm_abc")
    val decodedSnap = json.decodeFromString<ActiveWorkoutDraftsSnapshot>(json.encodeToString(snap))
    assertEquals("cm_abc", decodedSnap.selectedCustomModeId)

    val legacyState = json.decodeFromString<PersistedAppState>("""{"seededVersion":1}""")
    assertTrue(legacyState.customWorkoutModes.isEmpty())
    assertTrue(legacyState.deletedCustomModeIds.isEmpty())

    val legacySnap = json.decodeFromString<ActiveWorkoutDraftsSnapshot>("""{"isCustomMode":false}""")
    assertNull(legacySnap.selectedCustomModeId)
  }

  @Test
  fun reducerSaveDeleteAndMergeHonorTombstones() {
    val m1 = CustomWorkoutMode(id = "m1", name = "A", kinds = setOf(BlockKind.PLYO))
    val m2 = CustomWorkoutMode(id = "m2", name = "B", kinds = setOf(BlockKind.WOD))

    val localAfterSave = SessionStateReducer.saveCustomWorkoutMode(PersistedAppState(), m1, nowEpochMs = 100L)
    val localAfterSecond = SessionStateReducer.saveCustomWorkoutMode(localAfterSave, m2, nowEpochMs = 200L)
    val localDeleted = SessionStateReducer.deleteCustomWorkoutMode(localAfterSecond, "m1", nowEpochMs = 300L)

    val remoteStale = SessionStateReducer.saveCustomWorkoutMode(PersistedAppState(), m1, nowEpochMs = 150L)
    val merged = SessionStateReducer.mergeStates(localDeleted, remoteStale)

    assertEquals(listOf("m2"), merged.customWorkoutModes.map { it.id })
    assertNotNull(merged.deletedCustomModeIds["m1"])
  }

  @Test
  fun customModeSaveReconcilesDraftsAndDeleteStripsKeys() {
    val orig = CustomWorkoutMode(id = "cm1", name = "Main", kinds = setOf(BlockKind.STRENGTH), strengthSetModes = setOf(SetMode.NORMAL))
    val edited = orig.copy(kinds = setOf(BlockKind.PLYO, BlockKind.STRENGTH), strengthSetModes = setOf(SetMode.DENSE), updatedAtEpochMs = 500L)
    val state = PersistedAppState(templates = mapOf("A_1" to templateA1, "B_1" to templateB1), customWorkoutModes = listOf(edited))
    val dirtyA1 = "2026-12-24|A_1|CUSTOM_cm1"
    val dirtyB1 = "2026-12-24|B_1|CUSTOM_cm1"
    val cleanA1 = "2026-12-25|A_1|CUSTOM_cm1"
    val fullA1 = "2026-12-24|A_1|FULL"
    val drafts = mapOf(
      dirtyA1 to WorkoutDraftBuilder.buildCustomDrafts(templateA1, orig, emptyMap()),
      dirtyB1 to WorkoutDraftBuilder.buildCustomDrafts(templateB1, orig, emptyMap()),
      cleanA1 to WorkoutDraftBuilder.buildCustomDrafts(templateA1, orig, emptyMap()),
      fullA1 to WorkoutDraftBuilder.buildDrafts(templateA1, WorkoutTimeMode.FULL, emptyMap())
    )
    val active = setOf(dirtyA1, dirtyB1, fullA1)

    val (reconciled, nextActive) = WorkoutDraftBuilder.reconcileDraftsOnCustomModeSave(edited, state, drafts, active)
    assertEquals(listOf("plyo_1", "str_dense"), reconciled[dirtyA1]?.map { it.itemId })
    assertNull(reconciled[dirtyB1]) // B_1 has no PLYO or DENSE items
    assertNull(reconciled[cleanA1]) // clean preview dropped
    assertEquals(setOf(dirtyA1, fullA1), nextActive)

    val (stripped, strippedActive) = WorkoutDraftBuilder.stripCustomModeDrafts("cm1", reconciled, nextActive)
    assertEquals(setOf(fullA1), stripped.keys)
    assertEquals(setOf(fullA1), strippedActive)
  }

  @Test
  fun slidingPillSegmentResolutionCoversBoundsClampingAndFallback() {
    val weekKeys = listOf("A", "B", "CUSTOM")
    val weekBounds = mapOf("A" to (0f to 100f), "B" to (104f to 100f), "CUSTOM" to (208f to 100f))
    assertEquals("A", resolveSlidingSegmentKey(20f, 308, weekKeys, weekBounds))
    assertEquals("B", resolveSlidingSegmentKey(150f, 308, weekKeys, weekBounds))
    assertEquals("CUSTOM", resolveSlidingSegmentKey(290f, 308, weekKeys, weekBounds))
    assertEquals("A", resolveSlidingSegmentKey(-40f, 308, weekKeys, weekBounds))
    assertEquals("CUSTOM", resolveSlidingSegmentKey(500f, 308, weekKeys, weekBounds))
    assertEquals("B", resolveSlidingSegmentKey(103f, 308, weekKeys, weekBounds))

    val dayKeys = (1..7).map { it.toString() }
    val dayBounds = (1..7).associate { d -> d.toString() to (((d - 1) * 48f) to 46f) }
    assertEquals("1", resolveSlidingSegmentKey(10f, 334, dayKeys, dayBounds))
    assertEquals("4", resolveSlidingSegmentKey(160f, 334, dayKeys, dayBounds))
    assertEquals("7", resolveSlidingSegmentKey(320f, 334, dayKeys, dayBounds))
    assertNull(resolveSlidingSegmentKey(10f, 0, dayKeys, dayBounds))
    assertNull(resolveSlidingSegmentKey(10f, 334, emptyList(), dayBounds))
  }

  @Test
  fun sanitizedCustomModesCleanPipeIdsAndSplitDraftKeyReconcilesSafely() {
    val dirtyMode = CustomWorkoutMode(
      id = "  fast|kb  ",
      name = "   ",
      kinds = setOf(BlockKind.PLYO),
      strengthSetModes = emptySet(),
      halveNormalSets = true
    )
    val afterSave = SessionStateReducer.saveCustomWorkoutMode(PersistedAppState(), dirtyMode, nowEpochMs = 42L)
    val saved = afterSave.customWorkoutModes.single()
    assertEquals("fast_kb", saved.id)
    assertEquals("Custom", saved.name)
    assertEquals(false, saved.halveNormalSets)

    val imported = SessionStateReducer.parseImportJson(
      """{"seededVersion":1,"customWorkoutModes":[{"id":"pipe|id","name":"  Quick ","kinds":["STRENGTH"],"strengthSetModes":["NORMAL"],"halveNormalSets":true}]}"""
    ).customWorkoutModes.single()
    assertEquals("pipe_id", imported.id)
    assertEquals("Quick", imported.name)
    assertTrue(imported.halveNormalSets)

    // Even if a legacy persisted draft key contained an extra '|', 3-part key splitting clears siblings and reconciles without downgrading to FULL
    val legacyPipeMode = CustomWorkoutMode(id = "raw|pipe", name = "Plyo", kinds = setOf(BlockKind.PLYO))
    val stateWithLegacy = PersistedAppState(templates = mapOf("A_1" to templateA1), customWorkoutModes = listOf(legacyPipeMode))
    val pipeDraftKey = "2026-12-25|A_1|CUSTOM_raw|pipe"
    val siblingFullKey = "2026-12-25|A_1|FULL"
    val allDrafts = mapOf(
      pipeDraftKey to WorkoutDraftBuilder.buildCustomDrafts(templateA1, legacyPipeMode, emptyMap()),
      siblingFullKey to WorkoutDraftBuilder.buildDrafts(templateA1, WorkoutTimeMode.FULL, emptyMap())
    )
    val (reconciled, reconciledKeys) = WorkoutDraftBuilder.reconcileDirtyDraftsOnTemplateEdit(
      templateA1, stateWithLegacy, allDrafts, setOf(pipeDraftKey)
    )
    assertEquals(listOf("plyo_1"), reconciled[pipeDraftKey]?.map { it.itemId })
    assertEquals(setOf(pipeDraftKey), reconciledKeys)

    val (cleared, clearedKeys) = WorkoutDraftBuilder.clearCompletedOrResetSlotDrafts(
      pipeDraftKey, "A_1", "CUSTOM_ACTIVE", allDrafts, setOf(pipeDraftKey, siblingFullKey)
    )
    assertTrue(cleared.isEmpty() && clearedKeys.isEmpty())
  }
}
