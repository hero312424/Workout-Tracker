package com.cyril.workouttracker.ui.timer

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.AppViewModel
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.data.parseDurationToSeconds
import com.cyril.workouttracker.data.parseMinutesToSeconds
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import com.cyril.workouttracker.ui.hr.HeartRateHeaderPill
import com.cyril.workouttracker.ui.train.CompactField
import com.cyril.workouttracker.ui.train.ProgressionSignalSelector
import com.cyril.workouttracker.ui.train.WodTimerTopBar
import java.util.Locale
import java.util.UUID

internal enum class BuilderTab { EMOM, INTERVALS, FOR_TIME, AMRAP, COMBINED }

internal data class TimerBuilderState(
  val selectedPresetId: String? = null,
  val tab: BuilderTab = BuilderTab.INTERVALS,
  val prepSec: String = "10",
  val presetName: String = "",
  val emomRounds: String = "5",
  val emomSec: String = "60",
  val intRounds: String = "8",
  val intWork: String = "30",
  val intRest: String = "90",
  val forTimeCapMin: String = "12",
  val amrapMin: String = "10",
  val combinedStages: List<TimerStageConfig> = listOf(
    TimerStageConfig("c1", "Part 1: EMOM", TimerStageType.EMOM, rounds = 5, intervalSec = 60),
    TimerStageConfig("c2", "Rest", TimerStageType.TRANSITION_REST, durationSec = 60),
    TimerStageConfig("c3", "Part 2: Intervals", TimerStageType.INTERVAL, rounds = 6, workSec = 40, restSec = 20),
    TimerStageConfig("c4", "Rest", TimerStageType.TRANSITION_REST, durationSec = 60),
    TimerStageConfig("c5", "Part 3: For Time", TimerStageType.FOR_TIME, durationSec = 600)
  )
) {
  fun loadPreset(preset: TimerPreset): TimerBuilderState {
    val base = copy(selectedPresetId = preset.id, prepSec = preset.prepCountdownSec.toString(), presetName = preset.name)
    val st = preset.stages.singleOrNull()?.takeIf { it.type != TimerStageType.TRANSITION_REST }
      ?: return if (preset.stages.isNotEmpty()) base.copy(tab = BuilderTab.COMBINED, combinedStages = preset.stages) else base
    return when (st.type) {
      TimerStageType.EMOM -> base.copy(tab = BuilderTab.EMOM, emomRounds = st.rounds.toString(), emomSec = st.intervalSec.toString())
      TimerStageType.INTERVAL -> base.copy(tab = BuilderTab.INTERVALS, intRounds = st.rounds.toString(), intWork = st.workSec.toString(), intRest = st.restSec.toString())
      TimerStageType.FOR_TIME -> base.copy(tab = BuilderTab.FOR_TIME, forTimeCapMin = formatMinutes(st.durationSec))
      TimerStageType.AMRAP -> base.copy(tab = BuilderTab.AMRAP, amrapMin = formatMinutes(st.durationSec))
      TimerStageType.TRANSITION_REST -> base.copy(tab = BuilderTab.COMBINED, combinedStages = preset.stages)
    }
  }

  fun toPreset(
    preserveSelectedId: Boolean = false,
    existingPresetIds: Set<String> = emptySet(),
    nowEpochMs: Long = System.currentTimeMillis()
  ): TimerPreset {
    val prep = prepSec.toIntOrNull()?.coerceIn(0, 60) ?: 10
    val stages = when (tab) {
      BuilderTab.EMOM -> {
        val r = emomRounds.toIntOrNull()?.coerceAtLeast(1) ?: 5
        val s = parseDurationToSeconds(emomSec)?.coerceAtLeast(5) ?: 60
        listOf(TimerStageConfig("s1", "EMOM $r × ${formatSecondsShort(s)}", TimerStageType.EMOM, rounds = r, intervalSec = s))
      }
      BuilderTab.INTERVALS -> {
        val r = intRounds.toIntOrNull()?.coerceAtLeast(1) ?: 8
        val w = parseDurationToSeconds(intWork)?.coerceAtLeast(5) ?: 30
        val rest = parseDurationToSeconds(intRest)?.coerceAtLeast(0) ?: 90
        listOf(TimerStageConfig("s1", "Intervals $r × ${formatSecondsShort(w)}/${formatSecondsShort(rest)}", TimerStageType.INTERVAL, rounds = r, workSec = w, restSec = rest))
      }
      BuilderTab.FOR_TIME -> {
        val capSec = (parseMinutesToSeconds(forTimeCapMin) ?: (12 * 60)).coerceAtLeast(0)
        listOf(TimerStageConfig("s1", if (capSec > 0) "For Time (${formatSecondsShort(capSec)} cap)" else "For Time", TimerStageType.FOR_TIME, durationSec = capSec))
      }
      BuilderTab.AMRAP -> {
        val sec = (parseMinutesToSeconds(amrapMin) ?: (10 * 60)).coerceAtLeast(30)
        listOf(TimerStageConfig("s1", "AMRAP ${formatSecondsShort(sec)}", TimerStageType.AMRAP, durationSec = sec))
      }
      BuilderTab.COMBINED -> combinedStages
    }
    val name = presetName.trim().ifEmpty {
      if (tab == BuilderTab.COMBINED) "Combined (${stages.size} parts)" else stages.firstOrNull()?.label ?: "Timer"
    }
    val id = if (
      preserveSelectedId &&
      !selectedPresetId.isNullOrBlank() &&
      (existingPresetIds.isEmpty() || selectedPresetId in existingPresetIds)
    ) selectedPresetId else "preset_${UUID.randomUUID().toString().take(8)}"
    return TimerPreset(id = id, name = name, prepCountdownSec = prep, stages = stages, updatedAtEpochMs = nowEpochMs)
  }

  private fun formatMinutes(sec: Int): String =
    if (sec % 60 == 0) (sec / 60).toString()
    else String.format(Locale.US, "%.1f", sec / 60.0).trimEnd('0').trimEnd('.')
}

