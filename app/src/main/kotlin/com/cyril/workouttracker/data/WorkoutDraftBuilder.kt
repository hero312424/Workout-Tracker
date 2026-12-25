package com.cyril.workouttracker.data

import java.util.UUID

data class ResolvedSlotDrafts(
  val drafts: List<DraftEntryInput>,
  val migratedFromKey: String? = null,
  val wasAlreadyCached: Boolean = false
)

/**
 * Pure builder for workout session drafts across [WorkoutTimeMode]s (`FULL`, `HALF_SETS`,
 * `PLYO_AND_5D`, `QUICK_KB`), ensuring short-time workouts never corrupt full set counts or
 * overwrite barbell baselines with kettlebell weights.
 */
object WorkoutDraftBuilder {

  const val CUSTOM_MODE_KEY_PREFIX = "CUSTOM_"

  private fun splitDraftKey(key: String): List<String> = key.split('|', limit = 3)

  fun sharedKbItemId(kbSwapName: String): String =
    "kb_${TemplateQuickImportParser.slugify(kbSwapName)}"

  fun matchingItems(template: DayTemplate, customMode: CustomWorkoutMode): List<TemplateItem> =
    template.items.filter { item ->
      item.kind in customMode.kinds &&
        (item.kind != BlockKind.STRENGTH || item.defaultSetMode in customMode.strengthSetModes)
    }

  fun availableCustomModes(
    template: DayTemplate?,
    modes: List<CustomWorkoutMode>
  ): List<CustomWorkoutMode> {
    if (template == null || template.items.isEmpty() || modes.isEmpty()) return emptyList()
    return modes.filter { matchingItems(template, it).isNotEmpty() }
  }

  fun resolveEffectiveCustomMode(
    template: DayTemplate?,
    modes: List<CustomWorkoutMode>,
    selectedCustomModeId: String?
  ): CustomWorkoutMode? {
    if (selectedCustomModeId.isNullOrBlank()) return null
    return availableCustomModes(template, modes).firstOrNull { it.id == selectedCustomModeId }
  }

  fun draftKeySuffix(timeMode: WorkoutTimeMode, customMode: CustomWorkoutMode?): String =
    if (customMode != null) "$CUSTOM_MODE_KEY_PREFIX${customMode.id}" else timeMode.name

  fun availableTimeModes(template: DayTemplate?): List<WorkoutTimeMode> {
    if (template == null || template.items.isEmpty()) return listOf(WorkoutTimeMode.FULL)
    val hasNormalStrength = template.items.any {
      it.kind == BlockKind.STRENGTH && it.defaultSetMode == SetMode.NORMAL
    }
    val hasPlyoOrDense = template.items.any {
      it.kind == BlockKind.PLYO || (it.kind == BlockKind.STRENGTH && it.defaultSetMode == SetMode.DENSE)
    }
    val hasDense = template.items.any {
      it.kind == BlockKind.STRENGTH && it.defaultSetMode == SetMode.DENSE
    }
    return buildList {
      add(WorkoutTimeMode.FULL)
      if (hasNormalStrength) add(WorkoutTimeMode.HALF_SETS)
      if (hasPlyoOrDense) add(WorkoutTimeMode.PLYO_AND_5D)
      if (hasDense) add(WorkoutTimeMode.QUICK_KB)
    }
  }

