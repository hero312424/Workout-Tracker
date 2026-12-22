package com.cyril.workouttracker.ui.train

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.AppViewModel
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CatalogExercise
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.ExerciseCatalog
import com.cyril.workouttracker.data.ExerciseProgressionAnalyzer
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.MovementPrAnalyzer
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SetLogHelper
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.WorkoutDraftBuilder
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.data.parseMinutesToSeconds
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.LiveTimerAdjuster
import com.cyril.workouttracker.ui.theme.AppIcons

@Composable
internal fun TrainDraftExerciseItem(
  viewModel: AppViewModel,
  state: PersistedAppState,
  catalog: List<CatalogExercise>,
  activeTemplate: DayTemplate?,
  draftKey: String,
  draft: DraftEntryInput,
  effectiveTimeMode: WorkoutTimeMode,
  isCustom: Boolean,
  isExpanded: Boolean,
  onCloseChooser: () -> Unit,
  onOpenHistory: (String, String, BlockKind) -> Unit
) {
  val context = LocalContext.current
  val templateItem = activeTemplate?.items?.firstOrNull { item ->
    item.id == draft.itemId ||
      item.quickOverrideId == draft.itemId ||
      (item.kbSwapName.isNotBlank() && WorkoutDraftBuilder.sharedKbItemId(item.kbSwapName) == draft.itemId)
  }
  val latest = remember(state.sessions, state.seedBaselines, state.latestByItem, draft.itemId, draft.exerciseName, draft.kind) {
    ExerciseCatalog.resolveLatestEntry(draft.itemId, draft.exerciseName, draft.kind, state)
  }
  val historyCount = remember(state.sessions, draft.itemId, draft.exerciseName, draft.kind) {
    ExerciseProgressionAnalyzer.countForItem(state.sessions, draft.itemId, draft.exerciseName, draft.kind)
  }
  val priorPr = remember(state.sessions, draft.itemId, draft.exerciseName, draft.kind) {
    if (draft.kind == BlockKind.STRENGTH) MovementPrAnalyzer.analyzeStrengthPrs(state.sessions, draft.itemId, draft.exerciseName) else null
  }
  val isNewPr = remember(priorPr, draft.isCompleted, draft.setLogs, draft.setsText, draft.repsText, draft.weightText, draft.setMode) {
    draft.isCompleted && priorPr != null && MovementPrAnalyzer.isNewStrengthPr(draft, priorPr)
  }
  val globalNormalRestSec = state.settings.normalRestSec
  val showTemplateDiff = !isCustom && activeTemplate != null &&
    LiveTimerAdjuster.hasTimingDiffFromTemplate(draft, templateItem, globalNormalRestSec)
  SwipeActionRow(
    onSwipeLeftDelete = { viewModel.removeDraftItem(draftKey, draft.itemId) },
    onSwipeRightArchive = { viewModel.archiveDraftItemForToday(draftKey, draft.itemId) },
    rightActionLabel = tr("Skip Today", "Heute überspringen")
  ) {
    AccordionExerciseRow(
      draft = draft,
      catalog = catalog,
      prescription = WorkoutDraftBuilder.prescriptionForDraft(templateItem, draft, effectiveTimeMode),
      latest = latest,
      historyCount = historyCount,
      isNewPr = isNewPr,
      isExpanded = isExpanded,
      globalNormalRestSec = globalNormalRestSec,
      showTemplateDiff = showTemplateDiff,
      onToggleExpand = { onCloseChooser(); viewModel.toggleExpandedItem(draft.itemId) },
      onCheckedChange = { checked -> onCloseChooser(); viewModel.onCheckboxChangedForItem(draftKey, draft, checked) },
      onUpdate = { updated -> viewModel.updateDraftItem(draftKey, draft.itemId) { updated } },
      onSaveDefault = { activeTemplate?.let { viewModel.saveDraftTimingAsTemplateDefault(it.slotId, draft) } },
      onResetDefault = { templateItem?.let { tmpl -> viewModel.updateDraftItem(draftKey, draft.itemId) { LiveTimerAdjuster.resetDraftTimingToTemplate(it, tmpl) } } },
      onTriggerDense5D = { onCloseChooser(); viewModel.triggerDense5DBar(context, draftKey, draft) },
      onTriggerFailure3xMax = { onCloseChooser(); viewModel.triggerFailure3xMaxBar(context, draftKey, draft) },
      onTriggerNormalRest = { onCloseChooser(); viewModel.triggerNormalRestBar(context, draftKey, draft) },
      onTriggerInterval = { onCloseChooser(); viewModel.launchIntervalTimerFromDraft(context, draftKey, draft) },
      onTriggerWod = { onCloseChooser(); viewModel.launchWodTimerFromDraft(context, draftKey, draft) },
      onOpenHistory = { onOpenHistory(draft.itemId, draft.exerciseName, draft.kind) }
    )
  }
}