@Composable
fun TimerScreen(viewModel: AppViewModel) {
  val context = LocalContext.current
  val appState by viewModel.appState.collectAsState()
  val activeTimer by viewModel.activeTimerState.collectAsState()

  Column(modifier = Modifier.fillMaxSize()) {
    when (val timer = activeTimer) {
      is ActiveTimerUiState.Wod -> if (!timer.isFullScreenOpen) {
        WodTimerTopBar(
          presetName = timer.preset.name,
          snapshot = timer.snapshot,
          onExpandFullScreen = { WorkoutTimerCoordinator.expandFullScreenTimer() },
          onTogglePause = { WorkoutTimerCoordinator.togglePauseWod(context) },
          onDismiss = { WorkoutTimerCoordinator.stopAndClearWod(context) }
        )
      }
      ActiveTimerUiState.Idle,
      is ActiveTimerUiState.Dense,
      is ActiveTimerUiState.Failure,
      is ActiveTimerUiState.NormalRest -> Unit
    }
    TimerSetupAndPresetsView(
      presets = appState.timerPresets,
      onStartPreset = { preset -> WorkoutTimerCoordinator.startWodPreset(context, preset, isStandalone = true) },
      onSavePreset = viewModel::saveTimerPreset,
      onDeletePreset = viewModel::deleteTimerPreset,
      modifier = Modifier.weight(1f)
    )
  }
}

