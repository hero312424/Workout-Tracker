package com.cyril.workouttracker.ui.train

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.AppViewModel
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CatalogExercise
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.ExerciseProgressionAnalyzer
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WeekScheduleCalculator
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.chipLabel
import com.cyril.workouttracker.i18n.localizeTemplateDisplayTitle
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.ui.history.ExerciseProgressionSheet
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrainOverlayDialogs(
  viewModel: AppViewModel,
  state: PersistedAppState,
  catalog: List<CatalogExercise>,
  slotKey: String,
  fallbackDaySlot: String,
  editableTemplate: DayTemplate?,
  selectedDay: Int,
  displayedDate: LocalDate,
  isDateOverridden: Boolean,
  showAddExerciseDialog: Boolean,
  showEditTemplateSheet: Boolean,
  showWorkoutPickerSheet: Boolean,
  inspectingProgressionTarget: Triple<String, String, BlockKind>?,
  onDismissAddExercise: () -> Unit,
  onDismissEditTemplate: () -> Unit,
  onDismissWorkoutPicker: () -> Unit,
  onCloseChooser: () -> Unit,
  onDismissProgression: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  if (showAddExerciseDialog) {
    AddAdHocExerciseDialog(
      catalog = catalog,
      onDismiss = onDismissAddExercise,
      onAdd = { name, kind, setMode, wod ->
        viewModel.addAdHocExerciseToCurrentSlot(name, kind, setMode, wod)
        onDismissAddExercise()
      }
    )
  }
  if (showEditTemplateSheet && editableTemplate != null) {
    ModalBottomSheet(onDismissRequest = onDismissEditTemplate, containerColor = cs.surfaceContainerLow) {
      TemplateEditorSheetContent(
        template = editableTemplate,
        catalog = catalog,
        onSave = { viewModel.saveEditedTemplate(it); onDismissEditTemplate() },
        onCancel = onDismissEditTemplate
      )
    }
  }
  if (showWorkoutPickerSheet) {
    val lang = LocalAppLanguage.current
    ModalBottomSheet(onDismissRequest = onDismissWorkoutPicker, containerColor = cs.surfaceContainerLow) {
      DayWorkoutPickerSheetContent(
        templates = state.templates,
        currentSlotKey = slotKey,
        dateLabel = "${WeekScheduleCalculator.weekdayShortLabel(selectedDay, lang)}, $displayedDate",
        isOverridden = isDateOverridden,
        scheduledDefaultTitle = localizeTemplateDisplayTitle(state.templates[fallbackDaySlot]?.title ?: "Rest / Open", lang),
        onSelectSlot = { viewModel.assignWorkoutToSelectedDate(it); onDismissWorkoutPicker(); onCloseChooser() },
        onResetToDefault = { viewModel.resetSelectedDateWorkoutToDefault(); onDismissWorkoutPicker(); onCloseChooser() },
        onSelectCustom = { viewModel.enterCustomWorkoutMode(); onDismissWorkoutPicker(); onCloseChooser() }
      )
    }
  }
  inspectingProgressionTarget?.let { (itemId, exerciseName, kind) ->
    val summary = remember(state.sessions, itemId, exerciseName, kind) {
      ExerciseProgressionAnalyzer.analyzeForItem(state.sessions, itemId, exerciseName, kind)
    }
    ExerciseProgressionSheet(summary = summary, onDismiss = onDismissProgression)
  }
}

private val BLOCK_KIND_ORDER = listOf(
  BlockKind.STRENGTH,
  BlockKind.WOD,
  BlockKind.PLYO,
  BlockKind.INTERVAL,
  BlockKind.SKILL_PREP
)

private val SET_MODE_OPTIONS = listOf(
  SetMode.NORMAL to "Normal",
  SetMode.DENSE to "5D",
  SetMode.THREE_X_MAX to "3×Max"
)

