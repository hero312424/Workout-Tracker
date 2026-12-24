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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.CatalogExercise
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.EmomMode
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.WodMovement
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.data.formatSecondsToMinutesText
import com.cyril.workouttracker.data.parseDurationToSeconds
import com.cyril.workouttracker.data.parseMinutesToSeconds
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.LiveTimerAdjuster
import java.util.UUID

@Composable
internal fun WodDraftExpandedFields(
  draft: DraftEntryInput,
  catalog: List<CatalogExercise>,
  onUpdate: (DraftEntryInput) -> Unit,
  markCompletedOnEdit: Boolean,
  previousNote: String = ""
) {
  val wod = draft.wodConfig ?: WodConfig()
  fun applyEdit(transform: (DraftEntryInput) -> DraftEntryInput) {
    val next = transform(draft)
    onUpdate(if (markCompletedOnEdit) next.copy(isCompleted = true) else next)
  }

  NextSessionSignalRow(draft.progressionSignal) { sig -> applyEdit { it.copy(progressionSignal = sig) } }
  WodConfigEditor(
    wodConfig = wod,
    catalog = catalog,
    onChange = { nextWod -> applyEdit { it.copy(wodConfig = nextWod) } }
  )
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (wod.format == WodFormat.AMRAP || wod.format == WodFormat.ROUNDS || draft.wodCompletedRoundsText.isNotBlank()) {
        CompactField(
          label = tr("Rounds Done", "Runden erledigt"),
          value = draft.wodCompletedRoundsText,
          keyboardType = KeyboardType.Number,
          onValueChange = { v -> applyEdit { it.copy(wodCompletedRoundsText = v) } },
          modifier = Modifier.weight(0.9f)
        )
      }
      CompactField(
        label = tr("Time (mins)", "Zeit (Min.)"),
        value = draft.durationMinText,
        keyboardType = KeyboardType.Decimal,
        onValueChange = { v -> applyEdit { it.copy(durationMinText = v) } },
        modifier = Modifier.weight(0.9f)
      )
      CompactField(
        label = tr("Notes", "Notizen"),
        value = draft.difficultyNote,
        keyboardType = KeyboardType.Text,
        onValueChange = { v -> applyEdit { it.copy(difficultyNote = v) } },
        modifier = Modifier.weight(1.4f)
      )
    }
    PreviousNoteCaption(previousNote)
  }
}

@Composable
internal fun WodConfigEditor(
  wodConfig: WodConfig,
  catalog: List<CatalogExercise>,
  onChange: (WodConfig) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val lang = LocalAppLanguage.current
  var showAddMovement by remember { mutableStateOf(false) }

  Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      WodFormat.entries.forEach { fmt ->
        FilterChip(
          selected = wodConfig.format == fmt,
          onClick = { onChange(wodConfig.copy(format = fmt)) },
          label = { Text(fmt.chipLabel(lang), fontSize = 11.sp) },
          shape = CircleShape
        )
      }
    }

    WodFormatTimingFields(wodConfig = wodConfig, onChange = onChange)

    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Text(
        text = "${tr("Movements", "Übungen")} (${wodConfig.movements.size})",
        style = MaterialTheme.typography.labelMedium,
        color = cs.onSurfaceVariant
      )
      FilledTonalButton(
        onClick = { showAddMovement = !showAddMovement },
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        modifier = Modifier.height(28.dp),
        shape = CircleShape
      ) {
        Text(if (showAddMovement) tr("Hide Picker", "Auswahl schließen") else tr("+ Movement", "+ Übung"), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
      }
    }

    if (showAddMovement) {
      WodAddMovementPickerCard(
        catalog = catalog,
        wodConfig = wodConfig,
        onAdd = { mv ->
          onChange(wodConfig.copy(movements = wodConfig.movements + mv))
          showAddMovement = false
        }
      )
    }

    WodMovementsListSection(wodConfig = wodConfig, onChange = onChange)
  }
}