@Composable
internal fun AccordionExerciseRow(
  draft: DraftEntryInput,
  catalog: List<CatalogExercise> = emptyList(),
  prescription: String,
  latest: LoggedEntry?,
  historyCount: Int,
  isNewPr: Boolean = false,
  isExpanded: Boolean,
  globalNormalRestSec: Int = AppSettings.DEFAULT_NORMAL_REST_SEC,
  showTemplateDiff: Boolean = false,
  onToggleExpand: () -> Unit,
  onCheckedChange: (Boolean) -> Unit,
  onUpdate: (DraftEntryInput) -> Unit,
  onSaveDefault: () -> Unit = {},
  onResetDefault: () -> Unit = {},
  onTriggerDense5D: () -> Unit,
  onTriggerFailure3xMax: () -> Unit,
  onTriggerNormalRest: () -> Unit,
  onTriggerInterval: () -> Unit,
  onTriggerWod: () -> Unit = {},
  onOpenHistory: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val containerColor = when {
    isExpanded -> cs.surfaceContainerHigh
    draft.isCompleted -> cs.secondaryContainer.copy(alpha = 0.55f)
    else -> cs.surfaceContainerLow
  }
  val inlineMetrics = remember(draft, prescription, latest) {
    buildInlineCompactSummary(draft, prescription, latest)
  }

  Surface(color = containerColor, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.fillMaxWidth()) {
      AccordionHeaderRow(
        draft = draft, inlineMetrics = inlineMetrics, latest = latest, isNewPr = isNewPr, isExpanded = isExpanded,
        globalNormalRestSec = globalNormalRestSec, onToggleExpand = onToggleExpand, onCheckedChange = onCheckedChange,
        onTriggerDense5D = onTriggerDense5D, onTriggerFailure3xMax = onTriggerFailure3xMax,
        onTriggerNormalRest = onTriggerNormalRest, onTriggerInterval = onTriggerInterval, onTriggerWod = onTriggerWod
      )
      AnimatedVisibility(visible = isExpanded, enter = expandVertically(), exit = shrinkVertically()) {
        AccordionExpandedBody(draft, catalog, prescription, latest, historyCount, globalNormalRestSec, showTemplateDiff, onUpdate, onSaveDefault, onResetDefault, onOpenHistory)
      }
    }
  }
}

@Composable
private fun AccordionHeaderRow(
  draft: DraftEntryInput, inlineMetrics: String, latest: LoggedEntry?, isNewPr: Boolean, isExpanded: Boolean,
  globalNormalRestSec: Int, onToggleExpand: () -> Unit, onCheckedChange: (Boolean) -> Unit,
  onTriggerDense5D: () -> Unit, onTriggerFailure3xMax: () -> Unit, onTriggerNormalRest: () -> Unit,
  onTriggerInterval: () -> Unit, onTriggerWod: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onToggleExpand)
      .padding(start = 6.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Checkbox(checked = draft.isCompleted, onCheckedChange = onCheckedChange, modifier = Modifier.size(36.dp))
    Spacer(modifier = Modifier.width(4.dp))
    Text(
      text = buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = cs.onSurface, fontSize = 14.sp)) {
          append(draft.exerciseName.ifBlank { tr("New exercise…", "Neue Übung…") })
        }
        if (inlineMetrics.isNotBlank()) {
          withStyle(SpanStyle(color = cs.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Normal)) {
            append("  •  $inlineMetrics")
          }
        }
      },
      maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
    )
    if (isNewPr) {
      Spacer(modifier = Modifier.width(6.dp))
      PrAmberPill(text = tr("NEW PR", "NEUER PR"), compact = true)
    }
    ExerciseQuickActionPill(
      draft = draft, globalNormalRestSec = globalNormalRestSec, onTriggerDense5D = onTriggerDense5D,
      onTriggerFailure3xMax = onTriggerFailure3xMax, onTriggerNormalRest = onTriggerNormalRest,
      onTriggerInterval = onTriggerInterval, onTriggerWod = onTriggerWod
    )
    val badgeSig = latest?.progressionSignal ?: ProgressionSignal.NONE
    if (badgeSig != ProgressionSignal.NONE) {
      Spacer(modifier = Modifier.width(6.dp))
      TonalSignalBadge(signal = badgeSig)
    }
    Spacer(modifier = Modifier.width(6.dp))
    Icon(
      imageVector = if (isExpanded) AppIcons.ChevronUp else AppIcons.ChevronDown,
      contentDescription = if (isExpanded) tr("Collapse", "Einklappen") else tr("Expand", "Ausklappen"),
      tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp)
    )
  }
}

