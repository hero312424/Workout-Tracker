package com.cyril.workouttracker.ui.train

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.AppViewModel
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CatalogExercise
import com.cyril.workouttracker.data.CustomWorkoutMode
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.ExerciseCatalog
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WeekScheduleCalculator
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.localizeTemplateDisplayTitle
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import com.cyril.workouttracker.ui.hr.HeartRateHeaderPill
import com.cyril.workouttracker.ui.theme.AppIcons

@Composable
fun TrainScreen(viewModel: AppViewModel) {
  val state by viewModel.appState.collectAsState()
  val selectedWeek by viewModel.selectedWeek.collectAsState()
  val selectedDay by viewModel.selectedDayOfWeek.collectAsState()
  val selectedTimeMode by viewModel.selectedTimeMode.collectAsState()
  val selectedCustomModeId by viewModel.selectedCustomModeId.collectAsState()
  val isCustom by viewModel.isCustomMode.collectAsState()
  val customTitle by viewModel.customWorkoutTitle.collectAsState()
  val expandedItemId by viewModel.expandedItemId.collectAsState()
  val draftsMap by viewModel.draftsBySlot.collectAsState()
  val activeDraftKeys by viewModel.activeDraftKeys.collectAsState()
  val lang = LocalAppLanguage.current

  val slotKey = viewModel.currentSlotKey()
  val draftKey = viewModel.currentDraftKey()
  val activeTemplate = if (isCustom || slotKey == DayTemplate.REST_OPEN_SLOT_ID) null else state.templates[slotKey]
  val fallbackDaySlot = DayTemplate.slotIdFor(selectedWeek, selectedDay)
  val editableTemplate = activeTemplate ?: state.templates[fallbackDaySlot]
  val availableTimeModes = remember(activeTemplate) { WorkoutDraftBuilder.availableTimeModes(activeTemplate) }
  val availableCustomModes = remember(activeTemplate, state.customWorkoutModes) {
    WorkoutDraftBuilder.availableCustomModes(activeTemplate, state.customWorkoutModes)
  }
  val effectiveCustomMode = remember(availableCustomModes, selectedCustomModeId) {
    availableCustomModes.firstOrNull { it.id == selectedCustomModeId }
  }
  val effectiveTimeMode = if (effectiveCustomMode == null && selectedTimeMode in availableTimeModes) selectedTimeMode else WorkoutTimeMode.FULL
  val drafts = draftsMap[draftKey] ?: viewModel.previewDraftsForCurrentSlot()
  val draftCatalogSignature = remember(drafts) { drafts.map { Triple(it.exerciseName, it.kind to it.setMode, it.wodConfig?.movements?.map { m -> m.exerciseName }) } }
  val catalog = remember(state.sessions, state.templates, state.seedBaselines, draftCatalogSignature) { ExerciseCatalog.buildCatalog(state, drafts) }
  LaunchedEffect(draftKey, state.templates, state.latestByItem, state.settings, state.customWorkoutModes) { viewModel.ensureDraftsForCurrentSlot() }
  val scheduledParity = viewModel.scheduledParityForToday()
  val displayedDate = remember(state.settings.anchorMondayIso, selectedWeek, selectedDay) { viewModel.displayedDateFor(selectedWeek, selectedDay) }
  val isDateOverridden = remember(state.dateSlotOverrides, state.settings.anchorMondayIso, selectedWeek, selectedDay) { viewModel.hasOverrideFor(selectedWeek, selectedDay) }

  var isChoosingWorkout by remember { mutableStateOf(false) }
  val listState = rememberLazyListState()
  LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress && isChoosingWorkout) isChoosingWorkout = false }
  var showAddExerciseDialog by remember { mutableStateOf(false) }
  var showEditTemplateSheet by remember { mutableStateOf(false) }
  var showWorkoutPickerSheet by remember { mutableStateOf(false) }
  var showRpeDialog by remember { mutableStateOf(false) }
  var showCustomModeDialog by remember { mutableStateOf(false) }
  var editingCustomMode by remember { mutableStateOf<CustomWorkoutMode?>(null) }
  var inspectingProgressionTarget by remember { mutableStateOf<Triple<String, String, BlockKind>?>(null) }

  val completedCount = drafts.count { it.isCompleted && it.exerciseName.isNotBlank() }
  val displayDayTitle = localizeTemplateDisplayTitle(activeTemplate?.title ?: "Rest / Open", lang)
  val headerTitle = if (isCustom) localizeTemplateDisplayTitle(customTitle.ifBlank { "Custom Session" }, lang)
  else if (effectiveCustomMode != null) "$displayDayTitle • ${effectiveCustomMode.name}"
  else "$displayDayTitle${effectiveTimeMode.sessionSuffix(lang)}"

  Column(modifier = Modifier.fillMaxSize()) {
    TrainMinimizedTimerBars(viewModel)
    TrainHeaderCard(
      viewModel, state.templates, headerTitle, selectedWeek, selectedDay, scheduledParity, isCustom, customTitle,
      isDateOverridden, displayDayTitle, !isCustom && editableTemplate != null,
      completedCount == 0 && (isCustom || draftKey in activeDraftKeys), completedCount, drafts.size, isChoosingWorkout,
      { isChoosingWorkout = !isChoosingWorkout }, { isChoosingWorkout = false },
      { isChoosingWorkout = false; showEditTemplateSheet = true }, { showWorkoutPickerSheet = true }
    )
    TrainExerciseList(
      viewModel, state, catalog, listState, activeTemplate, draftKey, drafts, expandedItemId, isCustom, availableTimeModes,
      effectiveTimeMode, availableCustomModes, effectiveCustomMode,
      { isChoosingWorkout = false }, { showAddExerciseDialog = true }, { showEditTemplateSheet = true },
      { editingCustomMode = null; showCustomModeDialog = true }, { mode -> editingCustomMode = mode; showCustomModeDialog = true },
      { id, name, kind -> inspectingProgressionTarget = Triple(id, name, kind) }, Modifier.weight(1f).fillMaxWidth()
    )
    TrainBottomLogBar(completedCount, { viewModel.resetCurrentDraft() }, { if (completedCount > 0) showRpeDialog = true else viewModel.saveCurrentSession() })
  }
  TrainScreenDialogsHost(
    viewModel, state, catalog, slotKey, fallbackDaySlot, editableTemplate, selectedDay, displayedDate, isDateOverridden,
    showRpeDialog, showCustomModeDialog, editingCustomMode, showAddExerciseDialog, showEditTemplateSheet, showWorkoutPickerSheet, inspectingProgressionTarget,
    { showRpeDialog = false }, { showCustomModeDialog = false; editingCustomMode = null },
    { showAddExerciseDialog = false }, { showEditTemplateSheet = false }, { showWorkoutPickerSheet = false },
    { isChoosingWorkout = false }, { inspectingProgressionTarget = null }
  )
}