@Composable
private fun WodMovementsListSection(
  wodConfig: WodConfig,
  onChange: (WodConfig) -> Unit
) {
  val activeStations = remember(wodConfig.movements) { wodConfig.stationCycle() }
  wodConfig.movements.forEachIndexed { idx, mv ->
    key(mv.id) {
      val displayStationPos = activeStations.indexOf(mv.stationIndex.coerceAtLeast(0))
        .let { if (it >= 0) it else mv.stationIndex.coerceAtLeast(0) }
      WodMovementRow(
        index = idx,
        totalCount = wodConfig.movements.size,
        movement = mv,
        showStationChip = wodConfig.format == WodFormat.EMOM && wodConfig.emomMode == EmomMode.ALTERNATING,
        stationChipLabel = WodConfig.stationLabel(displayStationPos),
        onCycleStation = {
          val maxStation = wodConfig.movements.lastIndex.coerceAtLeast(0)
          val nextStation = if (mv.stationIndex >= maxStation) 0 else mv.stationIndex + 1
          val updated = wodConfig.movements.mapIndexed { i, m -> if (i == idx) m.copy(stationIndex = nextStation) else m }
          onChange(wodConfig.copy(movements = updated))
        },
        onUpdate = { updatedMv ->
          val updated = wodConfig.movements.mapIndexed { i, m -> if (i == idx) updatedMv else m }
          onChange(wodConfig.copy(movements = updated))
        },
        onMove = { from, to ->
          if (from in wodConfig.movements.indices && to in wodConfig.movements.indices) {
            val list = wodConfig.movements.toMutableList()
            val moved = list.removeAt(from)
            list.add(to, moved)
            onChange(wodConfig.copy(movements = list))
          }
        },
        onDelete = {
          onChange(wodConfig.copy(movements = wodConfig.movements.filterIndexed { i, _ -> i != idx }))
        }
      )
    }
  }
}

@Composable
private fun WodFormatTimingFields(wodConfig: WodConfig, onChange: (WodConfig) -> Unit) {
  var roundsText by remember(wodConfig.format) { mutableStateOf(wodConfig.rounds.toString()) }
  var intervalText by remember(wodConfig.format) { mutableStateOf(wodConfig.intervalSec.toString()) }
  var capMinText by remember(wodConfig.format) {
    mutableStateOf(if (wodConfig.timeCapSec > 0) formatSecondsToMinutesText(wodConfig.timeCapSec) else "0")
  }
  var durMinText by remember(wodConfig.format) { mutableStateOf(formatSecondsToMinutesText(wodConfig.durationSec)) }

  LaunchedEffect(wodConfig.rounds, wodConfig.intervalSec, wodConfig.timeCapSec, wodConfig.durationSec) {
    if (roundsText.toIntOrNull() != wodConfig.rounds) roundsText = wodConfig.rounds.toString()
    if (parseDurationToSeconds(intervalText) != wodConfig.intervalSec) intervalText = wodConfig.intervalSec.toString()
    val parsedCap = parseMinutesToSeconds(capMinText) ?: 0
    if (parsedCap != wodConfig.timeCapSec) {
      capMinText = if (wodConfig.timeCapSec > 0) formatSecondsToMinutesText(wodConfig.timeCapSec) else "0"
    }
    if (parseMinutesToSeconds(durMinText) != wodConfig.durationSec) {
      durMinText = formatSecondsToMinutesText(wodConfig.durationSec)
    }
  }

  when (wodConfig.format) {
    WodFormat.EMOM -> WodEmomTimingFields(wodConfig, roundsText, intervalText, { roundsText = it }, { intervalText = it }, onChange)
    WodFormat.FOR_TIME -> WodForTimeTimingFields(wodConfig, roundsText, capMinText, { roundsText = it }, { capMinText = it }, onChange)
    WodFormat.ROUNDS -> {
      CompactStepperRow(
        label = tr("Target Rounds", "Ziel-Runden"), valueText = "${wodConfig.rounds}",
        canDecrease = wodConfig.rounds > 1, canIncrease = wodConfig.rounds < 99,
        onDecrease = { onChange(wodConfig.copy(rounds = (wodConfig.rounds - 1).coerceAtLeast(1))) },
        onIncrease = { onChange(wodConfig.copy(rounds = (wodConfig.rounds + 1).coerceAtMost(99))) },
        modifier = Modifier.fillMaxWidth()
      )
      CompactField(tr("Target Rounds", "Ziel-Runden"), roundsText, KeyboardType.Number, { v ->
        roundsText = v; v.toIntOrNull()?.coerceAtLeast(1)?.let { onChange(wodConfig.copy(rounds = it)) }
      }, Modifier.fillMaxWidth())
    }
    WodFormat.AMRAP -> {
      CompactStepperRow(
        label = tr("Duration", "Dauer"), valueText = formatSecondsShort(wodConfig.durationSec),
        canDecrease = wodConfig.durationSec > 30, canIncrease = wodConfig.durationSec < 7200,
        onDecrease = { onChange(wodConfig.copy(durationSec = (wodConfig.durationSec - 60).coerceAtLeast(30))) },
        onIncrease = { onChange(wodConfig.copy(durationSec = (wodConfig.durationSec + 60).coerceAtMost(7200))) },
        modifier = Modifier.fillMaxWidth()
      )
      CompactField(tr("Duration (mins)", "Dauer (Min.)"), durMinText, KeyboardType.Decimal, { v ->
        durMinText = v; parseMinutesToSeconds(v)?.coerceAtLeast(30)?.let { onChange(wodConfig.copy(durationSec = it)) }
      }, Modifier.fillMaxWidth())
    }
  }
}

