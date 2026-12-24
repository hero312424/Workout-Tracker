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
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.mutableIntStateOf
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
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.data.formatSecondsToMinutesText
import com.cyril.workouttracker.data.parseDurationToSeconds
import com.cyril.workouttracker.data.parseMinutesToSeconds
import com.cyril.workouttracker.i18n.AppLanguage
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.TimerEngine
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import com.cyril.workouttracker.ui.hr.HeartRateHeaderPill
import com.cyril.workouttracker.ui.train.CompactField
import com.cyril.workouttracker.ui.train.ProgressionSignalSelector
import com.cyril.workouttracker.ui.train.SessionRpeSlider
import com.cyril.workouttracker.ui.train.WodTimerTopBar
import java.util.UUID

internal enum class BuilderTab {
  EMOM, INTERVALS, FOR_TIME, AMRAP, COMBINED;

  fun chipLabel(lang: AppLanguage): String = when (this) {
    INTERVALS -> lang.pick("INTERVALS", "INTERVALLE")
    COMBINED -> lang.pick("COMBINED", "MIX")
    else -> name.replace('_', ' ')
  }
}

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
      TimerStageType.FOR_TIME -> base.copy(tab = BuilderTab.FOR_TIME, forTimeCapMin = formatSecondsToMinutesText(st.durationSec))
      TimerStageType.AMRAP -> base.copy(tab = BuilderTab.AMRAP, amrapMin = formatSecondsToMinutesText(st.durationSec))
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

  fun applyTabataDefaults(): TimerBuilderState = copy(
    tab = BuilderTab.INTERVALS,
    intRounds = "8",
    intWork = "20",
    intRest = "10"
  )

  fun addStage(stage: TimerStageConfig): TimerBuilderState =
    if (combinedStages.size >= MAX_COMBINED_STAGES) this else copy(combinedStages = combinedStages + stage)

  fun addTabataStage(): TimerBuilderState = addStage(
    TimerStageConfig(
      id = UUID.randomUUID().toString().take(5),
      label = "Tabata",
      type = TimerStageType.INTERVAL,
      rounds = 8,
      workSec = 20,
      restSec = 10
    )
  )

  fun moveStage(index: Int, delta: Int): TimerBuilderState {
    if (delta == 0 || index !in combinedStages.indices) return this
    val target = (index + delta).coerceIn(0, combinedStages.lastIndex)
    if (target == index) return this
    val next = combinedStages.toMutableList()
    next.add(target, next.removeAt(index))
    return copy(combinedStages = next)
  }

  fun duplicateStage(index: Int): TimerBuilderState {
    if (index !in combinedStages.indices || combinedStages.size >= MAX_COMBINED_STAGES) return this
    val copyStage = combinedStages[index].copy(id = UUID.randomUUID().toString().take(5))
    val next = combinedStages.toMutableList().apply { add(index + 1, copyStage) }
    return copy(combinedStages = next)
  }

  fun totalCombinedDurationSec(): Int =
    combinedStages.sumOf { (TimerEngine.stagePlannedDurationMs(it) / 1000L).toInt() }

  companion object {
    const val MAX_COMBINED_STAGES = 12
  }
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
          Text(tr("Parallel WOD Timer", "Paralleler WOD-Timer"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
          Text(tr("Ducks Spotify volume briefly for cues without pausing music", "Senkt Musik kurz für Signaltöne ab, ohne sie zu pausieren"), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        HeartRateHeaderPill()
      }
    }
    item {
      val lang = LocalAppLanguage.current
      Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BuilderTab.entries.forEach { tab ->
          FilterChip(
            selected = builder.tab == tab,
            onClick = { builder = builder.copy(tab = tab) },
            label = { Text(tab.chipLabel(lang), fontSize = 12.sp) },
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
      Text(tr("Saved Presets", "Gespeicherte Presets"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
          CompactField(tr("Rounds / Mins", "Runden / Min."), builder.emomRounds, KeyboardType.Number, { onChange(builder.copy(emomRounds = it)) }, Modifier.weight(1f))
          CompactField(tr("Every (s or m:ss)", "Alle (s / m:ss)"), builder.emomSec, KeyboardType.Text, { onChange(builder.copy(emomSec = it)) }, Modifier.weight(1f))
        }
        BuilderTab.INTERVALS -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          FilterChip(
            selected = builder.intRounds == "8" && builder.intWork == "20" && builder.intRest == "10",
            onClick = { onChange(builder.applyTabataDefaults()) },
            label = { Text("Tabata (20/10 × 8)", fontSize = 12.sp) },
            shape = CircleShape
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactField(tr("Intervals", "Intervalle"), builder.intRounds, KeyboardType.Number, { onChange(builder.copy(intRounds = it)) }, Modifier.weight(0.8f))
            CompactField(tr("Work (s/m:ss)", "Arbeit (s/m:ss)"), builder.intWork, KeyboardType.Text, { onChange(builder.copy(intWork = it)) }, Modifier.weight(1f))
            CompactField(tr("Rest (s/m:ss)", "Pause (s/m:ss)"), builder.intRest, KeyboardType.Text, { onChange(builder.copy(intRest = it)) }, Modifier.weight(1f))
          }
        }
        BuilderTab.FOR_TIME -> CompactField(tr("Time Cap (minutes, 0 = uncapped)", "Zeitlimit (Min., 0 = ohne)"), builder.forTimeCapMin, KeyboardType.Decimal, { onChange(builder.copy(forTimeCapMin = it)) }, Modifier.fillMaxWidth())
        BuilderTab.AMRAP -> CompactField(tr("AMRAP Duration (minutes)", "AMRAP-Dauer (Minuten)"), builder.amrapMin, KeyboardType.Decimal, { onChange(builder.copy(amrapMin = it)) }, Modifier.fillMaxWidth())
        BuilderTab.COMBINED -> CombinedStagesSection(
          builder = builder,
          onChange = onChange
        )
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactField(tr("Prep (s)", "Vorb. (s)"), builder.prepSec, KeyboardType.Number, { onChange(builder.copy(prepSec = it)) }, Modifier.weight(0.7f))
        CompactField(tr("Preset Name (optional)", "Preset-Name (optional)"), builder.presetName, KeyboardType.Text, { onChange(builder.copy(presetName = it)) }, Modifier.weight(1.6f))
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onStart, modifier = Modifier.weight(1.3f), shape = CircleShape) {
          Text(tr("▶ Start Timer", "▶ Timer starten"), fontWeight = FontWeight.Bold)
        }
        FilledTonalButton(
          onClick = if (hasValidSelection) onUpdate else onSaveAsNew,
          modifier = Modifier.weight(1f),
          shape = CircleShape
        ) {
          Text(if (hasValidSelection) tr("Update", "Aktualisieren") else tr("Save Preset", "Speichern"))
        }
      }
      if (hasValidSelection) {
        OutlinedButton(onClick = onSaveAsNew, modifier = Modifier.fillMaxWidth(), shape = CircleShape) {
          Text(tr("Save as New", "Als neu speichern"))
        }
      }
    }
  }
}