@Composable
private fun TrainScreenDialogsHost(
  viewModel: AppViewModel,
  state: com.cyril.workouttracker.data.PersistedAppState,
  catalog: List<CatalogExercise>,
  slotKey: String,
  fallbackDaySlot: String,
  editableTemplate: DayTemplate?,
  selectedDay: Int,
  displayedDate: java.time.LocalDate,
  isDateOverridden: Boolean,
  showRpeDialog: Boolean,
  showCustomModeDialog: Boolean,
  editingCustomMode: CustomWorkoutMode?,
  showAddExerciseDialog: Boolean,
  showEditTemplateSheet: Boolean,
  showWorkoutPickerSheet: Boolean,
  inspectingProgressionTarget: Triple<String, String, BlockKind>?,
  onDismissRpe: () -> Unit,
  onDismissCustomMode: () -> Unit,
  onDismissAddExercise: () -> Unit,
  onDismissEditTemplate: () -> Unit,
  onDismissWorkoutPicker: () -> Unit,
  onCloseChooser: () -> Unit,
  onDismissProgression: () -> Unit
) {
  if (showRpeDialog) SaveSessionRpeDialog(onDismiss = onDismissRpe, onConfirm = { rpe -> onDismissRpe(); viewModel.saveCurrentSession(rpe) })
  if (showCustomModeDialog) {
    CustomWorkoutModeDialog(
      existingMode = editingCustomMode,
      onDismiss = onDismissCustomMode,
      onSave = { mode -> viewModel.saveCustomWorkoutMode(mode); onDismissCustomMode() },
      onDelete = { id -> viewModel.deleteCustomWorkoutMode(id); onDismissCustomMode() }
    )
  }
  TrainOverlayDialogs(
    viewModel, state, catalog, slotKey, fallbackDaySlot, editableTemplate, selectedDay, displayedDate, isDateOverridden,
    showAddExerciseDialog, showEditTemplateSheet, showWorkoutPickerSheet, inspectingProgressionTarget,
    onDismissAddExercise, onDismissEditTemplate, onDismissWorkoutPicker, onCloseChooser, onDismissProgression
  )
}