@Composable
private fun WodEmomTimingFields(
  wodConfig: WodConfig,
  roundsText: String,
  intervalText: String,
  onRoundsText: (String) -> Unit,
  onIntervalText: (String) -> Unit,
  onChange: (WodConfig) -> Unit
) {
  val lang = LocalAppLanguage.current
  Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    EmomMode.entries.forEach { mode ->
      FilterChip(selected = wodConfig.emomMode == mode, onClick = { onChange(wodConfig.copy(emomMode = mode)) }, label = { Text(mode.chipLabel(lang), fontSize = 11.sp) }, shape = CircleShape)
    }
  }
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    CompactStepperRow(
      label = tr("Rounds", "Runden"), valueText = "${wodConfig.rounds}",
      canDecrease = wodConfig.rounds > 1, canIncrease = wodConfig.rounds < 99,
      onDecrease = { onChange(wodConfig.copy(rounds = (wodConfig.rounds - 1).coerceAtLeast(1))) },
      onIncrease = { onChange(wodConfig.copy(rounds = (wodConfig.rounds + 1).coerceAtMost(99))) },
      modifier = Modifier.weight(1f)
    )
    CompactStepperRow(
      label = tr("Every", "Alle"), valueText = formatSecondsShort(wodConfig.intervalSec),
      canDecrease = wodConfig.intervalSec > LiveTimerAdjuster.EMOM_MIN_STEP_SEC,
      canIncrease = wodConfig.intervalSec < LiveTimerAdjuster.EMOM_MAX_STEP_SEC,
      onDecrease = { onChange(wodConfig.copy(intervalSec = LiveTimerAdjuster.stepFixedSec(wodConfig.intervalSec, -15, LiveTimerAdjuster.EMOM_MIN_STEP_SEC, LiveTimerAdjuster.EMOM_MAX_STEP_SEC))) },
      onIncrease = { onChange(wodConfig.copy(intervalSec = LiveTimerAdjuster.stepFixedSec(wodConfig.intervalSec, 15, LiveTimerAdjuster.EMOM_MIN_STEP_SEC, LiveTimerAdjuster.EMOM_MAX_STEP_SEC))) },
      modifier = Modifier.weight(1f)
    )
  }
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    CompactField(tr("Rounds", "Runden"), roundsText, KeyboardType.Number, { v ->
      onRoundsText(v); v.toIntOrNull()?.coerceAtLeast(1)?.let { onChange(wodConfig.copy(rounds = it)) }
    }, Modifier.weight(1f))
    CompactField(tr("Every (s / m:ss)", "Alle (s / m:ss)"), intervalText, KeyboardType.Text, { v ->
      onIntervalText(v); parseDurationToSeconds(v)?.coerceAtLeast(5)?.let { onChange(wodConfig.copy(intervalSec = it)) }
    }, Modifier.weight(1f))
  }
}

@Composable
private fun WodForTimeTimingFields(
  wodConfig: WodConfig,
  roundsText: String,
  capMinText: String,
  onRoundsText: (String) -> Unit,
  onCapMinText: (String) -> Unit,
  onChange: (WodConfig) -> Unit
) {
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    CompactStepperRow(
      label = tr("Rounds", "Runden"), valueText = "${wodConfig.rounds}",
      canDecrease = wodConfig.rounds > 1, canIncrease = wodConfig.rounds < 99,
      onDecrease = { onChange(wodConfig.copy(rounds = (wodConfig.rounds - 1).coerceAtLeast(1))) },
      onIncrease = { onChange(wodConfig.copy(rounds = (wodConfig.rounds + 1).coerceAtMost(99))) },
      modifier = Modifier.weight(1f)
    )
    CompactStepperRow(
      label = tr("Cap", "Limit"), valueText = if (wodConfig.timeCapSec > 0) formatSecondsShort(wodConfig.timeCapSec) else tr("None", "Ohne"),
      canDecrease = wodConfig.timeCapSec > 0, canIncrease = wodConfig.timeCapSec < 7200,
      onDecrease = { onChange(wodConfig.copy(timeCapSec = (wodConfig.timeCapSec - 60).coerceAtLeast(0))) },
      onIncrease = { onChange(wodConfig.copy(timeCapSec = (wodConfig.timeCapSec + 60).coerceAtMost(7200))) },
      modifier = Modifier.weight(1f)
    )
  }
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    CompactField(tr("Rounds", "Runden"), roundsText, KeyboardType.Number, { v ->
      onRoundsText(v); v.toIntOrNull()?.coerceAtLeast(1)?.let { onChange(wodConfig.copy(rounds = it)) }
    }, Modifier.weight(1f))
    CompactField(tr("Cap (min, 0=none)", "Limit (Min., 0=ohne)"), capMinText, KeyboardType.Decimal, { v ->
      onCapMinText(v); onChange(wodConfig.copy(timeCapSec = (parseMinutesToSeconds(v) ?: 0).coerceAtLeast(0)))
    }, Modifier.weight(1f))
  }
}