@Composable
private fun ExerciseQuickActionPill(
  draft: DraftEntryInput,
  globalNormalRestSec: Int,
  onTriggerDense5D: () -> Unit,
  onTriggerFailure3xMax: () -> Unit,
  onTriggerNormalRest: () -> Unit,
  onTriggerInterval: () -> Unit,
  onTriggerWod: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val label = quickActionPillLabel(draft, globalNormalRestSec, LocalAppLanguage.current) ?: return
  val (colors, onClick) = when {
    draft.kind == BlockKind.STRENGTH && draft.setMode == SetMode.DENSE -> (cs.primaryContainer to cs.onPrimaryContainer) to onTriggerDense5D
    draft.kind == BlockKind.STRENGTH && draft.setMode == SetMode.THREE_X_MAX -> (cs.tertiaryContainer to cs.onTertiaryContainer) to onTriggerFailure3xMax
    draft.kind == BlockKind.STRENGTH && draft.setMode == SetMode.NORMAL -> (cs.secondaryContainer to cs.onSecondaryContainer) to onTriggerNormalRest
    draft.kind == BlockKind.INTERVAL -> (cs.primaryContainer to cs.onPrimaryContainer) to onTriggerInterval
    draft.kind == BlockKind.WOD -> (cs.primaryContainer to cs.onPrimaryContainer) to onTriggerWod
    else -> return
  }
  Spacer(modifier = Modifier.width(6.dp))
  Surface(onClick = onClick, shape = CircleShape, color = colors.first) {
    Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = colors.second, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
  }
}

