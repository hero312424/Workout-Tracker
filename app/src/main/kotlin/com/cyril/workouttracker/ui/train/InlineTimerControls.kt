package com.cyril.workouttracker.ui.train

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CatalogExercise
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.data.parseDurationToSeconds
import com.cyril.workouttracker.i18n.AppLanguage
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.LiveTimerAdjuster

internal fun quickActionPillLabel(
  draft: DraftEntryInput,
  globalNormalRestSec: Int,
  lang: AppLanguage
): String? = when {
  draft.kind == BlockKind.STRENGTH && draft.setMode == SetMode.DENSE -> {
    val rounds = LiveTimerAdjuster.effectiveDenseRounds(draft)
    val interval = LiveTimerAdjuster.effectiveDenseIntervalSec(draft)
    if (rounds == 5 && interval == 60) "▶ 5D" else "▶ ${rounds}×${formatSecondsShort(interval)}"
  }
  draft.kind == BlockKind.STRENGTH && draft.setMode == SetMode.THREE_X_MAX -> {
    val sets = LiveTimerAdjuster.effectiveFailureSets(draft)
    val rest = LiveTimerAdjuster.effectiveFailureRestSec(draft)
    if (sets == 3 && rest == 60) "▶ 3×Max" else "▶ ${sets}×Max (${formatSecondsShort(rest)})"
  }
  draft.kind == BlockKind.STRENGTH && draft.setMode == SetMode.NORMAL -> {
    val rest = LiveTimerAdjuster.effectiveNormalRestSec(draft, globalNormalRestSec)
    "▶ ${lang.pick("Rest", "Pause")} ${formatSecondsShort(rest)}"
  }
  draft.kind == BlockKind.INTERVAL -> lang.pick("▶ Interval", "▶ Intervall")
  draft.kind == BlockKind.WOD -> "▶ WOD"
  else -> null
}

@Composable
internal fun CompactStepperRow(
  label: String,
  valueText: String,
  canDecrease: Boolean,
  canIncrease: Boolean,
  onDecrease: () -> Unit,
  onIncrease: () -> Unit,
  modifier: Modifier = Modifier
) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHighest, shape = RoundedCornerShape(12.dp), modifier = modifier) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
        Text(label, fontSize = 10.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(valueText, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = cs.onSurface, maxLines = 1, softWrap = false)
      }
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf("−" to (canDecrease to onDecrease), "+" to (canIncrease to onIncrease)).forEach { (sym, cfg) ->
          FilledTonalButton(
            onClick = cfg.second, enabled = cfg.first, shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp), modifier = Modifier.height(28.dp)
          ) { Text(sym, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold) }
        }
      }
    }
  }
}

@Composable
internal fun FixedSecStepperRow(
  label: String,
  seconds: Int,
  minSec: Int,
  maxSec: Int,
  valueOverride: String? = null,
  stepSec: Int = 15,
  modifier: Modifier = Modifier,
  onStep: (Int) -> Unit
) {
  CompactStepperRow(
    label = label,
    valueText = valueOverride ?: formatSecondsShort(seconds),
    canDecrease = seconds > minSec,
    canIncrease = seconds < maxSec,
    onDecrease = { onStep(LiveTimerAdjuster.stepFixedSec(seconds, -stepSec, minSec, maxSec)) },
    onIncrease = { onStep(LiveTimerAdjuster.stepFixedSec(seconds, stepSec, minSec, maxSec)) },
    modifier = modifier
  )
}

@Composable
private fun SetCountStepperRow(
  label: String,
  count: Int,
  modifier: Modifier = Modifier,
  onResize: (Int) -> Unit
) {
  CompactStepperRow(
    label = label,
    valueText = "$count",
    canDecrease = count > LiveTimerAdjuster.MIN_SETS,
    canIncrease = count < LiveTimerAdjuster.MAX_SETS,
    onDecrease = { onResize(count - 1) },
    onIncrease = { onResize(count + 1) },
    modifier = modifier
  )
}