  fun buildDrafts(
    template: DayTemplate,
    timeMode: WorkoutTimeMode,
    latestByItem: Map<String, LoggedEntry>,
    weightStepKg: Double = 2.5,
    repStep: Int = 1,
    sessions: List<WorkoutSession> = emptyList(),
    seedBaselines: Map<String, LoggedEntry> = emptyMap(),
    defaultStrengthSignal: ProgressionSignal = ProgressionSignal.EQUAL
  ): List<DraftEntryInput> {
    fun latestFor(item: TemplateItem): LoggedEntry? = ExerciseCatalog.resolveLatestEntry(
      itemId = item.id,
      exerciseName = item.exerciseName,
      kind = item.kind,
      sessions = sessions,
      seedBaselines = seedBaselines,
      latestByItem = latestByItem
    )

    return when (timeMode) {
      WorkoutTimeMode.FULL -> {
        template.items.map { item -> buildFullDraftItem(item, latestFor(item), weightStepKg, repStep, defaultStrengthSignal) }
      }

      WorkoutTimeMode.HALF_SETS -> {
        template.items.map { item ->
          val latest = latestFor(item)
          val full = buildFullDraftItem(item, latest, weightStepKg, repStep, defaultStrengthSignal)
          halveNormalStrengthDraft(item, latest, full)
        }
      }

      WorkoutTimeMode.PLYO_AND_5D -> {
        template.items
          .filter { item ->
            item.kind == BlockKind.PLYO ||
              (item.kind == BlockKind.STRENGTH && item.defaultSetMode == SetMode.DENSE)
          }
          .map { item -> buildFullDraftItem(item, latestFor(item), weightStepKg, repStep, defaultStrengthSignal) }
      }

      WorkoutTimeMode.QUICK_KB -> {
        template.items
          .filter { item -> item.kind == BlockKind.STRENGTH && item.defaultSetMode == SetMode.DENSE }
          .map { item -> buildQuickKbDraftItem(item, latestByItem, sessions, seedBaselines, weightStepKg, repStep, defaultStrengthSignal) }
      }
    }
  }

  private fun halveNormalStrengthDraft(
    item: TemplateItem,
    latest: LoggedEntry?,
    full: DraftEntryInput
  ): DraftEntryInput {
    if (item.kind != BlockKind.STRENGTH || full.setMode != SetMode.NORMAL) return full
    val baseSets = item.defaultSets ?: latest?.setsCompleted ?: full.setsText.toIntOrNull() ?: 2
    return full.copy(setsText = (baseSets / 2).coerceAtLeast(1).toString())
  }

  fun buildCustomDrafts(
    template: DayTemplate,
    customMode: CustomWorkoutMode,
    latestByItem: Map<String, LoggedEntry>,
    weightStepKg: Double = 2.5,
    repStep: Int = 1,
    sessions: List<WorkoutSession> = emptyList(),
    seedBaselines: Map<String, LoggedEntry> = emptyMap(),
    defaultStrengthSignal: ProgressionSignal = ProgressionSignal.EQUAL
  ): List<DraftEntryInput> = matchingItems(template, customMode).map { item ->
    val latest = ExerciseCatalog.resolveLatestEntry(
      itemId = item.id,
      exerciseName = item.exerciseName,
      kind = item.kind,
      sessions = sessions,
      seedBaselines = seedBaselines,
      latestByItem = latestByItem
    )
    val full = buildFullDraftItem(item, latest, weightStepKg, repStep, defaultStrengthSignal)
    if (customMode.halveNormalSets) halveNormalStrengthDraft(item, latest, full) else full
  }

  fun buildSessionTitle(
    baseTitle: String,
    timeMode: WorkoutTimeMode,
    customMode: CustomWorkoutMode? = null
  ): String {
    val clean = baseTitle.ifBlank { "Workout" }
    return if (customMode != null) "$clean • ${customMode.name}" else "$clean${timeMode.sessionSuffix()}"
  }

  fun prescriptionForDraft(
    templateItem: TemplateItem?,
    draft: DraftEntryInput,
    timeMode: WorkoutTimeMode,
    customMode: CustomWorkoutMode? = null
  ): String {
    if (customMode == null && timeMode == WorkoutTimeMode.QUICK_KB) {
      if (draft.setMode == SetMode.THREE_X_MAX) return "3×Max (to failure, 1:00 rest)"
      val overrideReps = templateItem?.quickOverrideReps.orEmpty()
      if (overrideReps.isNotBlank()) return "5D ×$overrideReps"
    }
    val isHalved = customMode?.halveNormalSets == true || (customMode == null && timeMode == WorkoutTimeMode.HALF_SETS)
    if (isHalved && draft.kind == BlockKind.STRENGTH && draft.setMode == SetMode.NORMAL) {
      val reps = templateItem?.defaultReps.orEmpty()
      return if (reps.isNotBlank()) "${draft.setsText}×$reps" else draft.setsText
    }
    if (draft.kind == BlockKind.WOD) {
      val wod = draft.wodConfig ?: templateItem?.wodConfig
      return wod?.compactSummary().orEmpty().ifBlank { templateItem?.targetPrescription.orEmpty() }
    }
    return templateItem?.targetPrescription.orEmpty()
  }

