package com.cyril.workouttracker

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cyril.workouttracker.data.ActiveWorkoutDraftsSnapshot
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CustomWorkoutMode
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WeekScheduleCalculator
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutRepository
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.data.runSuspendCatching
import com.cyril.workouttracker.data.writeUriBytesTruncated
import com.cyril.workouttracker.hr.HeartRateConnectionState
import com.cyril.workouttracker.hr.HeartRateMonitorCoordinator
import com.cyril.workouttracker.i18n.AppLanguage
import com.cyril.workouttracker.i18n.localizeTemplateDisplayTitle
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.LinkedTimerOrigin
import com.cyril.workouttracker.timer.LiveTimerAdjuster
import com.cyril.workouttracker.timer.RoundSplits
import com.cyril.workouttracker.timer.TimerEngine
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class BottomTab { TRAIN, TIMER, HISTORY, SETTINGS }

data class SnackbarNotice(
  val message: String,
  val actionLabel: String? = null,
  val onAction: (() -> Unit)? = null
)

class AppViewModel(application: Application) : AndroidViewModel(application) {

  private val repository = WorkoutRepository(application.applicationContext, ::notifyDiskWriteFailure)

  val appState: StateFlow<PersistedAppState> = repository.state
  val activeTimerState: StateFlow<ActiveTimerUiState> = WorkoutTimerCoordinator.timerState

  private val today: LocalDate get() = LocalDate.now()
  private val initialDraftSnapshot = repository.loadActiveWorkoutDrafts()

  private val _selectedTab = MutableStateFlow(BottomTab.TRAIN)
  val selectedTab: StateFlow<BottomTab> = _selectedTab.asStateFlow()

  private val initialParity = initialDraftSnapshot?.selectedWeek
    ?: WeekScheduleCalculator.parityForDate(LocalDate.now(), repository.state.value.settings.anchorMondayIso)
  private val _selectedWeek = MutableStateFlow(initialParity)
  val selectedWeek: StateFlow<WeekParity> = _selectedWeek.asStateFlow()

  private val _selectedDayOfWeek = MutableStateFlow(
    initialDraftSnapshot?.selectedDayOfWeek?.coerceIn(1, 7) ?: LocalDate.now().dayOfWeek.value
  )
  val selectedDayOfWeek: StateFlow<Int> = _selectedDayOfWeek.asStateFlow()

  private val _selectedTimeMode = MutableStateFlow(initialDraftSnapshot?.selectedTimeMode ?: WorkoutTimeMode.FULL)
  val selectedTimeMode: StateFlow<WorkoutTimeMode> = _selectedTimeMode.asStateFlow()
  private val _selectedCustomModeId = MutableStateFlow(initialDraftSnapshot?.selectedCustomModeId)
  val selectedCustomModeId: StateFlow<String?> = _selectedCustomModeId.asStateFlow()

  private val _isCustomMode = MutableStateFlow(initialDraftSnapshot?.isCustomMode ?: false)
  val isCustomMode: StateFlow<Boolean> = _isCustomMode.asStateFlow()

  private val _customWorkoutTitle = MutableStateFlow(
    initialDraftSnapshot?.customWorkoutTitle?.ifBlank { "Custom Session" } ?: "Custom Session"
  )
  val customWorkoutTitle: StateFlow<String> = _customWorkoutTitle.asStateFlow()

  private val _expandedItemId = MutableStateFlow<String?>(null)
  val expandedItemId: StateFlow<String?> = _expandedItemId.asStateFlow()

  private val _draftsBySlot = MutableStateFlow(initialDraftSnapshot?.draftsBySlot ?: emptyMap())
  val draftsBySlot: StateFlow<Map<String, List<DraftEntryInput>>> = _draftsBySlot.asStateFlow()

  private val _activeDraftKeys = MutableStateFlow(initialDraftSnapshot?.draftsBySlot?.keys ?: emptySet())
  val activeDraftKeys: StateFlow<Set<String>> = _activeDraftKeys.asStateFlow()

  private val _snackbarNotice = MutableStateFlow<SnackbarNotice?>(null)
  val snackbarNotice: StateFlow<SnackbarNotice?> = _snackbarNotice.asStateFlow()