@Composable
private fun TimerSetupAndPresetsView(
  presets: List<TimerPreset>,
  onStartPreset: (TimerPreset) -> Unit,
  onSavePreset: (TimerPreset) -> Unit,
  onDeletePreset: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  val cs = MaterialTheme.colorScheme
  var builder by remember { mutableStateOf(TimerBuilderState()) }
  val presetIds = remember(presets) { presets.map { it.id }.toSet() }
  val hasValidSelection = !builder.selectedPresetId.isNullOrBlank() && builder.selectedPresetId in presetIds

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text("Parallel WOD Timer", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
          Text("Ducks Spotify volume briefly for cues without pausing music", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        HeartRateHeaderPill()
      }
    }
    item {
      Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BuilderTab.entries.forEach { tab ->
          FilterChip(
            selected = builder.tab == tab,
            onClick = { builder = builder.copy(tab = tab) },
            label = { Text(tab.name.replace('_', ' '), fontSize = 12.sp) },
            shape = CircleShape
          )
        }
      }
    }
    item {
      TimerBuilderCard(
        builder = builder,
        hasValidSelection = hasValidSelection,
        onChange = { builder = it },
        onStart = { onStartPreset(builder.toPreset(preserveSelectedId = hasValidSelection, existingPresetIds = presetIds)) },
        onUpdate = {
          onSavePreset(builder.toPreset(preserveSelectedId = hasValidSelection, existingPresetIds = presetIds))
          builder = builder.copy(presetName = "", selectedPresetId = null)
        },
        onSaveAsNew = {
          onSavePreset(builder.toPreset(preserveSelectedId = false))
          builder = builder.copy(presetName = "", selectedPresetId = null)
        }
      )
    }
    item {
      Text("Saved Presets", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
    items(presets, key = { it.id }) { preset ->
      SavedPresetCard(
        preset = preset,
        isSelected = builder.selectedPresetId == preset.id,
        onSelect = {
          builder = if (builder.selectedPresetId == preset.id) builder.copy(selectedPresetId = null) else builder.loadPreset(preset)
        },
        onStart = { onStartPreset(preset) },
        onDelete = {
          if (builder.selectedPresetId == preset.id) builder = builder.copy(selectedPresetId = null)
          onDeletePreset(preset.id)
        }
      )
    }
  }
}

@Composable
private fun TimerBuilderCard(
  builder: TimerBuilderState,
  hasValidSelection: Boolean,
  onChange: (TimerBuilderState) -> Unit,
  onStart: () -> Unit,
  onUpdate: () -> Unit,
  onSaveAsNew: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      when (builder.tab) {
        BuilderTab.EMOM -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          CompactField("Rounds / Mins", builder.emomRounds, KeyboardType.Number, { onChange(builder.copy(emomRounds = it)) }, Modifier.weight(1f))
          CompactField("Every (s or m:ss)", builder.emomSec, KeyboardType.Text, { onChange(builder.copy(emomSec = it)) }, Modifier.weight(1f))
        }
        BuilderTab.INTERVALS -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          CompactField("Intervals", builder.intRounds, KeyboardType.Number, { onChange(builder.copy(intRounds = it)) }, Modifier.weight(0.8f))
          CompactField("Work (s/m:ss)", builder.intWork, KeyboardType.Text, { onChange(builder.copy(intWork = it)) }, Modifier.weight(1f))
          CompactField("Rest (s/m:ss)", builder.intRest, KeyboardType.Text, { onChange(builder.copy(intRest = it)) }, Modifier.weight(1f))
        }
        BuilderTab.FOR_TIME -> CompactField("Time Cap (minutes, 0 = uncapped)", builder.forTimeCapMin, KeyboardType.Decimal, { onChange(builder.copy(forTimeCapMin = it)) }, Modifier.fillMaxWidth())
        BuilderTab.AMRAP -> CompactField("AMRAP Duration (minutes)", builder.amrapMin, KeyboardType.Decimal, { onChange(builder.copy(amrapMin = it)) }, Modifier.fillMaxWidth())
        BuilderTab.COMBINED -> CombinedStagesSection(
          selectedPresetId = builder.selectedPresetId,
          stages = builder.combinedStages,
          onStagesChange = { onChange(builder.copy(combinedStages = it)) }
        )
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactField("Prep (s)", builder.prepSec, KeyboardType.Number, { onChange(builder.copy(prepSec = it)) }, Modifier.weight(0.7f))
        CompactField("Preset Name (optional)", builder.presetName, KeyboardType.Text, { onChange(builder.copy(presetName = it)) }, Modifier.weight(1.6f))
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onStart, modifier = Modifier.weight(1.3f), shape = CircleShape) {
          Text("▶ Start Timer", fontWeight = FontWeight.Bold)
        }
        FilledTonalButton(
          onClick = if (hasValidSelection) onUpdate else onSaveAsNew,
          modifier = Modifier.weight(1f),
          shape = CircleShape
        ) {
          Text(if (hasValidSelection) "Update" else "Save Preset")
        }
      }
      if (hasValidSelection) {
        OutlinedButton(onClick = onSaveAsNew, modifier = Modifier.fillMaxWidth(), shape = CircleShape) {
          Text("Save as New")
        }
      }
    }
  }
}