@Composable
private fun WodAddMovementPickerCard(
  catalog: List<CatalogExercise>,
  wodConfig: WodConfig,
  onAdd: (WodMovement) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var query by remember { mutableStateOf("") }
  var reps by remember { mutableStateOf("") }
  var weight by remember { mutableStateOf("") }

  Surface(color = cs.surfaceContainerHighest, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      ExercisePickerWheel(
        catalog = catalog.filter { it.lastKind != com.cyril.workouttracker.data.BlockKind.WOD },
        query = query,
        onQueryChange = { query = it },
        onSelect = { query = it.displayName },
        label = tr("Search or pick movement", "Übung suchen oder wählen")
      )
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        CompactField(tr("Reps", "Wdh."), reps, KeyboardType.Text, { reps = it }, Modifier.weight(0.9f))
        CompactField("kg", weight, KeyboardType.Decimal, { weight = it }, Modifier.weight(0.9f))
        FilledTonalButton(
          onClick = {
            val clean = query.trim().ifEmpty { return@FilledTonalButton }
            val nextStation = if (wodConfig.emomMode == EmomMode.ALTERNATING && wodConfig.movements.isNotEmpty()) {
              (wodConfig.movements.maxOf { it.stationIndex } + 1)
            } else 0
            onAdd(
              WodMovement(
                id = "wm_${UUID.randomUUID().toString().take(6)}",
                exerciseName = clean,
                reps = reps.trim(),
                weightKg = weight.trim(),
                stationIndex = nextStation
              )
            )
          },
          enabled = query.isNotBlank(),
          shape = CircleShape
        ) { Text(tr("Add", "Hinzufügen"), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
      }
    }
  }
}

@Composable
private fun WodMovementRow(
  index: Int,
  totalCount: Int,
  movement: WodMovement,
  showStationChip: Boolean,
  stationChipLabel: String,
  onCycleStation: () -> Unit,
  onUpdate: (WodMovement) -> Unit,
  onMove: (Int, Int) -> Unit,
  onDelete: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var dragOffsetY by remember { mutableFloatStateOf(0f) }

  SwipeActionRow(
    onSwipeLeftDelete = onDelete,
    cornerRadius = 12.dp,
    modifier = Modifier.graphicsLayer { translationY = dragOffsetY }
  ) {
    Surface(color = cs.surfaceContainerHighest, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        if (totalCount > 1) {
          DragReorderHandle(
            index = index,
            itemCount = totalCount,
            stepHeightDp = 56.dp,
            onMove = onMove,
            onDragOffsetChanged = { dragOffsetY = it }
          )
        }
        if (showStationChip) {
          Surface(onClick = onCycleStation, shape = CircleShape, color = cs.primaryContainer) {
            Text(
              text = stationChipLabel,
              fontSize = 11.sp,
              fontWeight = FontWeight.ExtraBold,
              color = cs.onPrimaryContainer,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
          }
        }
        Column(modifier = Modifier.weight(1.3f)) {
          Text(
            text = movement.exerciseName.ifBlank { tr("Movement", "Übung") },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
        CompactField(tr("Reps", "Wdh."), movement.reps, KeyboardType.Text, { onUpdate(movement.copy(reps = it)) }, Modifier.weight(0.75f))
        CompactField("kg", movement.weightKg, KeyboardType.Decimal, { onUpdate(movement.copy(weightKg = it)) }, Modifier.weight(0.75f))
        TextButton(onClick = onDelete, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(28.dp)) {
          Text("✕", fontSize = 11.sp, color = cs.error)
        }
      }
    }
  }
}