@Composable
internal fun BlockKindChipRow(
  selected: BlockKind,
  labelFontSize: TextUnit = TextUnit.Unspecified,
  onSelect: (BlockKind) -> Unit
) {
  val lang = LocalAppLanguage.current
  Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    BLOCK_KIND_ORDER.forEach { kind ->
      FilterChip(
        selected = selected == kind,
        onClick = { onSelect(kind) },
        label = { Text(kind.chipLabel(lang), fontSize = labelFontSize) },
        shape = CircleShape
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SetModeSegmentedRow(selected: SetMode, onSelect: (SetMode) -> Unit) {
  SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
    SET_MODE_OPTIONS.forEachIndexed { index, (mode, label) ->
      SegmentedButton(
        selected = selected == mode,
        onClick = { onSelect(mode) },
        shape = SegmentedButtonDefaults.itemShape(index = index, count = SET_MODE_OPTIONS.size)
      ) { Text(label, fontSize = 11.sp) }
    }
  }
}

@Composable
internal fun DayWorkoutPickerSheetContent(
  templates: Map<String, DayTemplate>,
  currentSlotKey: String,
  dateLabel: String,
  isOverridden: Boolean,
  scheduledDefaultTitle: String,
  onSelectSlot: (String) -> Unit,
  onResetToDefault: () -> Unit,
  onSelectCustom: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val lang = LocalAppLanguage.current
  val selectableTemplates = remember(templates) { deduplicatedWorkoutTemplates(templates) }

  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    Text(tr("Choose Workout for $dateLabel", "Workout für $dateLabel wählen"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Text(tr("Overrides only this date — next week resets to normal.", "Gilt nur für dieses Datum — nächste Woche läuft wieder der normale Plan."), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    if (isOverridden) {
      FilledTonalButton(onClick = onResetToDefault, shape = CircleShape, modifier = Modifier.fillMaxWidth()) {
        Text(tr("Reset to Scheduled ($scheduledDefaultTitle)", "Auf Plan zurücksetzen ($scheduledDefaultTitle)"), fontWeight = FontWeight.SemiBold)
      }
    }
    LazyColumn(modifier = Modifier.fillMaxWidth().height(340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      items(selectableTemplates, key = { it.slotId }) { tpl ->
        val preview = tpl.items.take(4).joinToString(", ") { it.exerciseName }
          .let { if (tpl.items.size > 4) "$it…" else it }
          .ifBlank { tr("Empty template", "Leere Vorlage") }
        WorkoutPickerOptionRow(
          title = localizeTemplateDisplayTitle(tpl.title, lang),
          subtitle = preview,
          trailing = "${tpl.items.size} ${tr("items", "Üb.")}",
          selected = tpl.slotId == currentSlotKey,
          onClick = { onSelectSlot(tpl.slotId) }
        )
      }
      item {
        WorkoutPickerOptionRow(
          title = tr("Rest / Open Day", "Ruhetag / Offen"),
          subtitle = null,
          trailing = "0 ${tr("items", "Üb.")}",
          selected = currentSlotKey == DayTemplate.REST_OPEN_SLOT_ID,
          onClick = { onSelectSlot(DayTemplate.REST_OPEN_SLOT_ID) }
        )
      }
      item {
        OutlinedButton(onClick = onSelectCustom, shape = CircleShape, modifier = Modifier.fillMaxWidth()) {
          Text(tr("+ Custom One-Off Session", "+ Einmaliges freies Training"))
        }
      }
    }
    Spacer(modifier = Modifier.height(12.dp))
  }
}

private fun deduplicatedWorkoutTemplates(templates: Map<String, DayTemplate>): List<DayTemplate> {
  val ordered = buildList {
    for (day in 1..7) {
      for (week in listOf(WeekParity.A, WeekParity.B)) {
        templates[DayTemplate.slotIdFor(week, day)]?.let(::add)
      }
    }
  }
  val candidates = ordered.filter { it.items.isNotEmpty() }.ifEmpty { ordered }
  val deduped = mutableListOf<DayTemplate>()
  for (tpl in candidates) {
    val isDuplicate = deduped.any { prev ->
      prev.dayOfWeek == tpl.dayOfWeek && prev.title == tpl.title && prev.items.map { it.exerciseName } == tpl.items.map { it.exerciseName }
    }
    if (!isDuplicate) deduped.add(tpl)
  }
  return deduped
}

@Composable
private fun WorkoutPickerOptionRow(
  title: String,
  subtitle: String?,
  trailing: String,
  selected: Boolean,
  onClick: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(
    onClick = onClick,
    color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
    shape = RoundedCornerShape(14.dp),
    modifier = Modifier.fillMaxWidth()
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = title,
          fontWeight = if (subtitle != null) FontWeight.Bold else FontWeight.SemiBold,
          fontSize = 14.sp,
          color = if (selected) cs.onPrimaryContainer else cs.onSurface
        )
        if (subtitle != null) {
          Text(
            text = subtitle,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant
          )
        }
      }
      Text(trailing, fontSize = 11.sp, color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant)
    }
  }
}

@Composable
internal fun AddAdHocExerciseDialog(
  catalog: List<CatalogExercise>,
  onDismiss: () -> Unit,
  onAdd: (name: String, kind: BlockKind, setMode: SetMode, wodConfig: WodConfig?) -> Unit
) {
  var name by remember { mutableStateOf("") }
  var kind by remember { mutableStateOf(BlockKind.STRENGTH) }
  var setMode by remember { mutableStateOf(SetMode.NORMAL) }
  var wodConfig by remember { mutableStateOf(WodConfig()) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(tr("Add Movement / WOD", "Übung / WOD hinzufügen")) },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        BlockKindChipRow(selected = kind, onSelect = { kind = it })
        if (kind == BlockKind.WOD) {
          OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(tr("WOD Title (e.g. EMOM Metcon)", "WOD-Titel (z. B. EMOM Metcon)")) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
          )
          WodConfigEditor(wodConfig = wodConfig, catalog = catalog, onChange = { wodConfig = it })
        } else {
          ExercisePickerWheel(
            catalog = catalog,
            query = name,
            onQueryChange = { name = it },
            onSelect = { picked ->
              name = picked.displayName
              if (picked.lastKind != BlockKind.WOD) {
                kind = picked.lastKind
                setMode = picked.lastSetMode
              }
            },
            label = tr("Movement / Interval Name", "Übung / Intervall-Name")
          )
          if (kind == BlockKind.STRENGTH) {
            SetModeSegmentedRow(selected = setMode, onSelect = { setMode = it })
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val resolved = name.trim().ifEmpty { if (kind == BlockKind.WOD) wodConfig.format.chipLabel() else "" }
          if (resolved.isNotBlank()) onAdd(resolved, kind, setMode, if (kind == BlockKind.WOD) wodConfig.sanitized() else null)
        }
      ) { Text(tr("Add", "Hinzufügen")) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel", "Abbrechen")) } }
  )
}