@Composable
private fun CombinedStagesSection(
  selectedPresetId: String?,
  stages: List<TimerStageConfig>,
  onStagesChange: (List<TimerStageConfig>) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Text("Chain EMOM → Intervals → For Time:", style = MaterialTheme.typography.labelMedium, color = cs.primary)
  stages.forEachIndexed { idx, st ->
    CombinedStageEditorRow(
      selectedPresetId = selectedPresetId,
      index = idx,
      stage = st,
      onUpdate = { updated -> onStagesChange(stages.toMutableList().also { it[idx] = updated }) },
      onRemove = { if (stages.size > 1) onStagesChange(stages.filterIndexed { i, _ -> i != idx }) }
    )
  }
  val addButtons = listOf(
    "+ EMOM" to { TimerStageConfig(UUID.randomUUID().toString().take(5), "EMOM", TimerStageType.EMOM, rounds = 5, intervalSec = 60) },
    "+ Intervals" to { TimerStageConfig(UUID.randomUUID().toString().take(5), "Intervals", TimerStageType.INTERVAL, rounds = 6, workSec = 40, restSec = 20) },
    "+ For Time" to { TimerStageConfig(UUID.randomUUID().toString().take(5), "For Time", TimerStageType.FOR_TIME, durationSec = 600) },
    "+ Rest" to { TimerStageConfig(UUID.randomUUID().toString().take(5), "Transition Rest", TimerStageType.TRANSITION_REST, durationSec = 60) }
  )
  Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    addButtons.forEach { (label, factory) ->
      OutlinedButton(onClick = { onStagesChange(stages + factory()) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), shape = CircleShape) {
        Text(label, fontSize = 12.sp)
      }
    }
  }
}

@Composable
private fun SavedPresetCard(
  preset: TimerPreset,
  isSelected: Boolean,
  onSelect: () -> Unit,
  onStart: () -> Unit,
  onDelete: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(
    color = if (isSelected) cs.secondaryContainer else cs.surfaceContainerLow,
    shape = RoundedCornerShape(16.dp),
    modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect)
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(preset.name, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(preset.stages.joinToString(" → ") { it.label }, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(onClick = onStart, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp), modifier = Modifier.height(32.dp), shape = CircleShape) {
          Text("▶ Start", fontSize = 12.sp)
        }
        TextButton(onClick = onDelete) { Text("✕", color = cs.onSurfaceVariant) }
      }
    }
  }
}

@Composable
private fun CombinedStageEditorRow(
  selectedPresetId: String?,
  index: Int,
  stage: TimerStageConfig,
  onUpdate: (TimerStageConfig) -> Unit,
  onRemove: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("${index + 1}. ${stage.type.name}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.primary)
        TextButton(onClick = onRemove, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(24.dp)) {
          Text("Remove", fontSize = 11.sp, color = cs.error)
        }
      }
      when (stage.type) {
        TimerStageType.EMOM -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          NumericIntField("Rounds", selectedPresetId, stage.id, stage.rounds, 1, Modifier.weight(1f)) { nr ->
            onUpdate(stage.copy(rounds = nr, label = "EMOM ${nr}×${stage.intervalSec}s"))
          }
          NumericIntField("Every (s)", selectedPresetId, stage.id, stage.intervalSec, 1, Modifier.weight(1f)) { ns ->
            onUpdate(stage.copy(intervalSec = ns, label = "EMOM ${stage.rounds}×${ns}s"))
          }
        }
        TimerStageType.INTERVAL -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          NumericIntField("Rounds", selectedPresetId, stage.id, stage.rounds, 1, Modifier.weight(0.8f)) { nr ->
            onUpdate(stage.copy(rounds = nr, label = "Int ${nr}×${stage.workSec}/${stage.restSec}s"))
          }
          NumericIntField("Work (s)", selectedPresetId, stage.id, stage.workSec, 1, Modifier.weight(1f)) { nw ->
            onUpdate(stage.copy(workSec = nw, label = "Int ${stage.rounds}×${nw}/${stage.restSec}s"))
          }
          NumericIntField("Rest (s)", selectedPresetId, stage.id, stage.restSec, 0, Modifier.weight(1f)) { nrest ->
            onUpdate(stage.copy(restSec = nrest, label = "Int ${stage.rounds}×${stage.workSec}/${nrest}s"))
          }
        }
        TimerStageType.FOR_TIME, TimerStageType.AMRAP, TimerStageType.TRANSITION_REST -> NumericIntField(
          label = if (stage.type == TimerStageType.TRANSITION_REST) "Rest (seconds)" else "Cap / Duration (seconds)",
          presetKey = selectedPresetId,
          stageKey = stage.id,
          initial = stage.durationSec,
          minValue = 1,
          modifier = Modifier.fillMaxWidth()
        ) { nd -> onUpdate(stage.copy(durationSec = nd)) }
      }
    }
  }
}