  val syncController = VaultAndApkSyncController(
    application = application,
    repository = repository,
    scope = viewModelScope,
    showNotice = ::postMessage,
    onVaultStateChanged = ::evictCleanDraftPreviews,
    flushActiveDrafts = { repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot()) },
    languageProvider = { appState.value.settings.appLanguage }
  )

  init {
    HeartRateMonitorCoordinator.ensureInitialized(application)
    var prevTemplates = appState.value.templates
    var prevLatest = appState.value.latestByItem
    var prevSettings = appState.value.settings
    viewModelScope.launch {
      appState.collect { st ->
        HeartRateMonitorCoordinator.updateMaxHrBpm(st.settings.maxHrBpm)
        WorkoutTimerCoordinator.updateLanguage(st.settings.appLanguage)
        if (st.templates != prevTemplates || st.latestByItem != prevLatest || st.settings != prevSettings) {
          prevTemplates = st.templates
          prevLatest = st.latestByItem
          prevSettings = st.settings
          evictCleanDraftPreviews()
        }
      }
    }
    viewModelScope.launch {
      HeartRateMonitorCoordinator.state.collect { hrState ->
        if ((hrState is HeartRateConnectionState.Disconnected || hrState is HeartRateConnectionState.Error) &&
          _activeDraftKeys.value.isEmpty() &&
          !_isCustomMode.value &&
          !WorkoutTimerCoordinator.hasAnyActiveUncompletedTimer
        ) {
          HeartRateMonitorCoordinator.resetSessionHr()
        }
      }
    }
    syncController.checkForApkUpdateIfDue()
  }

  private fun l(en: String, de: String): String = appState.value.settings.appLanguage.pick(en, de)

  fun clearSnackbar() { _snackbarNotice.value = null }
  fun postMessage(msg: String) { _snackbarNotice.value = SnackbarNotice(msg) }
  private fun notifyDiskWriteFailure(detail: String) = postMessage(
    l("Local storage write failed ($detail). Free space or sync Drive backup.", "Lokales Speichern fehlgeschlagen ($detail). Speicherplatz freigeben oder Drive-Backup synchronisieren.")
  )
  fun postUndoMessage(msg: String, onUndo: () -> Unit) {
    _snackbarNotice.value = SnackbarNotice(message = msg, actionLabel = l("Undo", "Rückgängig"), onAction = onUndo)
  }
  fun selectTab(tab: BottomTab) { _selectedTab.value = tab }
  fun toggleExpandedItem(itemId: String) { _expandedItemId.value = if (_expandedItemId.value == itemId) null else itemId }
  fun buildExportJson(): String = SessionStateReducer.exportJson(appState.value)
  fun buildExportCsv(): String = SessionStateReducer.exportCsv(appState.value)
  fun exportJsonToUri(uri: Uri) = exportToUri(uri, l("Exported plain JSON backup.", "JSON-Backup exportiert.")) { buildExportJson().toByteArray() }
  fun exportCsvToUri(uri: Uri) = exportToUri(uri, l("Exported CSV log.", "CSV-Log exportiert.")) { buildExportCsv().toByteArray() }

  private fun exportToUri(uri: Uri, successMsg: String, buildPayload: () -> ByteArray) {
    viewModelScope.launch(Dispatchers.IO) {
      runSuspendCatching {
        writeUriBytesTruncated(
          getApplication<Application>().contentResolver,
          uri,
          buildPayload(),
          l("Unable to open destination file for export.", "Zieldatei konnte für den Export nicht geöffnet werden.")
        )
      }.onSuccess {
        postMessage(successMsg)
      }.onFailure {
        postMessage(it.message ?: l("Export failed.", "Export fehlgeschlagen."))
      }
    }
  }

  private fun resetSlotSelectionUi() { _isCustomMode.value = false; _expandedItemId.value = null; _selectedTimeMode.value = WorkoutTimeMode.FULL; _selectedCustomModeId.value = null }

  private fun evictCleanDraftPreviews() {
    _draftsBySlot.value = _draftsBySlot.value.filterKeys { it in _activeDraftKeys.value }
  }

  private fun resetStaleHrIfStartingFreshDraft() {
    if (_activeDraftKeys.value.isEmpty() && !_isCustomMode.value) {
      HeartRateMonitorCoordinator.resetSessionHrIfDisconnected()
    }
  }

  fun selectWeek(week: WeekParity) { resetSlotSelectionUi(); _selectedWeek.value = week; scheduleDraftPersistenceIfActive() }
  fun selectDayOfWeek(day: Int) { resetSlotSelectionUi(); _selectedDayOfWeek.value = day.coerceIn(1, 7); scheduleDraftPersistenceIfActive() }
  fun selectTimeMode(mode: WorkoutTimeMode) { _expandedItemId.value = null; _selectedCustomModeId.value = null; _selectedTimeMode.value = mode; scheduleDraftPersistenceIfActive() }
  fun selectCustomMode(modeId: String) { _expandedItemId.value = null; _selectedCustomModeId.value = modeId; scheduleDraftPersistenceIfActive() }
  fun saveCustomWorkoutMode(mode: CustomWorkoutMode) { viewModelScope.launch { repository.saveCustomWorkoutMode(mode); val (nd, na) = WorkoutDraftBuilder.reconcileDraftsOnCustomModeSave(mode, appState.value, _draftsBySlot.value, _activeDraftKeys.value); _activeDraftKeys.value = na; _draftsBySlot.value = nd; repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot()); postMessage(l("Saved mode '${mode.name}'", "Modus '${mode.name}' gespeichert")) } }
  fun deleteCustomWorkoutMode(modeId: String) { val (nd, na) = WorkoutDraftBuilder.stripCustomModeDrafts(modeId, _draftsBySlot.value, _activeDraftKeys.value); _activeDraftKeys.value = na; _draftsBySlot.value = nd; if (_selectedCustomModeId.value == modeId) { _selectedCustomModeId.value = null; _selectedTimeMode.value = WorkoutTimeMode.FULL }; viewModelScope.launch { repository.deleteCustomWorkoutMode(modeId); repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot()) } }

  fun assignWorkoutToSelectedDate(targetSlotId: String) {
    val date = displayedDateFor()
    resetSlotSelectionUi()
    val effectiveTarget = if (targetSlotId == DayTemplate.slotIdFor(_selectedWeek.value, _selectedDayOfWeek.value)) "" else targetSlotId
    viewModelScope.launch { repository.setDateSlotOverride(date, effectiveTarget) }
  }

  fun resetSelectedDateWorkoutToDefault() {
    val date = displayedDateFor()
    resetSlotSelectionUi()
    viewModelScope.launch { repository.setDateSlotOverride(date, "") }
  }

  fun enterCustomWorkoutMode() {
    resetStaleHrIfStartingFreshDraft()
    _isCustomMode.value = true
    val key = CUSTOM_SLOT_KEY
    if (_draftsBySlot.value[key].isNullOrEmpty()) {
      val starterId = "custom_${UUID.randomUUID().toString().take(8)}"
      val starter = DraftEntryInput(
        itemId = starterId,
        exerciseName = "",
        kind = BlockKind.STRENGTH,
        isCompleted = true,
        setMode = SetMode.NORMAL,
        setsText = "2",
        progressionSignal = AppSettings.clampDefaultStrengthProgressionSignal(appState.value.settings.defaultStrengthProgressionSignal)
      )
      _draftsBySlot.value = _draftsBySlot.value + (key to listOf(starter))
      _expandedItemId.value = starterId
    }
    _activeDraftKeys.value = _activeDraftKeys.value + key
    scheduleDraftPersistenceIfActive()
  }

  fun updateCustomTitle(title: String) {
    _customWorkoutTitle.value = title
    _activeDraftKeys.value = _activeDraftKeys.value + CUSTOM_SLOT_KEY
    scheduleDraftPersistenceIfActive()
  }

  fun scheduledParityForToday(): WeekParity =
    WeekScheduleCalculator.parityForDate(today, appState.value.settings.anchorMondayIso)

  fun displayedDateFor(week: WeekParity = _selectedWeek.value, dayOfWeek: Int = _selectedDayOfWeek.value): LocalDate =
    WeekScheduleCalculator.dateForSelectedTab(today, appState.value.settings.anchorMondayIso, week, dayOfWeek)

  fun effectiveSlotIdFor(week: WeekParity = _selectedWeek.value, dayOfWeek: Int = _selectedDayOfWeek.value): String =
    WeekScheduleCalculator.effectiveSlotForDate(displayedDateFor(week, dayOfWeek), appState.value.settings.anchorMondayIso, appState.value.dateSlotOverrides)

  fun hasOverrideFor(week: WeekParity = _selectedWeek.value, dayOfWeek: Int = _selectedDayOfWeek.value): Boolean =
    WeekScheduleCalculator.hasActiveOverride(displayedDateFor(week, dayOfWeek), appState.value.settings.anchorMondayIso, appState.value.dateSlotOverrides)

  fun currentSlotKey(): String = if (_isCustomMode.value) CUSTOM_SLOT_KEY else effectiveSlotIdFor()

  private fun effectiveCustomMode(slotKey: String = currentSlotKey()): CustomWorkoutMode? =
    WorkoutDraftBuilder.resolveEffectiveCustomMode(appState.value.templates[slotKey], appState.value.customWorkoutModes, _selectedCustomModeId.value)

  fun currentDraftKey(): String = if (_isCustomMode.value) CUSTOM_SLOT_KEY else {
    val slot = effectiveSlotIdFor(); "${displayedDateFor()}|$slot|${WorkoutDraftBuilder.draftKeySuffix(_selectedTimeMode.value, effectiveCustomMode(slot))}"
  }

  fun previewDraftsForCurrentSlot(): List<DraftEntryInput> = WorkoutDraftBuilder.resolveOrMigrateSlotDrafts(
    currentDraftKey(), currentSlotKey(), _selectedTimeMode.value, _draftsBySlot.value, _activeDraftKeys.value, appState.value, CUSTOM_SLOT_KEY, _selectedCustomModeId.value
  ).drafts

  fun ensureDraftsForCurrentSlot(): List<DraftEntryInput> {
    val draftKey = currentDraftKey()
    val resolved = WorkoutDraftBuilder.resolveOrMigrateSlotDrafts(
      draftKey, currentSlotKey(), _selectedTimeMode.value, _draftsBySlot.value, _activeDraftKeys.value, appState.value, CUSTOM_SLOT_KEY, _selectedCustomModeId.value
    )
    if (resolved.migratedFromKey != null) {
      _activeDraftKeys.value = _activeDraftKeys.value - resolved.migratedFromKey + draftKey
      _draftsBySlot.value = _draftsBySlot.value - resolved.migratedFromKey + (draftKey to resolved.drafts)
      scheduleDraftPersistenceIfActive()
    } else if (!resolved.wasAlreadyCached) {
      _draftsBySlot.value = _draftsBySlot.value + (draftKey to resolved.drafts)
    }
    return resolved.drafts
  }

  fun updateDraftItem(draftKey: String, itemId: String, transform: (DraftEntryInput) -> DraftEntryInput) =
    updateDraftItemInternal(draftKey, itemId, syncTimer = true, transform = transform)

  private fun updateDraftItemInternal(
    draftKey: String,
    itemId: String,
    syncTimer: Boolean,
    transform: (DraftEntryInput) -> DraftEntryInput
  ) {
    resetStaleHrIfStartingFreshDraft()
    val currentList = _draftsBySlot.value[draftKey] ?: ensureDraftsForCurrentSlot()
    var previousItem: DraftEntryInput? = null
    var updatedItem: DraftEntryInput? = null
    val updated = currentList.map {
      if (it.itemId == itemId) {
        previousItem = it
        transform(it).also { u -> updatedItem = u }
      } else it
    }
    _draftsBySlot.value = _draftsBySlot.value + (draftKey to updated)
    _activeDraftKeys.value = _activeDraftKeys.value + draftKey
    scheduleDraftPersistenceIfActive()
    if (syncTimer) updatedItem?.let {
      LiveTimerAdjuster.syncDraftToActiveTimer(getApplication(), draftKey, it, appState.value.settings.normalRestSec, previous = previousItem)
    }
  }

  fun adjustActiveTimerAndSync(mutation: () -> ActiveTimerUiState?) {
    val updated = mutation() ?: return
    val origin = updated.origin ?: return
    if (!_draftsBySlot.value.containsKey(origin.draftKey)) return
    updateDraftItemInternal(origin.draftKey, origin.itemId, syncTimer = false) { LiveTimerAdjuster.applyActiveTimerToDraft(it, updated) }
  }

  fun saveDraftTimingAsTemplateDefault(slotId: String, draft: DraftEntryInput) {
    val template = appState.value.templates[slotId] ?: return
    val patched = template.items.map {
      if (it.id == draft.itemId) LiveTimerAdjuster.patchTemplateItemFromDraft(it, draft, appState.value.settings.normalRestSec) else it
    }
    if (patched == template.items) return
    viewModelScope.launch {
      repository.saveTemplate(template.copy(items = patched))
      postMessage(l("Saved default for ${draft.exerciseName}.", "Standard für ${draft.exerciseName} gespeichert."))
    }
  }

  fun onCheckboxChangedForItem(draftKey: String, item: DraftEntryInput, checked: Boolean) =
    updateDraftItem(draftKey, item.itemId) { it.copy(isCompleted = checked) }

  fun addAdHocExerciseToCurrentSlot(
    name: String,
    kind: BlockKind,
    setMode: SetMode,
    wodConfig: WodConfig? = null
  ) {
    resetStaleHrIfStartingFreshDraft()
    val key = currentDraftKey()
    val currentList = _draftsBySlot.value[key] ?: ensureDraftsForCurrentSlot()
    val newEntry = WorkoutDraftBuilder.createAdHocDraftEntry(name, kind, setMode, wodConfig, state = appState.value)
    _draftsBySlot.value = _draftsBySlot.value + (key to (currentList + newEntry))
    _activeDraftKeys.value = _activeDraftKeys.value + key
    _expandedItemId.value = newEntry.itemId
    scheduleDraftPersistenceIfActive()
  }

  fun reorderDraftItems(draftKey: String, fromIndex: Int, toIndex: Int) {
    val currentList = _draftsBySlot.value[draftKey] ?: ensureDraftsForCurrentSlot()
    if (fromIndex !in currentList.indices || toIndex !in currentList.indices || fromIndex == toIndex) return
    resetStaleHrIfStartingFreshDraft()
    val mutable = currentList.toMutableList()
    val moved = mutable.removeAt(fromIndex)
    mutable.add(toIndex, moved)
    _draftsBySlot.value = _draftsBySlot.value + (draftKey to mutable)
    _activeDraftKeys.value = _activeDraftKeys.value + draftKey
    scheduleDraftPersistenceIfActive()
  }

  fun removeDraftItem(draftKey: String, itemId: String) =
    removeOrSkipDraftItem(draftKey, itemId, labelPrefix = l("Removed", "Entfernt:"))

  fun archiveDraftItemForToday(draftKey: String, itemId: String) =
    removeOrSkipDraftItem(draftKey, itemId, labelPrefix = l("Skipped for today:", "Heute übersprungen:"))

  private fun removeOrSkipDraftItem(draftKey: String, itemId: String, labelPrefix: String) {
    val currentList = _draftsBySlot.value[draftKey] ?: ensureDraftsForCurrentSlot()
    val idx = currentList.indexOfFirst { it.itemId == itemId }
    if (idx < 0) return
    val removed = currentList[idx]
    resetStaleHrIfStartingFreshDraft()
    _draftsBySlot.value = _draftsBySlot.value + (draftKey to currentList.filterIndexed { i, _ -> i != idx })
    _activeDraftKeys.value = _activeDraftKeys.value + draftKey
    if (_expandedItemId.value == itemId) _expandedItemId.value = null
    scheduleDraftPersistenceIfActive()
    postUndoMessage("$labelPrefix ${removed.exerciseName.ifBlank { l("exercise", "Übung") }}") {
      restoreDraftItem(draftKey, idx, removed)
    }
  }

  fun restoreDraftItem(draftKey: String, index: Int, item: DraftEntryInput) {
    val currentList = _draftsBySlot.value[draftKey] ?: ensureDraftsForCurrentSlot()
    if (currentList.any { it.itemId == item.itemId }) return
    val mutable = currentList.toMutableList()
    mutable.add(index.coerceIn(0, mutable.size), item)
    _draftsBySlot.value = _draftsBySlot.value + (draftKey to mutable)
    _activeDraftKeys.value = _activeDraftKeys.value + draftKey
    scheduleDraftPersistenceIfActive()
  }

  fun triggerDense5DBar(context: Context, draftKey: String, item: DraftEntryInput) {
    val rounds = LiveTimerAdjuster.effectiveDenseRounds(item)
    val intervalSec = LiveTimerAdjuster.effectiveDenseIntervalSec(item)
    val name = item.exerciseName.ifBlank { "Dense Set" }
    updateDraftItemInternal(draftKey, item.itemId, syncTimer = false) {
      it.copy(isCompleted = true, setMode = SetMode.DENSE, setsText = rounds.toString(), workSecText = intervalSec.toString(), intervalsText = "")
    }
    WorkoutTimerCoordinator.startDense5D(context, name, totalMinutes = rounds, intervalSec = intervalSec, origin = LinkedTimerOrigin(draftKey, item.itemId, name))
  }

  fun triggerFailure3xMaxBar(context: Context, draftKey: String, item: DraftEntryInput) {
    val sets = LiveTimerAdjuster.effectiveFailureSets(item)
    val restSec = LiveTimerAdjuster.effectiveFailureRestSec(item)
    val name = item.exerciseName.ifBlank { "3×Max Set" }
    updateDraftItemInternal(draftKey, item.itemId, syncTimer = false) {
      it.copy(isCompleted = true, setMode = SetMode.THREE_X_MAX, setsText = sets.toString(), restSecText = restSec.toString(), intervalsText = "")
    }
    WorkoutTimerCoordinator.startFailure3xMax(context, name, totalSets = sets, restDurationSec = restSec, origin = LinkedTimerOrigin(draftKey, item.itemId, name))
  }

  fun triggerNormalRestBar(context: Context, draftKey: String, item: DraftEntryInput) {
    val restSec = LiveTimerAdjuster.effectiveNormalRestSec(item, appState.value.settings.normalRestSec)
    val name = item.exerciseName.ifBlank { "Strength Rest" }
    WorkoutTimerCoordinator.startNormalRestBar(context, name, restSec, origin = LinkedTimerOrigin(draftKey, item.itemId, name))
  }

  fun updateProgressionSteps(weightStepKg: Double, repStep: Int) { viewModelScope.launch { repository.updateProgressionSteps(weightStepKg, repStep); evictCleanDraftPreviews() } }
  fun updateDefaultStrengthProgressionSignal(signal: ProgressionSignal) { viewModelScope.launch { repository.updateDefaultStrengthProgressionSignal(signal); evictCleanDraftPreviews() } }
  fun updateNormalRestSec(seconds: Int) { viewModelScope.launch { repository.updateNormalRestSec(seconds) } }
  fun updateMaxHrBpm(maxHrBpm: Int) { viewModelScope.launch { repository.updateMaxHrBpm(maxHrBpm) } }
  fun updateLanguage(language: AppLanguage) { viewModelScope.launch { repository.updateLanguage(language) } }

  fun launchIntervalTimerFromDraft(context: Context, draftKey: String, item: DraftEntryInput) {
    val resolvedDraftKey = if (_draftsBySlot.value.containsKey(draftKey)) draftKey else {
      ensureDraftsForCurrentSlot()
      if (_draftsBySlot.value.containsKey(draftKey)) draftKey else currentDraftKey()
    }
    updateDraftItem(resolvedDraftKey, item.itemId) { it.copy(isCompleted = true) }
    val origin = LinkedTimerOrigin(
      draftKey = resolvedDraftKey,
      itemId = item.itemId,
      exerciseName = item.exerciseName.trim().ifEmpty { "Intervals" },
      initialAvgPowerText = item.avgPowerText,
      initialDifficultyNote = item.difficultyNote,
      initialSignal = if (item.progressionSignal == ProgressionSignal.NONE) ProgressionSignal.EQUAL else item.progressionSignal
    )
    WorkoutTimerCoordinator.startWodPreset(context, TimerEngine.buildPresetFromIntervalDraft(item), isStandalone = false, origin = origin)
  }

  fun launchWodTimerFromDraft(context: Context, draftKey: String, item: DraftEntryInput) {
    val resolvedDraftKey = if (_draftsBySlot.value.containsKey(draftKey)) draftKey else {
      ensureDraftsForCurrentSlot()
      if (_draftsBySlot.value.containsKey(draftKey)) draftKey else currentDraftKey()
    }
    updateDraftItem(resolvedDraftKey, item.itemId) { it.copy(isCompleted = true) }
    val origin = LinkedTimerOrigin(
      draftKey = resolvedDraftKey,
      itemId = item.itemId,
      exerciseName = item.exerciseName.trim().ifEmpty { "WOD" },
      initialDifficultyNote = item.difficultyNote,
      initialSignal = if (item.progressionSignal == ProgressionSignal.NONE) ProgressionSignal.EQUAL else item.progressionSignal
    )
    val ghost = RoundSplits.bestGhostCumulativeSec(appState.value.sessions, item.exerciseName, item.wodConfig?.format)
    WorkoutTimerCoordinator.startWodPreset(context, TimerEngine.buildPresetFromWodDraft(item), isStandalone = false, origin = origin, ghostCumSec = ghost)
  }

  fun applyLinkedTimerResult(origin: LinkedTimerOrigin, finalDraft: DraftEntryInput) {
    val targetDraftKey = if (_draftsBySlot.value.containsKey(origin.draftKey)) origin.draftKey else currentDraftKey()
    updateDraftItem(targetDraftKey, origin.itemId) { TimerEngine.mergeRunIntoLinkedDraft(it, finalDraft) }
    _expandedItemId.value = origin.itemId
    _selectedTab.value = BottomTab.TRAIN
    val name = finalDraft.exerciseName.trim().ifEmpty { origin.exerciseName }
    postMessage(l("Applied timer result to $name.", "Timer-Ergebnis für $name übernommen."))
  }

  private fun clearSlotDraftsState(draftKey: String, slotKey: String, resetTimeMode: Boolean) {
    _expandedItemId.value = null
    val (nextDrafts, nextActive) = WorkoutDraftBuilder.clearCompletedOrResetSlotDrafts(
      draftKey, slotKey, CUSTOM_SLOT_KEY, _draftsBySlot.value, _activeDraftKeys.value
    )
    _draftsBySlot.value = nextDrafts
    _activeDraftKeys.value = nextActive
    if (slotKey == CUSTOM_SLOT_KEY) {
      _isCustomMode.value = false
      _customWorkoutTitle.value = "Custom Session"
    } else if (resetTimeMode) { _selectedTimeMode.value = WorkoutTimeMode.FULL; _selectedCustomModeId.value = null }
  }

  fun saveCurrentSession(sessionRpe: Int? = null) {
    val draftKey = currentDraftKey()
    val slotKey = currentSlotKey()
    val drafts = _draftsBySlot.value[draftKey] ?: ensureDraftsForCurrentSlot()
    if (drafts.none { it.isCompleted && it.exerciseName.isNotBlank() }) {
      postMessage(l("Toggle at least one completed exercise to log.", "Markiere mindestens eine erledigte Übung zum Speichern."))
      return
    }
    val title = when (slotKey) {
      CUSTOM_SLOT_KEY -> _customWorkoutTitle.value.ifBlank { "Custom Session" }
      DayTemplate.REST_OPEN_SLOT_ID -> "Open Session"
      else -> { val tmpl = appState.value.templates[slotKey]; val mode = if (_selectedTimeMode.value in WorkoutDraftBuilder.availableTimeModes(tmpl)) _selectedTimeMode.value else WorkoutTimeMode.FULL; WorkoutDraftBuilder.buildSessionTitle(tmpl?.title ?: slotKey, mode, effectiveCustomMode(slotKey)) }
    }
    val sourceSlot = if (slotKey == CUSTOM_SLOT_KEY || slotKey == DayTemplate.REST_OPEN_SLOT_ID) null else slotKey
    val hrSummary = HeartRateMonitorCoordinator.snapshotSessionHr()
    viewModelScope.launch {
      val saved = repository.commitWorkoutSession(today, sourceSlot, title, drafts, hrSummary, sessionRpe) ?: return@launch
      HeartRateMonitorCoordinator.resetSessionHr()
      clearSlotDraftsState(draftKey, slotKey, resetTimeMode = true)
      repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot())
      val displayTitle = localizeTemplateDisplayTitle(saved.title, appState.value.settings.appLanguage)
      postMessage(l("Logged ${saved.entries.size} exercise(s) for $displayTitle.", "${saved.entries.size} Übung(en) für $displayTitle gespeichert."))
    }
  }

  fun resetCurrentDraft() {
    clearSlotDraftsState(currentDraftKey(), currentSlotKey(), resetTimeMode = false)
    HeartRateMonitorCoordinator.resetSessionHr()
    viewModelScope.launch { repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot()) }
    postMessage(l("Cleared workout draft.", "Workout-Entwurf geleert."))
  }

  private fun buildActiveDraftsSnapshot(): ActiveWorkoutDraftsSnapshot? {
    val persistedDrafts = _draftsBySlot.value.filterKeys { it in _activeDraftKeys.value }
    if (persistedDrafts.isEmpty() && !_isCustomMode.value) return null
    return ActiveWorkoutDraftsSnapshot(
      draftsBySlot = persistedDrafts,
      isCustomMode = _isCustomMode.value,
      customWorkoutTitle = _customWorkoutTitle.value,
      selectedWeek = _selectedWeek.value,
      selectedDayOfWeek = _selectedDayOfWeek.value,
      selectedTimeMode = _selectedTimeMode.value,
      selectedCustomModeId = _selectedCustomModeId.value,
      savedAtEpochMs = System.currentTimeMillis()
    )
  }

  private fun scheduleDraftPersistenceIfActive() = repository.scheduleActiveDraftsSave(buildActiveDraftsSnapshot())

  fun flushActiveDraftsNow() { val s = buildActiveDraftsSnapshot(); viewModelScope.launch { repository.persistOrClearActiveDraftsNow(s) } }
  fun syncVaultOnResumeIfNeeded() { viewModelScope.launch { repository.syncOnResumeIfNeeded() } }

  fun logStandaloneTimerDraft(title: String, draft: DraftEntryInput, sessionRpe: Int? = null) {
    val (cleanTitle, cleanDraft) = TimerEngine.normalizeStandaloneTimerLog(title, draft)
    val hrSummary = HeartRateMonitorCoordinator.snapshotSessionHr()
    viewModelScope.launch {
      val saved = repository.commitWorkoutSession(today, null, cleanTitle, listOf(cleanDraft), hrSummary, sessionRpe)
      if (saved != null) {
        HeartRateMonitorCoordinator.resetSessionHr()
        postMessage(l("Saved timer session: ${saved.title}", "Timer-Einheit gespeichert: ${saved.title}"))
      }
    }
  }

  fun saveEditedTemplate(updated: DayTemplate) {
    viewModelScope.launch {
      repository.saveTemplate(updated)
      if (effectiveSlotIdFor() == DayTemplate.REST_OPEN_SLOT_ID &&
        updated.slotId == DayTemplate.slotIdFor(_selectedWeek.value, _selectedDayOfWeek.value) &&
        updated.items.isNotEmpty()
      ) {
        repository.setDateSlotOverride(displayedDateFor(), "")
      }
      val (reconciledDrafts, reconciledActive) = WorkoutDraftBuilder.reconcileDirtyDraftsOnTemplateEdit(
        updated, appState.value, _draftsBySlot.value, _activeDraftKeys.value
      )
      _activeDraftKeys.value = reconciledActive
      _draftsBySlot.value = reconciledDrafts
      repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot())
      val displayTitle = localizeTemplateDisplayTitle(updated.title, appState.value.settings.appLanguage)
      postMessage(l("Updated template $displayTitle", "Vorlage $displayTitle aktualisiert"))
    }
  }

  fun flipScheduleParityToSelectedWeek() {
    val desired = _selectedWeek.value
    viewModelScope.launch {
      repository.flipWeekParityForToday(today, desired)
      postMessage(l("Cycle updated: this week is now Week ${desired.name}.", "Zyklus aktualisiert: Diese Woche ist jetzt Woche ${desired.name}."))
    }
  }

  fun deleteLoggedSession(sessionId: String) {
    viewModelScope.launch {
      repository.deleteSession(sessionId)
      evictCleanDraftPreviews()
      postMessage(l("Session deleted & progression restored.", "Einheit gelöscht & Progression wiederhergestellt."))
    }
  }

  fun updateLoggedSession(sessionId: String, title: String, drafts: List<DraftEntryInput>, sessionRpe: Int? = null) {
    val existing = appState.value.sessions.firstOrNull { it.id == sessionId } ?: return
    val editedEntries = drafts.filter { it.exerciseName.isNotBlank() }.map { it.toLoggedEntry(existing.dateIso) }
    if (editedEntries.isEmpty()) {
      postMessage(l("Session must keep at least one exercise.", "Einheit muss mindestens eine Übung enthalten."))
      return
    }
    viewModelScope.launch {
      val updated = repository.updateLoggedSession(sessionId, title, editedEntries, sessionRpe) ?: return@launch
      evictCleanDraftPreviews()
      postMessage(l("Updated '${updated.title}' & progression.", "'${updated.title}' & Progression aktualisiert."))
    }
  }

  fun saveTimerPreset(preset: TimerPreset) {
    viewModelScope.launch { repository.saveTimerPreset(preset); postMessage(l("Saved preset '${preset.name}'", "Preset '${preset.name}' gespeichert")) }
  }

  fun deleteTimerPreset(presetId: String) { viewModelScope.launch { repository.deleteTimerPreset(presetId) } }

  companion object {
    const val CUSTOM_SLOT_KEY = "CUSTOM_ACTIVE"
  }
}