  fun buildFullDraftItem(
    item: TemplateItem,
    latest: LoggedEntry?,
    weightStepKg: Double = 2.5,
    repStep: Int = 1,
    defaultStrengthSignal: ProgressionSignal = ProgressionSignal.EQUAL
  ): DraftEntryInput {
    if (item.kind == BlockKind.WOD) {
      val hydratedWod = hydrateWodConfig(item.wodConfig, latest?.wodConfig)
      return DraftEntryInput(
        itemId = item.id,
        exerciseName = item.exerciseName,
        kind = BlockKind.WOD,
        isCompleted = false,
        setMode = SetMode.NORMAL,
        difficultyNote = "",
        progressionSignal = ProgressionSignal.EQUAL,
        wodConfig = hydratedWod
      )
    }
    val mode = item.defaultSetMode
    // Prefer template's defaultSets in FULL mode so logging a HALF_SETS session never shrinks future FULL sessions
    val defaultSets = item.defaultSets
      ?: latest?.setsCompleted
      ?: when (mode) {
        SetMode.DENSE -> 5
        SetMode.THREE_X_MAX -> 3
        SetMode.NORMAL -> null
      }
    val (progWeight, progReps) = if (item.kind == BlockKind.STRENGTH && latest != null) {
      SetLogHelper.applyProgression(
        rawWeight = latest.weightKg,
        rawReps = latest.repsCompleted,
        signal = latest.progressionSignal,
        weightStepKg = weightStepKg,
        repStep = repStep
      )
    } else {
      latest?.weightKg.orEmpty() to latest?.repsCompleted.orEmpty()
    }
    val isStrength = item.kind == BlockKind.STRENGTH
    return DraftEntryInput(
      itemId = item.id,
      exerciseName = item.exerciseName,
      kind = item.kind,
      isCompleted = false,
      setMode = mode,
      setsText = defaultSets?.toString().orEmpty(),
      repsText = progReps.ifBlank { item.defaultReps },
      weightText = progWeight,
      intervalsText = if (isStrength) "" else (item.defaultIntervals ?: latest?.intervals)?.toString().orEmpty(),
      workSecText = when {
        isStrength && mode == SetMode.DENSE -> (item.defaultWorkSec ?: 60).toString()
        isStrength -> ""
        else -> (item.defaultWorkSec ?: latest?.workSec)?.toString().orEmpty()
      },
      restSecText = when {
        isStrength && mode == SetMode.THREE_X_MAX -> (item.defaultRestSec ?: 60).toString()
        isStrength && mode == SetMode.NORMAL -> item.defaultRestSec?.toString().orEmpty()
        isStrength -> ""
        else -> (item.defaultRestSec ?: latest?.restSec)?.toString().orEmpty()
      },
      avgPowerText = latest?.avgPowerWatts?.toString().orEmpty(),
      difficultyNote = "",
      progressionSignal = if (isStrength) AppSettings.clampDefaultStrengthProgressionSignal(defaultStrengthSignal) else ProgressionSignal.EQUAL
    )
  }

  private fun hydrateWodConfig(templateWod: WodConfig?, latestWod: WodConfig?): WodConfig {
    val base = (templateWod ?: latestWod ?: WodConfig()).sanitized()
    if (templateWod == null || latestWod == null || latestWod.movements.isEmpty()) return base
    val prevById = latestWod.movements.associateBy { it.id }
    val prevByKey = latestWod.movements.associateBy { ExerciseCatalog.canonicalExerciseKey(it.exerciseName) }
    return base.copy(
      movements = base.movements.map { mv ->
        val prev = prevById[mv.id] ?: prevByKey[ExerciseCatalog.canonicalExerciseKey(mv.exerciseName)]
        if (prev != null && prev.weightKg.isNotBlank()) mv.copy(weightKg = prev.weightKg) else mv
      }
    )
  }