@Composable
private fun TrainExerciseList(
  viewModel: AppViewModel, state: com.cyril.workouttracker.data.PersistedAppState, catalog: List<CatalogExercise>,
  listState: androidx.compose.foundation.lazy.LazyListState, activeTemplate: DayTemplate?, draftKey: String,
  drafts: List<com.cyril.workouttracker.data.DraftEntryInput>, expandedItemId: String?, isCustom: Boolean,
  availableTimeModes: List<WorkoutTimeMode>, effectiveTimeMode: WorkoutTimeMode,
  availableCustomModes: List<CustomWorkoutMode>, effectiveCustomMode: CustomWorkoutMode?,
  onCloseChooser: () -> Unit, onShowAddExercise: () -> Unit, onShowEditTemplate: () -> Unit,
  onAddCustomMode: () -> Unit, onManageCustomMode: (CustomWorkoutMode) -> Unit,
  onOpenHistory: (String, String, BlockKind) -> Unit, modifier: Modifier = Modifier
) {
  var isReordering by remember(draftKey) { mutableStateOf(false) }
  LaunchedEffect(drafts.size) { if (drafts.size <= 1 && isReordering) isReordering = false }
  val canAddCustomMode = !isCustom && activeTemplate != null && activeTemplate.items.isNotEmpty()
  val showModeTrack = !isCustom && (availableTimeModes.size > 1 || availableCustomModes.isNotEmpty())
  LazyColumn(
    state = listState, modifier = modifier,
    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp)
  ) {
    if (showModeTrack || canAddCustomMode || drafts.size > 1) {
      item {
        TrainListControlsRow(
          showModeTrack, availableTimeModes, effectiveTimeMode, availableCustomModes, effectiveCustomMode,
          canAddCustomMode, drafts.size > 1, isReordering, viewModel::selectTimeMode,
          { viewModel.selectCustomMode(it.id) }, onAddCustomMode, onManageCustomMode, { isReordering = !isReordering }
        )
      }
    }
    if (drafts.isEmpty()) {
      item { EmptyDayTonalCard(isCustom = isCustom, onAddExercise = onShowAddExercise, onEditTemplate = onShowEditTemplate) }
    } else if (isReordering) {
      itemsIndexed(drafts, key = { _, d -> d.itemId }) { index, draft ->
        TrainReorderDraftRow(draft, index, drafts.size) { from, to -> viewModel.reorderDraftItems(draftKey, from, to) }
      }
    } else {
      items(drafts, key = { it.itemId }) { draft ->
        TrainDraftExerciseItem(
          viewModel, state, catalog, activeTemplate, draftKey, draft, effectiveTimeMode, effectiveCustomMode,
          isCustom, expandedItemId == draft.itemId, onCloseChooser, onOpenHistory
        )
      }
    }
    item {
      Spacer(modifier = Modifier.height(4.dp))
      FilledTonalButton(onClick = onShowAddExercise, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Text(tr("+ Add Movement / WOD", "+ Übung / WOD hinzufügen"))
      }
      Spacer(modifier = Modifier.height(12.dp))
    }
  }
}