@Composable
internal fun StrengthTimerAdjustStrip(
  draft: DraftEntryInput,
  globalNormalRestSec: Int,
  onUpdate: (DraftEntryInput) -> Unit,
  markCompletedOnEdit: Boolean = true
) {
  fun applyTiming(transform: (DraftEntryInput) -> DraftEntryInput) {
    val next = transform(draft).copy(intervalsText = "")
    onUpdate(if (markCompletedOnEdit) next.copy(isCompleted = true) else next)
  }

  when (draft.setMode) {
    SetMode.DENSE -> {
      val rounds = LiveTimerAdjuster.effectiveDenseRounds(draft)
      val intervalSec = LiveTimerAdjuster.effectiveDenseIntervalSec(draft)
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SetCountStepperRow(tr("Rounds", "Runden"), rounds, Modifier.weight(1f)) {
          onUpdate(LiveTimerAdjuster.resizeDraftSetCount(draft, it, markCompletedOnEdit))
        }
        FixedSecStepperRow(tr("Every", "Alle"), intervalSec, LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC, LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC, modifier = Modifier.weight(1f)) {
          applyTiming { d -> d.copy(workSecText = it.toString()) }
        }
      }
    }
    SetMode.THREE_X_MAX -> {
      val sets = LiveTimerAdjuster.effectiveFailureSets(draft)
      val restSec = LiveTimerAdjuster.effectiveFailureRestSec(draft)
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SetCountStepperRow(tr("Sets", "Sätze"), sets, Modifier.weight(1f)) {
          onUpdate(LiveTimerAdjuster.resizeDraftSetCount(draft, it, markCompletedOnEdit))
        }
        FixedSecStepperRow(tr("Rest", "Pause"), restSec, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC, modifier = Modifier.weight(1f)) {
          applyTiming { d -> d.copy(restSecText = it.toString()) }
        }
      }
    }
    SetMode.NORMAL -> FixedSecStepperRow(
      label = tr("Exercise Rest", "Satzpause"),
      seconds = LiveTimerAdjuster.effectiveNormalRestSec(draft, globalNormalRestSec),
      minSec = LiveTimerAdjuster.STRENGTH_MIN_REST_SEC,
      maxSec = LiveTimerAdjuster.STRENGTH_MAX_REST_SEC,
      modifier = Modifier.fillMaxWidth()
    ) { applyTiming { d -> d.copy(restSecText = it.toString()) } }
  }
}

@Composable
internal fun IntervalStepperStrip(
  rounds: Int,
  workSec: Int,
  restSec: Int,
  onChange: (rounds: Int, workSec: Int, restSec: Int) -> Unit
) {
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    CompactStepperRow(
      tr("Rds", "Rd"), "$rounds", rounds > 1, rounds < 99,
      { onChange((rounds - 1).coerceAtLeast(1), workSec, restSec) },
      { onChange((rounds + 1).coerceAtMost(99), workSec, restSec) },
      Modifier.weight(0.9f)
    )
    CompactStepperRow(
      tr("Work", "Arbeit"), formatSecondsShort(workSec),
      workSec > LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC, workSec < LiveTimerAdjuster.INTERVAL_MAX_SEC,
      { onChange(rounds, LiveTimerAdjuster.stepDurationSec(workSec, false, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC), restSec) },
      { onChange(rounds, LiveTimerAdjuster.stepDurationSec(workSec, true, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC), restSec) },
      Modifier.weight(1.05f)
    )
    CompactStepperRow(
      tr("Rest", "Pause"), formatSecondsShort(restSec),
      restSec > LiveTimerAdjuster.INTERVAL_MIN_REST_SEC, restSec < LiveTimerAdjuster.INTERVAL_MAX_SEC,
      { onChange(rounds, workSec, LiveTimerAdjuster.stepDurationSec(restSec, false, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC)) },
      { onChange(rounds, workSec, LiveTimerAdjuster.stepDurationSec(restSec, true, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC)) },
      Modifier.weight(1.05f)
    )
  }
}

@Composable
internal fun TemplateDefaultDiffBar(
  onSaveDefault: () -> Unit,
  onReset: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.primaryContainer.copy(alpha = 0.45f), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Text(tr("Changed for today", "Für heute geändert"), fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp), modifier = Modifier.height(28.dp)) {
          Text(tr("Reset", "Zurücksetzen"), fontSize = 11.sp)
        }
        FilledTonalButton(onClick = onSaveDefault, shape = CircleShape, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp), modifier = Modifier.height(28.dp)) {
          Text(tr("Save default", "Als Standard"), fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
      }
    }
  }
}

@Composable
internal fun LiveTimerAdjustChipRow(
  buttons: List<Pair<String, () -> Unit>>,
  containerColor: Color,
  contentColor: Color,
  compact: Boolean = false
) {
  if (buttons.isEmpty()) return
  Row(
    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    buttons.forEach { (label, onClick) ->
      FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = containerColor, contentColor = contentColor),
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = if (compact) 10.dp else 12.dp, vertical = 0.dp),
        modifier = Modifier.height(if (compact) 30.dp else 38.dp)
      ) {
        Text(label, fontSize = if (compact) 11.sp else 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
      }
    }
  }
}