@Composable
private fun NumericIntField(
  label: String,
  presetKey: String?,
  stageKey: String,
  initial: Int,
  minValue: Int,
  modifier: Modifier,
  onValidInt: (Int) -> Unit
) {
  var text by remember(presetKey, stageKey, label) { mutableStateOf(initial.toString()) }
  CompactField(
    label = label,
    value = text,
    keyboardType = KeyboardType.Number,
    onValueChange = { next ->
      text = next
      next.toIntOrNull()?.coerceAtLeast(minValue)?.let(onValidInt)
    },
    modifier = modifier
  )
}

@Composable
internal fun LogTimerSessionSheetContent(
  initialTitle: String,
  initialDraft: DraftEntryInput,
  isLinkedToTrain: Boolean,
  onSave: (String, DraftEntryInput) -> Unit,
  onCancel: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var title by remember { mutableStateOf(initialTitle) }
  var draft by remember { mutableStateOf(initialDraft) }

  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text("Log Timer Session", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    OutlinedTextField(
      value = title,
      onValueChange = { title = it; draft = draft.copy(exerciseName = it) },
      label = { Text("Session / Modality Name") },
      singleLine = true,
      shape = RoundedCornerShape(12.dp),
      modifier = Modifier.fillMaxWidth()
    )
    if (draft.kind == BlockKind.WOD) {
      draft.wodConfig?.compactSummary()?.takeIf { it.isNotBlank() }?.let { summary ->
        Text(summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactField("Rounds Done", draft.wodCompletedRoundsText, KeyboardType.Number, { draft = draft.copy(wodCompletedRoundsText = it) }, Modifier.weight(1f))
        CompactField("Total Mins", draft.durationMinText, KeyboardType.Decimal, { draft = draft.copy(durationMinText = it) }, Modifier.weight(1f))
      }
    } else {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactField("Intervals", draft.intervalsText, KeyboardType.Number, { draft = draft.copy(intervalsText = it) }, Modifier.weight(0.8f))
        CompactField("Work (s)", draft.workSecText, KeyboardType.Text, { draft = draft.copy(workSecText = it) }, Modifier.weight(1f))
        CompactField("Rest (s)", draft.restSecText, KeyboardType.Text, { draft = draft.copy(restSecText = it) }, Modifier.weight(1f))
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactField("Avg Power (W)", draft.avgPowerText, KeyboardType.Number, { draft = draft.copy(avgPowerText = it) }, Modifier.weight(1f))
        CompactField("Total Mins", draft.durationMinText, KeyboardType.Decimal, { draft = draft.copy(durationMinText = it) }, Modifier.weight(1f))
      }
    }
    CompactField("Difficulty / Splits / Feel", draft.difficultyNote, KeyboardType.Text, { draft = draft.copy(difficultyNote = it) }, Modifier.fillMaxWidth())
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
      Text("Next Session Signal:", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
      ProgressionSignalSelector(selected = draft.progressionSignal, onSelect = { draft = draft.copy(progressionSignal = it) })
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
      TextButton(onClick = onCancel) { Text("Cancel") }
      Button(onClick = { onSave(title, draft) }, shape = CircleShape) {
        Text(if (isLinkedToTrain) "Apply to Workout" else "Save Log", fontWeight = FontWeight.Bold)
      }
    }
    Spacer(modifier = Modifier.height(16.dp))
  }
}