@Composable
private fun TrainMinimizedTimerBars(viewModel: AppViewModel) {
  val context = LocalContext.current
  val activeTimer by viewModel.activeTimerState.collectAsState()
  if (activeTimer.isFullScreenOpen) return
  when (val timer = activeTimer) {
    ActiveTimerUiState.Idle -> Unit
    is ActiveTimerUiState.Dense -> DenseSetTopBar(
      state = timer.snapshot,
      onExpandFullScreen = { WorkoutTimerCoordinator.expandFullScreenTimer() },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseDense(context) },
      onReset = { WorkoutTimerCoordinator.resetDense(context) },
      onDismiss = { WorkoutTimerCoordinator.dismissDense(context) },
      onAdjustLive = { dr, di -> viewModel.adjustActiveTimerAndSync { WorkoutTimerCoordinator.adjustDenseLive(context, dr, di) } }
    )
    is ActiveTimerUiState.Failure -> FailureSetTopBar(
      state = timer.snapshot,
      onExpandFullScreen = { WorkoutTimerCoordinator.expandFullScreenTimer() },
      onAdvancePhase = { WorkoutTimerCoordinator.advanceFailurePhase(context) },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseFailure(context) },
      onReset = { WorkoutTimerCoordinator.resetFailure(context) },
      onDismiss = { WorkoutTimerCoordinator.dismissFailure(context) },
      onAdjustLive = { ds, dr -> viewModel.adjustActiveTimerAndSync { WorkoutTimerCoordinator.adjustFailureLive(context, ds, dr) } }
    )
    is ActiveTimerUiState.NormalRest -> NormalRestTopBar(
      state = timer.snapshot,
      onExpandFullScreen = { WorkoutTimerCoordinator.expandFullScreenTimer() },
      onAdjustSeconds = { delta -> viewModel.adjustActiveTimerAndSync { WorkoutTimerCoordinator.adjustNormalRestBy(delta) } },
      onTogglePause = { WorkoutTimerCoordinator.toggleNormalRestPause(context) },
      onReset = { WorkoutTimerCoordinator.resetNormalRestBar(context) },
      onDismiss = { WorkoutTimerCoordinator.dismissNormalRestBar(context) }
    )
    is ActiveTimerUiState.Wod -> WodTimerTopBar(
      presetName = timer.preset.name,
      snapshot = timer.snapshot,
      activeStage = timer.preset.stages.getOrNull(timer.snapshot.stageIndex),
      onExpandFullScreen = { WorkoutTimerCoordinator.expandFullScreenTimer() },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseWod(context) },
      onDismiss = { WorkoutTimerCoordinator.stopAndClearWod(context) },
      onTransformStage = { tx -> viewModel.adjustActiveTimerAndSync { WorkoutTimerCoordinator.updateWodActiveStage(context, tx) } }
    )
  }
}

@Composable
private fun TrainHeaderCard(
  viewModel: AppViewModel,
  templates: Map<String, DayTemplate>,
  headerTitle: String,
  selectedWeek: WeekParity,
  selectedDay: Int,
  scheduledParity: WeekParity,
  isCustom: Boolean,
  customTitle: String,
  isDateOverridden: Boolean,
  currentWorkoutLabel: String,
  canEditTemplate: Boolean,
  showHeaderClear: Boolean,
  completedCount: Int,
  totalCount: Int,
  isChoosingWorkout: Boolean,
  onToggleChooser: () -> Unit,
  onCloseChooser: () -> Unit,
  onOpenEditTemplate: () -> Unit,
  onOpenWorkoutPicker: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val lang = LocalAppLanguage.current
  val subtitle = if (isCustom) tr("Custom Session", "Freies Training")
  else "${tr("Week", "Woche")} ${selectedWeek.name} · ${WeekScheduleCalculator.weekdayShortLabel(selectedDay, lang)}" + if (isDateOverridden) " · ${tr("Swapped", "Getauscht")}" else ""
  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      TrainHeaderSummaryRow(
        headerTitle = headerTitle,
        subtitle = subtitle,
        isChoosingWorkout = isChoosingWorkout,
        showHeaderClear = showHeaderClear,
        completedCount = completedCount,
        totalCount = totalCount,
        onToggleChooser = onToggleChooser,
        onClear = { viewModel.resetCurrentDraft() },
        onCloseChooser = onCloseChooser
      )
      AnimatedVisibility(visible = isChoosingWorkout, enter = expandVertically(), exit = shrinkVertically()) {
        WorkoutChooserPanel(
          viewModel, templates, selectedWeek, selectedDay, scheduledParity, isCustom, customTitle,
          isDateOverridden, currentWorkoutLabel, canEditTemplate, onCloseChooser, onOpenEditTemplate, onOpenWorkoutPicker
        )
      }
    }
  }
}