@Composable
private fun AccordionExpandedBody(
  draft: DraftEntryInput,
  catalog: List<CatalogExercise>,
  prescription: String,
  latest: LoggedEntry?,
  historyCount: Int,
  globalNormalRestSec: Int,
  showTemplateDiff: Boolean,
  onUpdate: (DraftEntryInput) -> Unit,
  onSaveDefault: () -> Unit,
  onResetDefault: () -> Unit,
  onOpenHistory: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Column(
    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp, top = 2.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
    if (draft.itemId.startsWith("custom_") || draft.exerciseName.isEmpty()) {
      OutlinedTextField(
        value = draft.exerciseName,
        onValueChange = { onUpdate(draft.copy(exerciseName = it, isCompleted = true)) },
        label = { Text(tr("Exercise Name", "Übungsname")) },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
      )
    }
    val contextLines = buildList {
      if (prescription.isNotBlank()) add("${tr("Target", "Ziel")}: $prescription")
      if (latest != null && latest.difficultyNote.isNotBlank()) add("${tr("Last note", "Letzte Notiz")}: \"${latest.difficultyNote}\"")
    }
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      if (contextLines.isNotEmpty()) {
        Text(
          text = contextLines.joinToString("  •  "),
          style = MaterialTheme.typography.bodySmall,
          color = cs.onSurfaceVariant,
          modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
      } else {
        Spacer(modifier = Modifier.weight(1f))
      }
      Surface(
        onClick = onOpenHistory,
        shape = CircleShape,
        color = if (historyCount > 0) cs.secondaryContainer else cs.surfaceContainerHighest
      ) {
        Text(
          text = "${tr("History", "Verlauf")} ($historyCount)",
          fontSize = 11.sp,
          fontWeight = FontWeight.SemiBold,
          color = if (historyCount > 0) cs.onSecondaryContainer else cs.onSurfaceVariant,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
      }
    }
    if (showTemplateDiff) TemplateDefaultDiffBar(onSaveDefault = onSaveDefault, onReset = onResetDefault)
    DraftEntryFieldsEditor(
      draft = draft,
      onUpdate = onUpdate,
      markCompletedOnEdit = true,
      showDurationField = false,
      catalog = catalog,
      globalNormalRestSec = globalNormalRestSec
    )
  }
}

@Composable
internal fun NextSessionSignalRow(selected: ProgressionSignal, onSelect: (ProgressionSignal) -> Unit) {
  val cs = MaterialTheme.colorScheme
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Text(tr("Next Session Signal", "Signal für nächste Einheit"), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
    ProgressionSignalSelector(selected = selected, onSelect = onSelect)
  }
}

@Composable
internal fun DraftEntryFieldsEditor(
  draft: DraftEntryInput,
  onUpdate: (DraftEntryInput) -> Unit,
  markCompletedOnEdit: Boolean = true,
  showDurationField: Boolean = false,
  catalog: List<CatalogExercise> = emptyList(),
  globalNormalRestSec: Int = AppSettings.DEFAULT_NORMAL_REST_SEC
) {
  fun applyEdit(transform: (DraftEntryInput) -> DraftEntryInput) {
    val next = transform(draft)
    onUpdate(if (markCompletedOnEdit) next.copy(isCompleted = true) else next)
  }

  when (draft.kind) {
    BlockKind.SKILL_PREP, BlockKind.PLYO -> CompactField(
      label = if (markCompletedOnEdit) tr("Feel / Duration Note (optional)", "Gefühl / Dauer-Notiz (optional)") else tr("Feel / Duration Note", "Gefühl / Dauer-Notiz"),
      value = draft.difficultyNote,
      keyboardType = KeyboardType.Text,
      onValueChange = { v -> applyEdit { it.copy(difficultyNote = v) } },
      modifier = Modifier.fillMaxWidth()
    )
    BlockKind.STRENGTH -> {
      NextSessionSignalRow(draft.progressionSignal) { sig -> applyEdit { it.copy(progressionSignal = sig) } }
      StrengthTimerAdjustStrip(draft, globalNormalRestSec, onUpdate, markCompletedOnEdit)
      PerSetStrengthEditor(draft = draft, onUpdate = onUpdate, markCompletedOnEdit = markCompletedOnEdit)
      CompactField(
        label = tr("Difficulty / Setup Note", "Schwierigkeit / Setup-Notiz"),
        value = draft.difficultyNote,
        keyboardType = KeyboardType.Text,
        onValueChange = { v -> applyEdit { it.copy(difficultyNote = v) } },
        modifier = Modifier.fillMaxWidth()
      )
    }
    BlockKind.INTERVAL -> IntervalExpandedFields(draft, showDurationField, ::applyEdit)
    BlockKind.WOD -> WodDraftExpandedFields(draft, catalog, onUpdate, markCompletedOnEdit)
  }
}

@Composable
private fun IntervalExpandedFields(
  draft: DraftEntryInput,
  showDurationField: Boolean,
  applyEdit: ((DraftEntryInput) -> DraftEntryInput) -> Unit
) {
  NextSessionSignalRow(draft.progressionSignal) { sig -> applyEdit { it.copy(progressionSignal = sig) } }
  val (rounds, workSec, restSec) = parseIntervalDraftMetrics(draft)
  IntervalStepperStrip(rounds, workSec, restSec) { r, w, rest ->
    applyEdit { it.copy(intervalsText = r.toString(), workSecText = w.toString(), restSecText = rest.toString()) }
  }
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    CompactField(tr("Rounds", "Runden"), draft.intervalsText, KeyboardType.Number, { v -> applyEdit { it.copy(intervalsText = v) } }, Modifier.weight(0.8f))
    CompactField(tr("Work (s/m:ss)", "Arbeit (s/m:ss)"), draft.workSecText, KeyboardType.Text, { v -> applyEdit { it.copy(workSecText = v) } }, Modifier.weight(1f))
    CompactField(tr("Rest (s/m:ss)", "Pause (s/m:ss)"), draft.restSecText, KeyboardType.Text, { v -> applyEdit { it.copy(restSecText = v) } }, Modifier.weight(1f))
  }
  if (showDurationField) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      CompactField(tr("Avg Power (W)", "Ø Leistung (W)"), draft.avgPowerText, KeyboardType.Number, { v -> applyEdit { it.copy(avgPowerText = v) } }, Modifier.weight(1f))
      CompactField(tr("Total Mins", "Gesamt Min."), draft.durationMinText, KeyboardType.Decimal, { v -> applyEdit { it.copy(durationMinText = v) } }, Modifier.weight(1f))
    }
    CompactField(
      label = tr("Difficulty / Notes", "Schwierigkeit / Notizen"),
      value = draft.difficultyNote,
      keyboardType = KeyboardType.Text,
      onValueChange = { v -> applyEdit { it.copy(difficultyNote = v) } },
      modifier = Modifier.fillMaxWidth()
    )
  } else {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      CompactField(tr("Avg Power (W)", "Ø Leistung (W)"), draft.avgPowerText, KeyboardType.Number, { v -> applyEdit { it.copy(avgPowerText = v) } }, Modifier.weight(1f))
      CompactField(tr("Difficulty / Notes", "Schwierigkeit / Notizen"), draft.difficultyNote, KeyboardType.Text, { v -> applyEdit { it.copy(difficultyNote = v) } }, Modifier.weight(1.5f))
    }
  }
}

