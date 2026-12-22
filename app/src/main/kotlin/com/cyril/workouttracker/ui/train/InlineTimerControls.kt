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
        FilledTonalButton(
          onClick = onDecrease,
          enabled = canDecrease,
          shape = CircleShape,
          contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
          modifier = Modifier.height(28.dp)
        ) { Text("−", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold) }
        FilledTonalButton(
          onClick = onIncrease,
          enabled = canIncrease,
          shape = CircleShape,
          contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
          modifier = Modifier.height(28.dp)
        ) { Text("+", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold) }
      }
    }
  }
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
        CompactStepperRow(
          label = tr("Rounds", "Runden"),
          valueText = "$rounds",
          canDecrease = rounds > LiveTimerAdjuster.MIN_SETS,
          canIncrease = rounds < LiveTimerAdjuster.MAX_SETS,
          onDecrease = { onUpdate(LiveTimerAdjuster.resizeDraftSetCount(draft, rounds - 1, markCompletedOnEdit)) },
          onIncrease = { onUpdate(LiveTimerAdjuster.resizeDraftSetCount(draft, rounds + 1, markCompletedOnEdit)) },
          modifier = Modifier.weight(1f)
        )
        CompactStepperRow(
          label = tr("Every", "Alle"),
          valueText = formatSecondsShort(intervalSec),
          canDecrease = intervalSec > LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC,
          canIncrease = intervalSec < LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC,
          onDecrease = {
            val next = LiveTimerAdjuster.stepFixedSec(intervalSec, -15, LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC, LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC)
            applyTiming { it.copy(workSecText = next.toString()) }
          },
          onIncrease = {
            val next = LiveTimerAdjuster.stepFixedSec(intervalSec, 15, LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC, LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC)
            applyTiming { it.copy(workSecText = next.toString()) }
          },
          modifier = Modifier.weight(1f)
        )
      }
    }
    SetMode.THREE_X_MAX -> {
      val sets = LiveTimerAdjuster.effectiveFailureSets(draft)
      val restSec = LiveTimerAdjuster.effectiveFailureRestSec(draft)
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CompactStepperRow(
          label = tr("Sets", "Sätze"),
          valueText = "$sets",
          canDecrease = sets > LiveTimerAdjuster.MIN_SETS,
          canIncrease = sets < LiveTimerAdjuster.MAX_SETS,
          onDecrease = { onUpdate(LiveTimerAdjuster.resizeDraftSetCount(draft, sets - 1, markCompletedOnEdit)) },
          onIncrease = { onUpdate(LiveTimerAdjuster.resizeDraftSetCount(draft, sets + 1, markCompletedOnEdit)) },
          modifier = Modifier.weight(1f)
        )
        CompactStepperRow(
          label = tr("Rest", "Pause"),
          valueText = formatSecondsShort(restSec),
          canDecrease = restSec > LiveTimerAdjuster.STRENGTH_MIN_REST_SEC,
          canIncrease = restSec < LiveTimerAdjuster.STRENGTH_MAX_REST_SEC,
          onDecrease = {
            val next = LiveTimerAdjuster.stepFixedSec(restSec, -15, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC)
            applyTiming { it.copy(restSecText = next.toString()) }
          },
          onIncrease = {
            val next = LiveTimerAdjuster.stepFixedSec(restSec, 15, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC)
            applyTiming { it.copy(restSecText = next.toString()) }
          },
          modifier = Modifier.weight(1f)
        )
      }
    }
    SetMode.NORMAL -> {
      val restSec = LiveTimerAdjuster.effectiveNormalRestSec(draft, globalNormalRestSec)
      CompactStepperRow(
        label = tr("Exercise Rest", "Satzpause"),
        valueText = formatSecondsShort(restSec),
        canDecrease = restSec > LiveTimerAdjuster.STRENGTH_MIN_REST_SEC,
        canIncrease = restSec < LiveTimerAdjuster.STRENGTH_MAX_REST_SEC,
        onDecrease = {
          val next = LiveTimerAdjuster.stepFixedSec(restSec, -15, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC)
          applyTiming { it.copy(restSecText = next.toString()) }
        },
        onIncrease = {
          val next = LiveTimerAdjuster.stepFixedSec(restSec, 15, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC)
          applyTiming { it.copy(restSecText = next.toString()) }
        },
        modifier = Modifier.fillMaxWidth()
      )
    }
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
      label = tr("Rds", "Rd"),
      valueText = "$rounds",
      canDecrease = rounds > 1,
      canIncrease = rounds < 99,
      onDecrease = { onChange((rounds - 1).coerceAtLeast(1), workSec, restSec) },
      onIncrease = { onChange((rounds + 1).coerceAtMost(99), workSec, restSec) },
      modifier = Modifier.weight(0.9f)
    )
    CompactStepperRow(
      label = tr("Work", "Arbeit"),
      valueText = formatSecondsShort(workSec),
      canDecrease = workSec > LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC,
      canIncrease = workSec < LiveTimerAdjuster.INTERVAL_MAX_SEC,
      onDecrease = { onChange(rounds, LiveTimerAdjuster.stepDurationSec(workSec, false, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC), restSec) },
      onIncrease = { onChange(rounds, LiveTimerAdjuster.stepDurationSec(workSec, true, LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC), restSec) },
      modifier = Modifier.weight(1.05f)
    )
    CompactStepperRow(
      label = tr("Rest", "Pause"),
      valueText = formatSecondsShort(restSec),
      canDecrease = restSec > LiveTimerAdjuster.INTERVAL_MIN_REST_SEC,
      canIncrease = restSec < LiveTimerAdjuster.INTERVAL_MAX_SEC,
      onDecrease = { onChange(rounds, workSec, LiveTimerAdjuster.stepDurationSec(restSec, false, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC)) },
      onIncrease = { onChange(rounds, workSec, LiveTimerAdjuster.stepDurationSec(restSec, true, LiveTimerAdjuster.INTERVAL_MIN_REST_SEC)) },
      modifier = Modifier.weight(1.05f)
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
    CompactStepperRow(
      label = tr("Sets", "Sätze"),
      valueText = "$sets",
      canDecrease = sets > LiveTimerAdjuster.MIN_SETS,
      canIncrease = sets < LiveTimerAdjuster.MAX_SETS,
      onDecrease = { onUpdate(item.copy(defaultSets = sets - 1)) },
      onIncrease = { onUpdate(item.copy(defaultSets = sets + 1)) },
      modifier = Modifier.weight(1f)
    )
    CompactField(tr("Reps", "Wdh."), item.defaultReps, KeyboardType.Text, { onUpdate(item.copy(defaultReps = it)) }, Modifier.weight(1f))
  }
  when (item.defaultSetMode) {
    SetMode.DENSE -> {
      val interval = (item.defaultWorkSec ?: 60).coerceIn(LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC, LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC)
      CompactStepperRow(
        label = tr("5D Cadence", "5D Intervall"),
        valueText = formatSecondsShort(interval),
        canDecrease = interval > LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC,
        canIncrease = interval < LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC,
        onDecrease = { onUpdate(item.copy(defaultWorkSec = LiveTimerAdjuster.stepFixedSec(interval, -15, LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC, LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC))) },
        onIncrease = { onUpdate(item.copy(defaultWorkSec = LiveTimerAdjuster.stepFixedSec(interval, 15, LiveTimerAdjuster.DENSE_MIN_INTERVAL_SEC, LiveTimerAdjuster.DENSE_MAX_INTERVAL_SEC))) }
      )
      CompactField(tr("Quick KB Swap (optional)", "Quick-KB-Tausch (optional)"), item.kbSwapName, KeyboardType.Text, { onUpdate(item.copy(kbSwapName = it)) }, Modifier.fillMaxWidth())
    }
    SetMode.THREE_X_MAX -> {
      val rest = (item.defaultRestSec ?: 60).coerceIn(LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC)
      CompactStepperRow(
        label = tr("Rest Break", "Satzpause"),
        valueText = formatSecondsShort(rest),
        canDecrease = rest > LiveTimerAdjuster.STRENGTH_MIN_REST_SEC,
        canIncrease = rest < LiveTimerAdjuster.STRENGTH_MAX_REST_SEC,
        onDecrease = { onUpdate(item.copy(defaultRestSec = LiveTimerAdjuster.stepFixedSec(rest, -15, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC))) },
        onIncrease = { onUpdate(item.copy(defaultRestSec = LiveTimerAdjuster.stepFixedSec(rest, 15, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC))) }
      )
    }
    SetMode.NORMAL -> {
      val rest = item.defaultRestSec
      CompactStepperRow(
        label = tr("Exercise Rest (optional)", "Satzpause (optional)"),
        valueText = rest?.let(::formatSecondsShort) ?: tr("Global", "Global"),
        canDecrease = (rest ?: 120) > LiveTimerAdjuster.STRENGTH_MIN_REST_SEC,
        canIncrease = (rest ?: 120) < LiveTimerAdjuster.STRENGTH_MAX_REST_SEC,
        onDecrease = { onUpdate(item.copy(defaultRestSec = LiveTimerAdjuster.stepFixedSec(rest ?: 120, -15, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC))) },
        onIncrease = { onUpdate(item.copy(defaultRestSec = LiveTimerAdjuster.stepFixedSec(rest ?: 120, 15, LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC))) }
      )
    }
  }
}

internal fun parseIntervalDraftMetrics(draft: DraftEntryInput): Triple<Int, Int, Int> {
  val rounds = (draft.intervalsText.trim().toIntOrNull() ?: 6).coerceIn(1, 99)
  val work = (parseDurationToSeconds(draft.workSecText) ?: 40).coerceIn(LiveTimerAdjuster.INTERVAL_MIN_WORK_SEC, LiveTimerAdjuster.INTERVAL_MAX_SEC)
  val rest = (parseDurationToSeconds(draft.restSecText) ?: 20).coerceIn(LiveTimerAdjuster.INTERVAL_MIN_REST_SEC, LiveTimerAdjuster.INTERVAL_MAX_SEC)
  return Triple(rounds, work, rest)
}