@Composable
private fun TrainHeaderSummaryRow(
  headerTitle: String,
  subtitle: String,
  isChoosingWorkout: Boolean,
  showHeaderClear: Boolean,
  completedCount: Int,
  totalCount: Int,
  onToggleChooser: () -> Unit,
  onClear: () -> Unit,
  onCloseChooser: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Row(
    modifier = Modifier.fillMaxWidth().clickable(onClick = onToggleChooser).padding(vertical = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(headerTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Icon(
          imageVector = if (isChoosingWorkout) AppIcons.ChevronUp else AppIcons.ChevronDown,
          contentDescription = if (isChoosingWorkout) tr("Hide workout chooser", "Workout-Auswahl schließen") else tr("Choose workout", "Workout wählen"),
          tint = cs.onSurfaceVariant,
          modifier = Modifier.size(16.dp)
        )
      }
      Text(subtitle, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      HeartRateHeaderPill(onBeforeOpen = onCloseChooser)
      if (showHeaderClear) {
        TextButton(onClick = onClear, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp), modifier = Modifier.height(26.dp)) {
          Text(tr("Clear", "Leeren"), fontSize = 11.sp, color = cs.onSurfaceVariant)
        }
      }
      Text(
        text = if (totalCount == 0) tr("Rest / Open", "Ruhetag / Offen") else "$completedCount/$totalCount ${tr("done", "erl.")}",
        style = MaterialTheme.typography.labelMedium,
        color = if (completedCount > 0) cs.primary else cs.onSurfaceVariant
      )
    }
  }
}

@Composable
private fun WorkoutChooserPanel(
  viewModel: AppViewModel,
  templates: Map<String, DayTemplate>,
  selectedWeek: WeekParity,
  selectedDay: Int,
  scheduledParity: WeekParity,
  isCustom: Boolean,
  customTitle: String,
  isDateOverridden: Boolean,
  currentWorkoutLabel: String,
  canEditTemplate: Boolean,
  onCloseChooser: () -> Unit,
  onOpenEditTemplate: () -> Unit,
  onOpenWorkoutPicker: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(WeekParity.A, WeekParity.B).forEach { parity ->
          FilterChip(
            selected = !isCustom && selectedWeek == parity,
            onClick = { viewModel.selectWeek(parity) },
            label = { Text(if (scheduledParity == parity) "${tr("Week", "Woche")} ${parity.name} •" else "${tr("Week", "Woche")} ${parity.name}", fontSize = 12.sp) },
            shape = CircleShape
          )
        }
        FilterChip(selected = isCustom, onClick = { viewModel.enterCustomWorkoutMode() }, label = { Text(tr("+ Custom", "+ Frei"), fontSize = 12.sp) }, shape = CircleShape)
      }
      if (canEditTemplate) {
        TextButton(onClick = onOpenEditTemplate, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) {
          Text(tr("Edit", "Bearbeiten"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    }
    if (!isCustom) {
      WeekdayPillStrip(viewModel, templates, selectedWeek, selectedDay, onCloseChooser)
      SelectedDateWorkoutRow(currentWorkoutLabel, isDateOverridden, onOpenWorkoutPicker) {
        viewModel.resetSelectedDateWorkoutToDefault(); onCloseChooser()
      }
      if (selectedWeek != scheduledParity) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
          Text(tr("Active schedule is Week ${scheduledParity.name}", "Aktiver Plan ist Woche ${scheduledParity.name}"), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
          Text(
            text = tr("Set Week ${selectedWeek.name} as current", "Woche ${selectedWeek.name} als aktiv setzen"),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = cs.primary,
            modifier = Modifier.clickable { viewModel.flipScheduleParityToSelectedWeek() }
          )
        }
      }
    } else {
      OutlinedTextField(
        value = customTitle,
        onValueChange = viewModel::updateCustomTitle,
        label = { Text(tr("Custom Session Title", "Titel des freien Trainings")) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
      )
    }
  }
}

@Composable
private fun WeekdayPillStrip(
  viewModel: AppViewModel,
  templates: Map<String, DayTemplate>,
  selectedWeek: WeekParity,
  selectedDay: Int,
  onSelectComplete: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val lang = LocalAppLanguage.current
  Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    for (day in 1..7) {
      val isSelected = selectedDay == day
      val effSlot = viewModel.effectiveSlotIdFor(selectedWeek, day)
      val dayOverridden = viewModel.hasOverrideFor(selectedWeek, day)
      val hasItems = effSlot != DayTemplate.REST_OPEN_SLOT_ID && templates[effSlot]?.items?.isNotEmpty() == true
      Surface(
        onClick = { viewModel.selectDayOfWeek(day); onSelectComplete() },
        shape = CircleShape,
        color = when { isSelected -> cs.primaryContainer; hasItems -> cs.surfaceContainerHigh; else -> cs.surfaceContainerLowest }
      ) {
        val shortLabel = WeekScheduleCalculator.weekdayShortLabel(day, lang)
        Text(
          text = if (dayOverridden) "$shortLabel•" else shortLabel,
          color = when { isSelected -> cs.onPrimaryContainer; hasItems -> cs.onSurface; else -> cs.onSurfaceVariant.copy(alpha = 0.65f) },
          fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
          fontSize = 12.sp,
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
      }
    }
  }
}

@Composable
private fun SelectedDateWorkoutRow(
  currentWorkoutLabel: String,
  isDateOverridden: Boolean,
  onOpenWorkoutPicker: () -> Unit,
  onResetDay: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
    Surface(onClick = onOpenWorkoutPicker, shape = CircleShape, color = if (isDateOverridden) cs.secondaryContainer else cs.surfaceContainerHigh) {
      Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Workout: $currentWorkoutLabel", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (isDateOverridden) cs.onSecondaryContainer else cs.onSurface)
        Icon(AppIcons.ChevronDown, contentDescription = tr("Choose workout", "Workout wählen"), tint = if (isDateOverridden) cs.onSecondaryContainer else cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
      }
    }
    if (isDateOverridden) {
      TextButton(onClick = onResetDay, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp), modifier = Modifier.height(28.dp)) {
        Text(tr("Reset day", "Tag zurücksetzen"), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
      }
    }
  }
}