private fun buildInlineCompactSummary(draft: DraftEntryInput, prescription: String, latest: LoggedEntry?): String =
  when (draft.kind) {
    BlockKind.SKILL_PREP, BlockKind.PLYO -> draft.difficultyNote.ifBlank { prescription }
    BlockKind.STRENGTH -> {
      val setRepStr = when (draft.setMode) {
        SetMode.THREE_X_MAX -> {
          val reps = draft.repsText.trim()
          if (reps.isEmpty() || reps.equals("max", ignoreCase = true)) "3×Max" else "3×Max ($reps)"
        }
        SetMode.DENSE -> {
          val repsPart = draft.repsText.trim().let { if (it.isNotEmpty()) "×$it" else "" }
          "5D$repsPart".ifBlank { prescription }
        }
        SetMode.NORMAL -> {
          val repsPart = draft.repsText.trim().let { if (it.isNotEmpty()) "×$it" else "" }
          "${draft.setsText.trim()}$repsPart".ifBlank { prescription }
        }
      }
      val kgPart = draft.weightText.trim().let { if (it.isNotEmpty()) " @ ${it}kg" else "" }
      val noteHint = draft.difficultyNote.trim().ifBlank { latest?.difficultyNote.orEmpty() }
        .let { if (it.isNotEmpty() && kgPart.isEmpty()) " · $it" else "" }
      "$setRepStr$kgPart$noteHint".trim()
    }
    BlockKind.INTERVAL -> {
      val r = draft.intervalsText.trim()
      val w = draft.workSecText.trim().toIntOrNull()?.let(::formatSecondsShort) ?: draft.workSecText.trim()
      val rest = draft.restSecText.trim().toIntOrNull()?.let { if (it > 0) "/${formatSecondsShort(it)}" else "" }
        ?: draft.restSecText.trim().let { if (it.isNotEmpty() && it != "0") "/$it" else "" }
      val core = if (r.isNotEmpty() && w.isNotEmpty()) "${r}×$w$rest" else prescription
      val watts = draft.avgPowerText.trim().let { if (it.isNotEmpty()) " · ${it}W" else "" }
      "$core$watts".trim()
    }
    BlockKind.WOD -> {
      val roundsDone = draft.wodCompletedRoundsText.trim().toIntOrNull()
      val elapsedSec = parseMinutesToSeconds(draft.durationMinText)
      draft.wodConfig?.compactSummary(roundsDone, elapsedSec)?.ifBlank { prescription } ?: prescription
    }
  }

@Composable
fun TonalSignalBadge(signal: ProgressionSignal) {
  val cs = MaterialTheme.colorScheme
  val (bg, fg) = when (signal) {
    ProgressionSignal.PLUS -> cs.primaryContainer to cs.onPrimaryContainer
    ProgressionSignal.EQUAL -> cs.secondaryContainer to cs.onSecondaryContainer
    ProgressionSignal.MINUS -> cs.tertiaryContainer to cs.onTertiaryContainer
    ProgressionSignal.NONE -> return
  }
  Surface(shape = CircleShape, color = bg) {
    Text(
      text = signal.symbol(),
      fontSize = 12.sp,
      fontWeight = FontWeight.ExtraBold,
      color = fg,
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
    )
  }
}