internal fun buildWodLiveAdjustButtons(
  stage: TimerStageConfig,
  lang: AppLanguage,
  onTransform: ((TimerStageConfig) -> TimerStageConfig) -> Unit
): List<Pair<String, () -> Unit>> = when (stage.type) {
  TimerStageType.EMOM -> listOf(
    "-15s" to {
      onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(intervalSec = LiveTimerAdjuster.stepFixedSec(it.intervalSec, -15, LiveTimerAdjuster.EMOM_MIN_STEP_SEC, LiveTimerAdjuster.EMOM_MAX_STEP_SEC))) }
    },
    "+15s" to {
      onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(intervalSec = LiveTimerAdjuster.stepFixedSec(it.intervalSec, 15, LiveTimerAdjuster.EMOM_MIN_STEP_SEC, LiveTimerAdjuster.EMOM_MAX_STEP_SEC))) }
    },
    "-1 ${lang.pick("Rd", "Rd")}" to {
      onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(rounds = (it.rounds - 1).coerceAtLeast(1))) }
    },
    "+1 ${lang.pick("Rd", "Rd")}" to {
      onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(rounds = (it.rounds + 1).coerceAtMost(99))) }
    }
  )
  TimerStageType.INTERVAL -> {
    val wDown = LiveTimerAdjuster.stepDurationSec(stage.workSec, false, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC) - stage.workSec
    val wUp = LiveTimerAdjuster.stepDurationSec(stage.workSec, true, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC) - stage.workSec
    val rDown = LiveTimerAdjuster.stepDurationSec(stage.restSec, false, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC) - stage.restSec
    val rUp = LiveTimerAdjuster.stepDurationSec(stage.restSec, true, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC) - stage.restSec
    val wTag = lang.pick("W", "A")
    val rTag = lang.pick("R", "P")
    listOf(
      "$wTag ${if (wDown == 0) "-5s" else "${wDown}s"}" to {
        onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(workSec = LiveTimerAdjuster.stepDurationSec(it.workSec, false, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC))) }
      },
      "$wTag +${if (wUp == 0) 5 else wUp}s" to {
        onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(workSec = LiveTimerAdjuster.stepDurationSec(it.workSec, true, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC))) }
      },
      "$rTag ${if (rDown == 0) "-5s" else "${rDown}s"}" to {
        onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(restSec = LiveTimerAdjuster.stepDurationSec(it.restSec, false, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC))) }
      },
      "$rTag +${if (rUp == 0) 5 else rUp}s" to {
        onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(restSec = LiveTimerAdjuster.stepDurationSec(it.restSec, true, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC))) }
      },
      "-1 Rd" to {
        onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(rounds = (it.rounds - 1).coerceAtLeast(1))) }
      },
      "+1 Rd" to {
        onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(rounds = (it.rounds + 1).coerceAtMost(99))) }
      }
    )
  }
  TimerStageType.AMRAP -> listOf(
    "-1m" to { onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(durationSec = (it.durationSec - 60).coerceAtLeast(30))) } },
    "+1m" to { onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(durationSec = (it.durationSec + 60).coerceAtMost(7200))) } }
  )
  TimerStageType.FOR_TIME -> buildList {
    if (stage.wodConfig?.format != WodFormat.ROUNDS) {
      add("-1m" to { onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(durationSec = (it.durationSec - 60).coerceAtLeast(0))) } })
      add("+1m" to { onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(durationSec = (it.durationSec + 60).coerceAtMost(7200))) } })
    }
    add("-1 Rd" to { onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(rounds = (it.rounds - 1).coerceAtLeast(1))) } })
    add("+1 Rd" to { onTransform { LiveTimerAdjuster.refreshStageLabel(it.copy(rounds = (it.rounds + 1).coerceAtMost(99))) } })
  }
  TimerStageType.TRANSITION_REST -> emptyList()
}