@Composable
private fun TrainBottomLogBar(completedCount: Int, onClear: () -> Unit, onSave: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  AnimatedVisibility(visible = completedCount > 0, enter = expandVertically(), exit = shrinkVertically()) {
    Surface(
      color = cs.surfaceContainerHigh,
      shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
      tonalElevation = 3.dp,
      modifier = Modifier.fillMaxWidth()
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(tr("$completedCount logged", "$completedCount erledigt"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
          Text(tr("Skipped items keep last week's weights", "Übersprungene Übungen behalten letzte Werte"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          TextButton(onClick = onClear) { Text(tr("Clear", "Leeren"), fontSize = 12.sp, color = cs.onSurfaceVariant) }
          Button(onClick = onSave, shape = CircleShape) { Text(tr("Save Session", "Speichern"), fontWeight = FontWeight.Bold) }
        }
      }
    }
  }
}

@Composable
private fun EmptyDayTonalCard(isCustom: Boolean, onAddExercise: () -> Unit, onEditTemplate: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(
        text = if (isCustom) tr("Add movements to your custom workout", "Übungen zum freien Training hinzufügen") else tr("No exercises in this day's template yet", "Noch keine Übungen in dieser Tagesvorlage"),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
      )
      if (!isCustom) {
        Text(
          text = tr("Set up your recurring exercises for this day, or log a one-off movement.", "Lege deine wiederkehrenden Übungen für diesen Tag fest oder füge eine einmalige Übung hinzu."),
          style = MaterialTheme.typography.bodySmall,
          color = cs.onSurfaceVariant
        )
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!isCustom) {
          Button(onClick = onEditTemplate, shape = CircleShape) { Text(tr("Set Up Day Template", "Vorlage einrichten")) }
          FilledTonalButton(onClick = onAddExercise, shape = CircleShape) { Text(tr("+ One-Off", "+ Einmalig")) }
        } else {
          Button(onClick = onAddExercise, shape = CircleShape) { Text(tr("+ Add Movement", "+ Übung")) }
        }
      }
    }
  }
}