  private fun buildQuickKbDraftItem(
    item: TemplateItem,
    latestByItem: Map<String, LoggedEntry>,
    sessions: List<WorkoutSession> = emptyList(),
    seedBaselines: Map<String, LoggedEntry> = emptyMap(),
    weightStepKg: Double = 2.5,
    repStep: Int = 1,
    defaultStrengthSignal: ProgressionSignal = ProgressionSignal.EQUAL
  ): DraftEntryInput {
    val kbSwap = item.kbSwapName.trim()
    val clampedStrengthSignal = AppSettings.clampDefaultStrengthProgressionSignal(defaultStrengthSignal)
    if (kbSwap.isNotEmpty()) {
      val kbId = sharedKbItemId(kbSwap)
      val latestKb = latestByItem[kbId]
      val (progWeight, progReps) = if (latestKb != null) {
        SetLogHelper.applyProgression(
          rawWeight = latestKb.weightKg,
          rawReps = latestKb.repsCompleted,
          signal = latestKb.progressionSignal,
          weightStepKg = weightStepKg,
          repStep = repStep
        )
      } else {
        "" to ""
      }
      return DraftEntryInput(
        itemId = kbId,
        exerciseName = kbSwap,
        kind = BlockKind.STRENGTH,
        isCompleted = false,
        setMode = SetMode.THREE_X_MAX,
        setsText = "3",
        repsText = progReps.ifBlank { "max" },
        weightText = progWeight,
        restSecText = (item.defaultRestSec ?: 60).toString(),
        difficultyNote = "",
        progressionSignal = clampedStrengthSignal
      )
    }

    val quickId = item.quickOverrideId.trim()
    if (quickId.isNotEmpty()) {
      val latestQuick = latestByItem[quickId]
      val (progWeight, progReps) = if (latestQuick != null) {
        SetLogHelper.applyProgression(
          rawWeight = latestQuick.weightKg,
          rawReps = latestQuick.repsCompleted,
          signal = latestQuick.progressionSignal,
          weightStepKg = weightStepKg,
          repStep = repStep
        )
      } else {
        "" to ""
      }
      return DraftEntryInput(
        itemId = quickId,
        exerciseName = item.exerciseName,
        kind = BlockKind.STRENGTH,
        isCompleted = false,
        setMode = SetMode.DENSE,
        setsText = "5",
        repsText = progReps.ifBlank { item.quickOverrideReps.ifBlank { item.defaultReps } },
        weightText = progWeight,
        workSecText = (item.defaultWorkSec ?: 60).toString(),
        difficultyNote = "",
        progressionSignal = clampedStrengthSignal
      )
    }

    val latest = ExerciseCatalog.resolveLatestEntry(
      itemId = item.id,
      exerciseName = item.exerciseName,
      kind = item.kind,
      sessions = sessions,
      seedBaselines = seedBaselines,
      latestByItem = latestByItem
    )
    return buildFullDraftItem(item, latest, weightStepKg, repStep, defaultStrengthSignal)
  }

  fun resolveOrMigrateSlotDrafts(
    draftKey: String,
    slotKey: String,
    selectedTimeMode: WorkoutTimeMode,
    draftsBySlot: Map<String, List<DraftEntryInput>>,
    activeDraftKeys: Set<String>,
    state: PersistedAppState,
    customSlotKey: String,
    selectedCustomModeId: String? = null
  ): ResolvedSlotDrafts {
    draftsBySlot[draftKey]?.let { return ResolvedSlotDrafts(it, wasAlreadyCached = true) }
    if (slotKey == customSlotKey || slotKey == DayTemplate.REST_OPEN_SLOT_ID) {
      return ResolvedSlotDrafts(emptyList(), wasAlreadyCached = true)
    }
    val template = state.templates[slotKey]
      ?: return ResolvedSlotDrafts(emptyList(), wasAlreadyCached = true)
    val effectiveCustom = resolveEffectiveCustomMode(template, state.customWorkoutModes, selectedCustomModeId)
    val allowedModes = availableTimeModes(template)
    val effectiveMode = if (selectedTimeMode in allowedModes) selectedTimeMode else WorkoutTimeMode.FULL

    val suffix = "|$slotKey|${draftKeySuffix(effectiveMode, effectiveCustom)}"
    val migratedKey = activeDraftKeys.firstOrNull { it.endsWith(suffix) }
    val migrated = migratedKey?.let { draftsBySlot[it] }
    if (migrated != null) {
      return ResolvedSlotDrafts(migrated, migratedFromKey = migratedKey)
    }
    val built = if (effectiveCustom != null) {
      buildCustomDrafts(
        template = template,
        customMode = effectiveCustom,
        latestByItem = state.latestByItem,
        weightStepKg = state.settings.weightStepKg,
        repStep = state.settings.repStep,
        sessions = state.sessions,
        seedBaselines = state.seedBaselines,
        defaultStrengthSignal = state.settings.defaultStrengthProgressionSignal
      )
    } else {
      buildDrafts(
        template = template,
        timeMode = effectiveMode,
        latestByItem = state.latestByItem,
        weightStepKg = state.settings.weightStepKg,
        repStep = state.settings.repStep,
        sessions = state.sessions,
        seedBaselines = state.seedBaselines,
        defaultStrengthSignal = state.settings.defaultStrengthProgressionSignal
      )
    }
    return ResolvedSlotDrafts(built)
  }