@Composable
internal fun TemplateItemInlineEditor(
  item: TemplateItem,
  catalog: List<CatalogExercise>,
  onUpdate: (TemplateItem) -> Unit
) {
  Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      CompactField(tr("Name", "Name"), item.exerciseName, KeyboardType.Text, { onUpdate(item.copy(exerciseName = it)) }, Modifier.weight(1.3f))
      if (item.kind != BlockKind.WOD) {
        CompactField(tr("Target", "Ziel"), item.targetPrescription, KeyboardType.Text, { onUpdate(item.copy(targetPrescription = it)) }, Modifier.weight(0.9f))
      }
    }
    when (item.kind) {
      BlockKind.STRENGTH -> TemplateStrengthInlineFields(item, onUpdate)
      BlockKind.INTERVAL -> {
        val rounds = (item.defaultIntervals ?: 6).coerceIn(1, 99)
        val work = (item.defaultWorkSec ?: 40).coerceIn(LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC, LiveTimerAdjuster.INTERVAL_MAX_SEC)
        val rest = (item.defaultRestSec ?: 20).coerceIn(LiveTimerAdjuster.INTERVAL_MIN_REST_SEC, LiveTimerAdjuster.INTERVAL_MAX_SEC)
        IntervalStepperStrip(rounds, work, rest) { r, w, restSec ->
          onUpdate(item.copy(defaultIntervals = r, defaultWorkSec = w, defaultRestSec = restSec))
        }
      }
      BlockKind.WOD -> WodConfigEditor(
        wodConfig = item.wodConfig ?: WodConfig(),
        catalog = catalog,
        onChange = { nextWod -> onUpdate(item.copy(wodConfig = nextWod, targetPrescription = nextWod.compactSummary())) }
      )
      BlockKind.SKILL_PREP, BlockKind.PLYO -> Unit
    }
  }
}

@Composable
private fun TemplateStrengthInlineFields(item: TemplateItem, onUpdate: (TemplateItem) -> Unit) {
  SetModeSegmentedRow(
    selected = item.defaultSetMode,
    onSelect = { mode ->
      val nextSets = item.defaultSets ?: when (mode) { SetMode.DENSE -> 5; SetMode.THREE_X_MAX -> 3; SetMode.NORMAL -> 2 }
      onUpdate(item.copy(defaultSetMode = mode, defaultSets = nextSets))
    }
  )
  val sets = (item.defaultSets ?: when (item.defaultSetMode) { SetMode.DENSE -> 5; SetMode.THREE_X_MAX -> 3; SetMode.NORMAL -> 2 })
    .coerceIn(LiveTimerAdjuster.MIN_SETS, LiveTimerAdjuster.MAX_SETS)
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    SetCountStepperRow(tr("Sets", "Sätze"), sets, Modifier.weight(1f)) { onUpdate(item.copy(defaultSets = it)) }
    CompactField(tr("Reps", "Wdh."), item.defaultReps, KeyboardType.Text, { onUpdate(item.copy(defaultReps = it)) }, Modifier.weight(1f))
  }
  when (item.defaultSetMode) {
    SetMode.DENSE -> {
      val interval = (item.defaultWorkSec ?: 60).coerceIn(LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC, LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC)
      FixedSecStepperRow(tr("5D Cadence", "5D Intervall"), interval, LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC, LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC) {
        onUpdate(item.copy(defaultWorkSec = it))
      }
      CompactField(tr("Quick KB Swap (optional)", "Quick-KB-Tausch (optional)"), item.kbSwapName, KeyboardType.Text, { onUpdate(item.copy(kbSwapName = it)) }, Modifier.fillMaxWidth())
    }
    SetMode.THREE_X_MAX -> {
      val rest = (item.defaultRestSec ?: 60).coerceIn(LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC)
      FixedSecStepperRow(tr("Rest Break", "Satzpause"), rest, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC) {
        onUpdate(item.copy(defaultRestSec = it))
      }
    }
    SetMode.NORMAL -> {
      val rest = item.defaultRestSec
      FixedSecStepperRow(
        label = tr("Exercise Rest (optional)", "Satzpause (optional)"),
        seconds = rest ?: 120,
        minSec = LiveTimerAdjuster.STRENGTH_MIN_REST_SEC,
        maxSec = LiveTimerAdjuster.STRENGTH_MAX_REST_SEC,
        valueOverride = if (rest == null) tr("Global", "Global") else null
      ) { onUpdate(item.copy(defaultRestSec = it)) }
    }
  }
}

internal fun parseIntervalDraftMetrics(draft: DraftEntryInput): Triple<Int, Int, Int> {
  val rounds = (draft.intervalsText.trim().toIntOrNull() ?: 6).coerceIn(1, 99)
  val work = (parseDurationToSeconds(draft.workSecText) ?: 40).coerceIn(LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC, LiveTimerAdjuster.INTERVAL_MAX_SEC)
  val rest = (parseDurationToSeconds(draft.restSecText) ?: 20).coerceIn(LiveTimerAdjuster.INTERVAL_MIN_REST_SEC, LiveTimerAdjuster.INTERVAL_MAX_SEC)
  return Triple(rounds, work, rest)
}