@Composable
private fun CombinedStagesSection(
  builder: TimerBuilderState,
  onChange: (TimerBuilderState) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val stages = builder.combinedStages
  val canAdd = stages.size < TimerBuilderState.MAX_COMBINED_STAGES
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
    Text("${tr("Chain stages", "Abschnitte")} (${stages.size}/${TimerBuilderState.MAX_COMBINED_STAGES})", style = MaterialTheme.typography.labelMedium, color = cs.primary)
    Text("${tr("Total", "Gesamt")} ${formatSecondsShort(builder.totalCombinedDurationSec())}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
  }
  stages.forEachIndexed { idx, st ->
    CombinedStageEditorRow(
      selectedPresetId = builder.selectedPresetId,
      index = idx,
      stage = st,
      canMoveUp = idx > 0,
      canMoveDown = idx < stages.lastIndex,
      canDuplicate = canAdd,
      canRemove = stages.size > 1,
      onUpdate = { updated -> onChange(builder.copy(combinedStages = stages.toMutableList().also { it[idx] = updated })) },
      onMoveUp = { onChange(builder.moveStage(idx, -1)) },
      onMoveDown = { onChange(builder.moveStage(idx, 1)) },
      onDuplicate = { onChange(builder.duplicateStage(idx)) },
      onRemove = { if (stages.size > 1) onChange(builder.copy(combinedStages = stages.filterIndexed { i, _ -> i != idx })) }
    )
  }
  val addActions: List<Pair<String, () -> TimerBuilderState>> = listOf(
    "+ EMOM" to { builder.addStage(TimerStageConfig(UUID.randomUUID().toString().take(5), "EMOM", TimerStageType.EMOM, rounds = 5, intervalSec = 60)) },
    "+ Tabata" to { builder.addTabataStage() },
    tr("+ Rest", "+ Pause") to { builder.addStage(TimerStageConfig(UUID.randomUUID().toString().take(5), "Transition Rest", TimerStageType.TRANSITION_REST, durationSec = 60)) },
    "+ AMRAP" to { builder.addStage(TimerStageConfig(UUID.randomUUID().toString().take(5), "AMRAP", TimerStageType.AMRAP, durationSec = 480)) },
    "+ For Time" to { builder.addStage(TimerStageConfig(UUID.randomUUID().toString().take(5), "For Time", TimerStageType.FOR_TIME, durationSec = 600)) },
    tr("+ Intervals", "+ Intervalle") to { builder.addStage(TimerStageConfig(UUID.randomUUID().toString().take(5), "Intervals", TimerStageType.INTERVAL, rounds = 6, workSec = 40, restSec = 20)) }
  )
  Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    addActions.forEach { (label, action) ->
      OutlinedButton(onClick = { onChange(action()) }, enabled = canAdd, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), shape = CircleShape) {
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
  canMoveUp: Boolean,
  canMoveDown: Boolean,
  canDuplicate: Boolean,
  canRemove: Boolean,
  onUpdate: (TimerStageConfig) -> Unit,
  onMoveUp: () -> Unit,
  onMoveDown: () -> Unit,
  onDuplicate: () -> Unit,
  onRemove: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("${index + 1}. ${stage.label.ifBlank { stage.type.name }}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cs.primary, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
          TextButton(onClick = onMoveUp, enabled = canMoveUp, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp), modifier = Modifier.height(24.dp)) {
            Text("↑", fontSize = 12.sp)
          }
          TextButton(onClick = onMoveDown, enabled = canMoveDown, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp), modifier = Modifier.height(24.dp)) {
            Text("↓", fontSize = 12.sp)
          }
          TextButton(onClick = onDuplicate, enabled = canDuplicate, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp), modifier = Modifier.height(24.dp)) {
            Text(tr("Copy", "Kop."), fontSize = 11.sp)
          }
          TextButton(onClick = onRemove, enabled = canRemove, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp), modifier = Modifier.height(24.dp)) {
            Text("✕", fontSize = 11.sp, color = if (canRemove) cs.error else cs.onSurfaceVariant)
          }
        }
      }
      when (stage.type) {
        TimerStageType.EMOM -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          NumericIntField(tr("Rounds", "Runden"), selectedPresetId, stage.id, stage.rounds, 1, Modifier.weight(1f)) { nr ->
            onUpdate(stage.copy(rounds = nr, label = "EMOM ${nr}×${stage.intervalSec}s"))
          }
          NumericIntField(tr("Every (s)", "Alle (s)"), selectedPresetId, stage.id, stage.intervalSec, 1, Modifier.weight(1f)) { ns ->
            onUpdate(stage.copy(intervalSec = ns, label = "EMOM ${stage.rounds}×${ns}s"))
          }
        }
        TimerStageType.INTERVAL -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          NumericIntField(tr("Rounds", "Runden"), selectedPresetId, stage.id, stage.rounds, 1, Modifier.weight(0.8f)) { nr ->
            onUpdate(stage.copy(rounds = nr, label = "Int ${nr}×${stage.workSec}/${stage.restSec}s"))
          }
          NumericIntField(tr("Work (s)", "Arbeit (s)"), selectedPresetId, stage.id, stage.workSec, 1, Modifier.weight(1f)) { nw ->
            onUpdate(stage.copy(workSec = nw, label = "Int ${stage.rounds}×${nw}/${stage.restSec}s"))
          }
          NumericIntField(tr("Rest (s)", "Pause (s)"), selectedPresetId, stage.id, stage.restSec, 0, Modifier.weight(1f)) { nrest ->
            onUpdate(stage.copy(restSec = nrest, label = "Int ${stage.rounds}×${stage.workSec}/${nrest}s"))
          }
        }
        TimerStageType.FOR_TIME, TimerStageType.AMRAP, TimerStageType.TRANSITION_REST -> NumericIntField(
          label = if (stage.type == TimerStageType.TRANSITION_REST) tr("Rest (seconds)", "Pause (Sekunden)") else tr("Cap / Duration (seconds)", "Limit / Dauer (Sekunden)"),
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
  onSave: (String, DraftEntryInput, Int?) -> Unit,
  onCancel: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var title by remember { mutableStateOf(initialTitle) }
  var draft by remember { mutableStateOf(initialDraft) }
  var sessionRpe by remember { mutableIntStateOf(WorkoutSession.DEFAULT_RPE) }

  Column(
    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    Text(tr("Log Timer Session", "Timer-Einheit speichern"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    OutlinedTextField(
      value = title,
      onValueChange = { title = it; draft = draft.copy(exerciseName = it) },
      label = { Text(tr("Session / Modality Name", "Einheit / Übungsname")) },
      singleLine = true,
      shape = RoundedCornerShape(12.dp),
      modifier = Modifier.fillMaxWidth()
    )
    if (draft.kind == BlockKind.WOD) {
      draft.wodConfig?.compactSummary()?.takeIf { it.isNotBlank() }?.let { summary ->
        Text(summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactField(tr("Rounds Done", "Runden erledigt"), draft.wodCompletedRoundsText, KeyboardType.Number, { draft = draft.copy(wodCompletedRoundsText = it) }, Modifier.weight(1f))
        CompactField(tr("Total Mins", "Gesamt Min."), draft.durationMinText, KeyboardType.Decimal, { draft = draft.copy(durationMinText = it) }, Modifier.weight(1f))
      }
    } else {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactField(tr("Intervals", "Intervalle"), draft.intervalsText, KeyboardType.Number, { draft = draft.copy(intervalsText = it) }, Modifier.weight(0.8f))
        CompactField(tr("Work (s)", "Arbeit (s)"), draft.workSecText, KeyboardType.Text, { draft = draft.copy(workSecText = it) }, Modifier.weight(1f))
        CompactField(tr("Rest (s)", "Pause (s)"), draft.restSecText, KeyboardType.Text, { draft = draft.copy(restSecText = it) }, Modifier.weight(1f))
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactField(tr("Avg Power (W)", "Ø Leistung (W)"), draft.avgPowerText, KeyboardType.Number, { draft = draft.copy(avgPowerText = it) }, Modifier.weight(1f))
        CompactField(tr("Total Mins", "Gesamt Min."), draft.durationMinText, KeyboardType.Decimal, { draft = draft.copy(durationMinText = it) }, Modifier.weight(1f))
      }
    }
    CompactField(tr("Difficulty / Splits / Feel", "Schwierigkeit / Splits / Gefühl"), draft.difficultyNote, KeyboardType.Text, { draft = draft.copy(difficultyNote = it) }, Modifier.fillMaxWidth())
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
      Text(tr("Next Session Signal:", "Signal nächste Einheit:"), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
      ProgressionSignalSelector(selected = draft.progressionSignal, onSelect = { draft = draft.copy(progressionSignal = it) })
    }
    if (!isLinkedToTrain) SessionRpeSlider(rpe = sessionRpe, onRpeChange = { sessionRpe = it })
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
      TextButton(onClick = onCancel) { Text(tr("Cancel", "Abbrechen")) }
      Button(onClick = { onSave(title, draft, if (isLinkedToTrain) null else sessionRpe) }, shape = CircleShape) {
        Text(if (isLinkedToTrain) tr("Apply to Workout", "Ins Workout übernehmen") else tr("Save Log", "Speichern"), fontWeight = FontWeight.Bold)
      }
    }
    Spacer(modifier = Modifier.height(16.dp))
  }
}