  fun createAdHocDraftEntry(
    name: String,
    kind: BlockKind,
    setMode: SetMode,
    wodConfig: WodConfig? = null,
    state: PersistedAppState? = null
  ): DraftEntryInput {
    val slug = TemplateQuickImportParser.slugify(name, fallback = "custom")
    val newId = "adhoc_${slug}_${UUID.randomUUID().toString().take(5)}"
    val effectiveSetMode = if (kind == BlockKind.STRENGTH) setMode else SetMode.NORMAL
    val defaultSets = when (effectiveSetMode) {
      SetMode.DENSE -> 5
      SetMode.THREE_X_MAX -> 3
      SetMode.NORMAL -> 2
    }
    val templateItem = TemplateItem(
      id = newId,
      exerciseName = name,
      kind = kind,
      defaultSetMode = effectiveSetMode,
      defaultSets = if (kind == BlockKind.STRENGTH) defaultSets else null,
      defaultReps = if (kind == BlockKind.STRENGTH && effectiveSetMode == SetMode.THREE_X_MAX) "max" else "",
      defaultIntervals = if (kind == BlockKind.INTERVAL) 6 else null,
      defaultWorkSec = if (kind == BlockKind.INTERVAL) 40 else null,
      defaultRestSec = if (kind == BlockKind.INTERVAL) 20 else null,
      wodConfig = if (kind == BlockKind.WOD) (wodConfig ?: WodConfig()).sanitized() else null
    )
    val latest = state?.let { ExerciseCatalog.resolveLatestEntry(newId, name, kind, it) }
    val weightStep = state?.settings?.weightStepKg ?: 2.5
    val repStep = state?.settings?.repStep ?: 1
    val defaultStrengthSignal = state?.settings?.defaultStrengthProgressionSignal ?: ProgressionSignal.EQUAL
    return buildFullDraftItem(templateItem, latest, weightStep, repStep, defaultStrengthSignal).copy(isCompleted = true)
  }

  fun clearCompletedOrResetSlotDrafts(
    draftKey: String,
    slotKey: String,
    customSlotKey: String,
    draftsBySlot: Map<String, List<DraftEntryInput>>,
    activeDraftKeys: Set<String>
  ): Pair<Map<String, List<DraftEntryInput>>, Set<String>> {
    if (slotKey == customSlotKey) {
      return (draftsBySlot - customSlotKey) to (activeDraftKeys - customSlotKey)
    }
    val parts = splitDraftKey(draftKey)
    val dateSlotPrefix = if (parts.size >= 2) "${parts[0]}|${parts[1]}|" else "${draftKey.substringBeforeLast('|')}|"
    val remainingDirty = activeDraftKeys
      .filterNot { it == draftKey || it.startsWith(dateSlotPrefix) }
      .toSet()
    val remainingDrafts = draftsBySlot.filterKeys { it in remainingDirty }
    return remainingDrafts to remainingDirty
  }