@Composable
fun PrAmberPill(text: String, compact: Boolean = false) {
  Surface(shape = CircleShape, color = Color(0xFFF59E0B).copy(alpha = 0.22f)) {
    Text(
      text = text,
      fontSize = if (compact) 10.sp else 11.sp,
      fontWeight = if (compact) FontWeight.ExtraBold else FontWeight.Bold,
      color = Color(0xFFFCD34D),
      modifier = Modifier.padding(horizontal = if (compact) 7.dp else 9.dp, vertical = if (compact) 2.dp else 3.dp)
    )
  }
}

@Composable
fun ProgressionSignalSelector(selected: ProgressionSignal, onSelect: (ProgressionSignal) -> Unit) {
  val cs = MaterialTheme.colorScheme
  Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    listOf(
      Triple(ProgressionSignal.MINUS, "−", cs.tertiaryContainer to cs.onTertiaryContainer),
      Triple(ProgressionSignal.EQUAL, "=", cs.secondaryContainer to cs.onSecondaryContainer),
      Triple(ProgressionSignal.PLUS, "+", cs.primaryContainer to cs.onPrimaryContainer)
    ).forEach { (sig, sym, colors) ->
      val active = selected == sig
      Surface(onClick = { onSelect(sig) }, shape = CircleShape, color = if (active) colors.first else cs.surfaceContainerLowest) {
        Box(modifier = Modifier.size(width = 36.dp, height = 32.dp), contentAlignment = Alignment.Center) {
          Text(sym, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = if (active) colors.second else cs.onSurfaceVariant)
        }
      }
    }
  }
}

@Composable
fun CompactField(
  label: String,
  value: String,
  keyboardType: KeyboardType,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    label = { Text(label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    singleLine = true,
    shape = RoundedCornerShape(12.dp),
    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    modifier = modifier
  )
}

@Composable
fun PerSetStrengthEditor(
  draft: DraftEntryInput,
  onUpdate: (DraftEntryInput) -> Unit,
  markCompletedOnEdit: Boolean = true
) {
  val cs = MaterialTheme.colorScheme
  val setLogs = remember(draft.setLogs, draft.setsText, draft.repsText, draft.weightText, draft.setMode) {
    SetLogHelper.effectiveSetLogs(draft)
  }
  val modeTag = when (draft.setMode) {
    SetMode.DENSE -> "5D"
    SetMode.THREE_X_MAX -> "3×Max"
    SetMode.NORMAL -> "Normal"
  }

  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Text("${tr("Sets", "Sätze")} (${setLogs.size} · $modeTag)", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(
          onClick = { onUpdate(SetLogHelper.removeLastSet(draft, markCompleted = markCompletedOnEdit)) },
          enabled = setLogs.size > 1,
          contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
          modifier = Modifier.height(28.dp)
        ) { Text(tr("− Set", "− Satz"), fontSize = 11.sp) }
        FilledTonalButton(
          onClick = { onUpdate(SetLogHelper.addSet(draft, markCompleted = markCompletedOnEdit)) },
          enabled = setLogs.size < 12,
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
          modifier = Modifier.height(28.dp)
        ) { Text(tr("+ Set", "+ Satz"), fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
      }
    }
    setLogs.forEachIndexed { idx, setEntry ->
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Text("S${idx + 1}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = cs.onSurfaceVariant, modifier = Modifier.width(26.dp))
        CompactField(
          label = tr("Reps", "Wdh."),
          value = setEntry.reps,
          keyboardType = KeyboardType.Text,
          onValueChange = { onUpdate(SetLogHelper.updateSetReps(draft, idx, it, markCompleted = markCompletedOnEdit)) },
          modifier = Modifier.weight(1f)
        )
        CompactField(
          label = tr("Weight (kg)", "Gewicht (kg)"),
          value = setEntry.weightKg,
          keyboardType = KeyboardType.Decimal,
          onValueChange = { onUpdate(SetLogHelper.updateSetWeight(draft, idx, it, markCompleted = markCompletedOnEdit)) },
          modifier = Modifier.weight(1f)
        )
      }
    }
  }
}
