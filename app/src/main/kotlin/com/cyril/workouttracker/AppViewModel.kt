package com.cyril.workouttracker

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cyril.workouttracker.data.ActiveWorkoutDraftsSnapshot
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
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
import com.cyril.workouttracker.data.writeUriBytesTruncated
import com.cyril.workouttracker.hr.HeartRateConnectionState
import com.cyril.workouttracker.hr.HeartRateMonitorCoordinator
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.LinkedTimerOrigin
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

  private val repository = WorkoutRepository(application.applicationContext)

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
    flushActiveDrafts = { repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot()) }
  )

  init {
    HeartRateMonitorCoordinator.ensureInitialized(application)
    var prevTemplates = appState.value.templates
    var prevLatest = appState.value.latestByItem
    var prevSettings = appState.value.settings
    viewModelScope.launch {
      appState.collect { st ->
        HeartRateMonitorCoordinator.updateMaxHrBpm(st.settings.maxHrBpm)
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

  fun clearSnackbar() { _snackbarNotice.value = null }
  fun postMessage(msg: String) { _snackbarNotice.value = SnackbarNotice(msg) }
  fun postUndoMessage(msg: String, onUndo: () -> Unit) {
    _snackbarNotice.value = SnackbarNotice(message = msg, actionLabel = "Undo", onAction = onUndo)
  }
  fun selectTab(tab: BottomTab) { _selectedTab.value = tab }
  fun toggleExpandedItem(itemId: String) { _expandedItemId.value = if (_expandedItemId.value == itemId) null else itemId }
  fun buildExportJson(): String = SessionStateReducer.exportJson(appState.value)
  fun buildExportCsv(): String = SessionStateReducer.exportCsv(appState.value)
  fun exportJsonToUri(uri: Uri) = exportToUri(uri, "Exported plain JSON backup.") { buildExportJson().toByteArray() }
  fun exportCsvToUri(uri: Uri) = exportToUri(uri, "Exported CSV log.") { buildExportCsv().toByteArray() }

  private fun exportToUri(uri: Uri, successMsg: String, buildPayload: () -> ByteArray) {
    viewModelScope.launch(Dispatchers.IO) {
      runCatching {
        writeUriBytesTruncated(
          getApplication<Application>().contentResolver,
          uri,
          buildPayload(),
          "Unable to open destination file for export."
        )
      }.onSuccess {
        postMessage(successMsg)
      }.onFailure {
        postMessage(it.message ?: "Export failed.")
      }
    }
  }

  private fun resetSlotSelectionUi() {
    _isCustomMode.value = false
    _expandedItemId.value = null
    _selectedTimeMode.value = WorkoutTimeMode.FULL
  }

  private fun evictCleanDraftPreviews() {
    _draftsBySlot.value = _draftsBySlot.value.filterKeys { it in _activeDraftKeys.value }
  }

  private fun resetStaleHrIfStartingFreshDraft() {
    if (_activeDraftKeys.value.isEmpty() && !_isCustomMode.value) {
      HeartRateMonitorCoordinator.resetSessionHrIfDisconnected()
    }
  }

  fun selectWeek(week: WeekParity) {
    resetSlotSelectionUi()
    _selectedWeek.value = week
    scheduleDraftPersistenceIfActive()
  }

  fun selectDayOfWeek(day: Int) {
    resetSlotSelectionUi()
    _selectedDayOfWeek.value = day.coerceIn(1, 7)
    scheduleDraftPersistenceIfActive()
  }

  fun selectTimeMode(mode: WorkoutTimeMode) {
    _expandedItemId.value = null
    _selectedTimeMode.value = mode
    scheduleDraftPersistenceIfActive()
  }

  fun assignWorkoutToSelectedDate(targetSlotId: String) {
    val date = displayedDateFor()
    resetSlotSelectionUi()
    val defaultSlot = DayTemplate.slotIdFor(_selectedWeek.value, _selectedDayOfWeek.value)
    val effectiveTarget = if (targetSlotId == defaultSlot) "" else targetSlotId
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
        progressionSignal = ProgressionSignal.EQUAL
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

  fun currentDraftKey(): String =
    if (_isCustomMode.value) CUSTOM_SLOT_KEY else "${displayedDateFor()}|${effectiveSlotIdFor()}|${_selectedTimeMode.value.name}"

  fun previewDraftsForCurrentSlot(): List<DraftEntryInput> =
    WorkoutDraftBuilder.resolveOrMigrateSlotDrafts(
      currentDraftKey(), currentSlotKey(), _selectedTimeMode.value,
      _draftsBySlot.value, _activeDraftKeys.value, appState.value, CUSTOM_SLOT_KEY
    ).drafts

  fun ensureDraftsForCurrentSlot(): List<DraftEntryInput> {
    val draftKey = currentDraftKey()
    val resolved = WorkoutDraftBuilder.resolveOrMigrateSlotDrafts(
      draftKey, currentSlotKey(), _selectedTimeMode.value,
      _draftsBySlot.value, _activeDraftKeys.value, appState.value, CUSTOM_SLOT_KEY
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

  fun updateDraftItem(draftKey: String, itemId: String, transform: (DraftEntryInput) -> DraftEntryInput) {
    resetStaleHrIfStartingFreshDraft()
    val currentList = _draftsBySlot.value[draftKey] ?: ensureDraftsForCurrentSlot()
    val updated = currentList.map { if (it.itemId == itemId) transform(it) else it }
    _draftsBySlot.value = _draftsBySlot.value + (draftKey to updated)
    _activeDraftKeys.value = _activeDraftKeys.value + draftKey
    scheduleDraftPersistenceIfActive()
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
    removeOrSkipDraftItem(draftKey, itemId, labelPrefix = "Removed")

  fun archiveDraftItemForToday(draftKey: String, itemId: String) =
    removeOrSkipDraftItem(draftKey, itemId, labelPrefix = "Skipped for today:")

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
    postUndoMessage("$labelPrefix ${removed.exerciseName.ifBlank { "exercise" }}") {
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
    updateDraftItem(draftKey, item.itemId) { it.copy(isCompleted = true, setMode = SetMode.DENSE, setsText = it.setsText.ifBlank { "5" }) }
    WorkoutTimerCoordinator.startDense5D(context, item.exerciseName.ifBlank { "Dense Set" }, totalMinutes = 5)
  }

  fun triggerFailure3xMaxBar(context: Context, draftKey: String, item: DraftEntryInput) {
    updateDraftItem(draftKey, item.itemId) { it.copy(isCompleted = true, setMode = SetMode.THREE_X_MAX, setsText = it.setsText.ifBlank { "3" }) }
    WorkoutTimerCoordinator.startFailure3xMax(context, item.exerciseName.ifBlank { "3×Max Set" })
  }

  fun triggerNormalRestBar(context: Context, item: DraftEntryInput) {
    val restSec = AppSettings.clampNormalRestSec(appState.value.settings.normalRestSec)
    WorkoutTimerCoordinator.startNormalRestBar(context, item.exerciseName.ifBlank { "Strength Rest" }, restSec)
  }

  fun updateProgressionSteps(weightStepKg: Double, repStep: Int) {
    viewModelScope.launch {
      repository.updateProgressionSteps(weightStepKg, repStep)
      evictCleanDraftPreviews()
    }
  }

  fun updateNormalRestSec(seconds: Int) {
    viewModelScope.launch { repository.updateNormalRestSec(seconds) }
  }

  fun updateMaxHrBpm(maxHrBpm: Int) {
    viewModelScope.launch { repository.updateMaxHrBpm(maxHrBpm) }
  }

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
    WorkoutTimerCoordinator.startWodPreset(context, TimerEngine.buildPresetFromWodDraft(item), isStandalone = false, origin = origin)
  }

  fun applyLinkedTimerResult(origin: LinkedTimerOrigin, finalDraft: DraftEntryInput) {
    val targetDraftKey = if (_draftsBySlot.value.containsKey(origin.draftKey)) origin.draftKey else currentDraftKey()
    updateDraftItem(targetDraftKey, origin.itemId) { TimerEngine.mergeRunIntoLinkedDraft(it, finalDraft) }
    _expandedItemId.value = origin.itemId
    _selectedTab.value = BottomTab.TRAIN
    postMessage("Applied timer result to ${finalDraft.exerciseName.trim().ifEmpty { origin.exerciseName }}.")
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
    } else if (resetTimeMode) {
      _selectedTimeMode.value = WorkoutTimeMode.FULL
    }
  }

  fun saveCurrentSession() {
    val draftKey = currentDraftKey()
    val slotKey = currentSlotKey()
    val drafts = _draftsBySlot.value[draftKey] ?: ensureDraftsForCurrentSlot()
    if (drafts.none { it.isCompleted && it.exerciseName.isNotBlank() }) {
      postMessage("Toggle at least one completed exercise to log.")
      return
    }
    val title = when (slotKey) {
      CUSTOM_SLOT_KEY -> _customWorkoutTitle.value.ifBlank { "Custom Session" }
      DayTemplate.REST_OPEN_SLOT_ID -> "Open Session"
      else -> {
        val template = appState.value.templates[slotKey]
        val mode = if (_selectedTimeMode.value in WorkoutDraftBuilder.availableTimeModes(template)) _selectedTimeMode.value else WorkoutTimeMode.FULL
        WorkoutDraftBuilder.buildSessionTitle(template?.title ?: slotKey, mode)
      }
    }
    val sourceSlot = if (slotKey == CUSTOM_SLOT_KEY || slotKey == DayTemplate.REST_OPEN_SLOT_ID) null else slotKey
    val hrSummary = HeartRateMonitorCoordinator.snapshotSessionHr()
    viewModelScope.launch {
      val saved = repository.commitWorkoutSession(today, sourceSlot, title, drafts, hrSummary) ?: return@launch
      HeartRateMonitorCoordinator.resetSessionHr()
      clearSlotDraftsState(draftKey, slotKey, resetTimeMode = true)
      repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot())
      postMessage("Logged ${saved.entries.size} exercise(s) for ${saved.title}.")
    }
  }

  fun resetCurrentDraft() {
    clearSlotDraftsState(currentDraftKey(), currentSlotKey(), resetTimeMode = false)
    HeartRateMonitorCoordinator.resetSessionHr()
    viewModelScope.launch { repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot()) }
    postMessage("Cleared workout draft.")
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
      savedAtEpochMs = System.currentTimeMillis()
    )
  }

  private fun scheduleDraftPersistenceIfActive() = repository.scheduleActiveDraftsSave(buildActiveDraftsSnapshot())

  fun flushActiveDraftsNow() {
    val snapshot = buildActiveDraftsSnapshot()
    viewModelScope.launch { repository.persistOrClearActiveDraftsNow(snapshot) }
  }

  fun syncVaultOnResumeIfNeeded() {
    viewModelScope.launch { repository.syncOnResumeIfNeeded() }
  }

  fun logStandaloneTimerDraft(title: String, draft: DraftEntryInput) {
    val (cleanTitle, cleanDraft) = TimerEngine.normalizeStandaloneTimerLog(title, draft)
    val hrSummary = HeartRateMonitorCoordinator.snapshotSessionHr()
    viewModelScope.launch {
      val saved = repository.commitWorkoutSession(today, null, cleanTitle, listOf(cleanDraft), hrSummary)
      if (saved != null) {
        HeartRateMonitorCoordinator.resetSessionHr()
        postMessage("Saved timer session: ${saved.title}")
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
        updatedTemplate = updated,
        state = appState.value,
        draftsBySlot = _draftsBySlot.value,
        activeDraftKeys = _activeDraftKeys.value
      )
      _activeDraftKeys.value = reconciledActive
      _draftsBySlot.value = reconciledDrafts
      repository.persistOrClearActiveDraftsNow(buildActiveDraftsSnapshot())
      postMessage("Updated template ${updated.title}")
    }
  }

  fun flipScheduleParityToSelectedWeek() {
    val desired = _selectedWeek.value
    viewModelScope.launch {
      repository.flipWeekParityForToday(today, desired)
      postMessage("Cycle updated: this week is now Week ${desired.name}.")
    }
  }

  fun deleteLoggedSession(sessionId: String) {
    viewModelScope.launch {
      repository.deleteSession(sessionId)
      evictCleanDraftPreviews()
      postMessage("Session deleted & progression restored.")
    }
  }

  fun updateLoggedSession(sessionId: String, title: String, drafts: List<DraftEntryInput>) {
    val existing = appState.value.sessions.firstOrNull { it.id == sessionId } ?: return
    val editedEntries = drafts.filter { it.exerciseName.isNotBlank() }.map { it.toLoggedEntry(existing.dateIso) }
    if (editedEntries.isEmpty()) {
      postMessage("Session must keep at least one exercise.")
      return
    }
    viewModelScope.launch {
      val updated = repository.updateLoggedSession(sessionId, title, editedEntries) ?: return@launch
      evictCleanDraftPreviews()
      postMessage("Updated '${updated.title}' & progression.")
    }
  }

  fun saveTimerPreset(preset: TimerPreset) {
    viewModelScope.launch {
      repository.saveTimerPreset(preset)
      postMessage("Saved preset '${preset.name}'")
    }
  }

  fun deleteTimerPreset(presetId: String) {
    viewModelScope.launch { repository.deleteTimerPreset(presetId) }
  }

  companion object {
    const val CUSTOM_SLOT_KEY = "CUSTOM_ACTIVE"
  }
}