  fun reconcileDirtyDraftsOnTemplateEdit(
    updatedTemplate: DayTemplate,
    state: PersistedAppState,
    draftsBySlot: Map<String, List<DraftEntryInput>>,
    activeDraftKeys: Set<String>
  ): Pair<Map<String, List<DraftEntryInput>>, Set<String>> {
    val slotMarker = "|${updatedTemplate.slotId}|"
    val allowedModes = availableTimeModes(updatedTemplate)
    val nextDrafts = LinkedHashMap<String, List<DraftEntryInput>>()
    val nextActive = LinkedHashSet<String>()

    draftsBySlot.forEach { (key, list) ->
      if (!key.contains(slotMarker)) {
        nextDrafts[key] = list
        if (key in activeDraftKeys) nextActive += key
      }
    }
    activeDraftKeys.filterNot { it.contains(slotMarker) }.forEach { nextActive += it }

    activeDraftKeys.filter { it.contains(slotMarker) }.forEach { key ->
      val existing = draftsBySlot[key].orEmpty()
      val existingById = existing.associateBy { it.itemId }
      val keySuffix = splitDraftKey(key).getOrElse(2) { key.substringAfterLast('|') }
      val customMode = if (keySuffix.startsWith(CUSTOM_MODE_KEY_PREFIX)) {
        resolveEffectiveCustomMode(updatedTemplate, state.customWorkoutModes, keySuffix.removePrefix(CUSTOM_MODE_KEY_PREFIX))
      } else null
      val fresh = if (customMode != null) {
        buildCustomDrafts(
          template = updatedTemplate,
          customMode = customMode,
          latestByItem = state.latestByItem,
          weightStepKg = state.settings.weightStepKg,
          repStep = state.settings.repStep,
          sessions = state.sessions,
          seedBaselines = state.seedBaselines,
          defaultStrengthSignal = state.settings.defaultStrengthProgressionSignal
        )
      } else {
        val mode = WorkoutTimeMode.entries.firstOrNull { it.name == keySuffix } ?: WorkoutTimeMode.FULL
        val effectiveMode = if (mode in allowedModes) mode else WorkoutTimeMode.FULL
        buildDrafts(
          template = updatedTemplate,
          timeMode = effectiveMode,
          latestByItem = state.latestByItem,
          weightStepKg = state.settings.weightStepKg,
          repStep = state.settings.repStep,
          sessions = state.sessions,
          seedBaselines = state.seedBaselines,
          defaultStrengthSignal = state.settings.defaultStrengthProgressionSignal
        )
      }
      val reconciled = fresh.map { existingById[it.itemId] ?: it } + existing.filter { it.itemId.startsWith("adhoc_") }
      if (reconciled.isNotEmpty()) {
        nextDrafts[key] = reconciled
        nextActive += key
      }
    }
    return nextDrafts to nextActive
  }

  fun reconcileDraftsOnCustomModeSave(
    mode: CustomWorkoutMode,
    state: PersistedAppState,
    draftsBySlot: Map<String, List<DraftEntryInput>>,
    activeDraftKeys: Set<String>
  ): Pair<Map<String, List<DraftEntryInput>>, Set<String>> {
    val cleanMode = mode.sanitized()
    val suffix = "|$CUSTOM_MODE_KEY_PREFIX${cleanMode.id}"
    val nextDrafts = LinkedHashMap<String, List<DraftEntryInput>>()
    val nextActive = LinkedHashSet<String>()
    draftsBySlot.forEach { (key, list) ->
      if (!key.endsWith(suffix)) {
        nextDrafts[key] = list
        if (key in activeDraftKeys) nextActive += key
      }
    }
    activeDraftKeys.filterNot { it.endsWith(suffix) }.forEach { nextActive += it }
    activeDraftKeys.filter { it.endsWith(suffix) }.forEach { key ->
      val template = splitDraftKey(key).getOrNull(1)?.let { state.templates[it] } ?: return@forEach
      if (matchingItems(template, cleanMode).isEmpty()) return@forEach
      val existing = draftsBySlot[key].orEmpty()
      val existingById = existing.associateBy { it.itemId }
      val fresh = buildCustomDrafts(
        template, cleanMode, state.latestByItem, state.settings.weightStepKg, state.settings.repStep,
        state.sessions, state.seedBaselines, state.settings.defaultStrengthProgressionSignal
      )
      val reconciled = fresh.map { existingById[it.itemId] ?: it } + existing.filter { it.itemId.startsWith("adhoc_") }
      if (reconciled.isNotEmpty()) { nextDrafts[key] = reconciled; nextActive += key }
    }
    return nextDrafts to nextActive
  }

  fun stripCustomModeDrafts(
    modeId: String,
    draftsBySlot: Map<String, List<DraftEntryInput>>,
    activeDraftKeys: Set<String>
  ): Pair<Map<String, List<DraftEntryInput>>, Set<String>> {
    val suffix = "|$CUSTOM_MODE_KEY_PREFIX$modeId"
    return draftsBySlot.filterNot { it.key.endsWith(suffix) } to activeDraftKeys.filterNot { it.endsWith(suffix) }.toSet()
  }
}
