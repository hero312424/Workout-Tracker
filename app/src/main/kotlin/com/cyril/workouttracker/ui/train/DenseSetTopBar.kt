package com.cyril.workouttracker.ui.train

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.ActivePhaseKind
import com.cyril.workouttracker.timer.DenseBarSnapshot
import com.cyril.workouttracker.timer.FailureSetBarSnapshot
import com.cyril.workouttracker.timer.RestBarSnapshot
import com.cyril.workouttracker.timer.TimerRuntimeSnapshot
import com.cyril.workouttracker.ui.timer.TimerVisualTheme
import com.cyril.workouttracker.ui.timer.TimerVisualTone
import com.cyril.workouttracker.ui.timer.rememberAnimatedTimerPalette

@Composable
fun DenseSetTopBar(
  state: DenseBarSnapshot,
  onExpandFullScreen: () -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier
) {
  val palette = rememberAnimatedTimerPalette(TimerVisualTheme.resolveTone(state))
  val counter = TimerVisualTheme.resolveCounter(state)
  CountdownTopBarShell(
    visible = state.isVisible,
    bgColor = palette.cardColor,
    fgColor = palette.onCardColor,
    title = when {
      state.isCompleted -> "${tr("5D Done", "5D Fertig")} • ${state.exerciseName}"
      state.isPrepPhase -> "${tr("5D Get Ready", "5D Bereit machen")} • ${state.exerciseName}"
      else -> "5D • ${state.exerciseName}"
    },
    subtitle = when {
      state.isCompleted -> tr("All ${state.totalMinutes} minutes complete", "Alle ${state.totalMinutes} Minuten abgeschlossen")
      state.isPrepPhase -> tr("Starting Min 1/${state.totalMinutes} • Tap for full screen", "Start Min 1/${state.totalMinutes} • Für Vollbild tippen")
      else -> tr("${state.setsRemainingAfterCurrent} left • Tap for full screen", "Noch ${state.setsRemainingAfterCurrent} • Für Vollbild tippen")
    },
    timeText = if (state.isCompleted) "0:00" else formatSecondsShort(state.secondsRemainingInMinute),
    counterPill = counter.compactPill,
    countdownBannerSeconds = state.countdownBannerSeconds,
    progress = state.minuteProgress,
    progressColor = palette.ringAccentColor,
    onExpandFullScreen = onExpandFullScreen,
    modifier = modifier,
    inlineTrailing = {
      TopBarUtilityButtons(
        showPause = !state.isCompleted,
        isRunning = state.isRunning,
        tonalPause = true,
        fgColor = palette.onCardColor,
        onTogglePause = onTogglePause,
        onReset = onReset,
        onDismiss = onDismiss
      )
    }
  )
}

@Composable
fun FailureSetTopBar(
  state: FailureSetBarSnapshot,
  onExpandFullScreen: () -> Unit,
  onAdvancePhase: () -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier
) {
  val palette = rememberAnimatedTimerPalette(TimerVisualTheme.resolveTone(state))
  val counter = TimerVisualTheme.resolveCounter(state)
  val isDeterminate = state.isPrepPhase || state.isRestPhase || state.isCompleted || !state.isRunning
  CountdownTopBarShell(
    visible = state.isVisible,
    bgColor = palette.cardColor,
    fgColor = palette.onCardColor,
    title = when {
      state.isCompleted -> "${tr("3×Max Done", "3×Max Fertig")} • ${state.exerciseName}"
      state.isPrepPhase -> "${tr("3×Max Get Ready", "3×Max Bereit machen")} • ${state.exerciseName}"
      state.isRestPhase -> "${tr("3×Max Rest", "3×Max Pause")} • ${state.exerciseName}"
      else -> "3×Max • ${state.exerciseName}"
    },
    subtitle = when {
      state.isCompleted -> tr("All ${state.totalSets} sets to failure complete", "Alle ${state.totalSets} Sätze bis Muskelversagen fertig")
      state.isPrepPhase -> tr("Starting Set 1/${state.totalSets} • Tap for full screen", "Start Satz 1/${state.totalSets} • Für Vollbild tippen")
      state.isRestPhase -> tr("1:00 Break • Next: Set ${state.currentSetNumber + 1}/${state.totalSets}", "1:00 Pause • Nächster: Satz ${state.currentSetNumber + 1}/${state.totalSets}")
      state.currentSetNumber < state.totalSets -> tr("As long as possible • Tap for full screen", "So lange wie möglich • Für Vollbild tippen")
      else -> tr("Final set till failure • Tap for full screen", "Letzter Satz bis Muskelversagen • Für Vollbild tippen")
    },
    timeText = formatSecondsShort(state.displaySeconds),
    timeFontSize = 20.sp,
    counterPill = counter.compactPill,
    countdownBannerSeconds = state.countdownBannerSeconds,
    progress = if (isDeterminate) state.restProgress else null,
    progressColor = palette.ringAccentColor,
    onExpandFullScreen = onExpandFullScreen,
    modifier = modifier,
    bottomControls = {
      FailureTopBarControlsRow(state, palette.cardColor, palette.onCardColor, onAdvancePhase, onTogglePause, onReset, onDismiss)
    }
  )
}

@Composable
fun WodTimerTopBar(
  presetName: String,
  snapshot: TimerRuntimeSnapshot?,
  onExpandFullScreen: () -> Unit,
  onTogglePause: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier
) {
  val snap = snapshot
  val tone = snap?.let(TimerVisualTheme::resolveTone) ?: TimerVisualTone.PREP
  val palette = rememberAnimatedTimerPalette(tone)
  val counter = snap?.let(TimerVisualTheme::resolveCounter)
  CountdownTopBarShell(
    visible = snap != null,
    bgColor = palette.cardColor,
    fgColor = palette.onCardColor,
    title = snap?.let { "${it.stageLabel} • $presetName" }.orEmpty(),
    subtitle = when {
      snap == null -> ""
      snap.phaseKind == ActivePhaseKind.PREP -> tr("Get Ready • Tap for full screen", "Bereit machen • Für Vollbild tippen")
      snap.isCompleted -> tr("Complete • Tap to open", "Fertig • Zum Öffnen tippen")
      else -> tr("Tap for full screen", "Für Vollbild tippen")
    },
    timeText = snap?.let { formatSecondsShort(it.displaySeconds) }.orEmpty(),
    counterPill = counter?.compactPill,
    countdownBannerSeconds = snap?.countdownBannerSeconds,
    progress = snap?.phaseProgress ?: 0f,
    progressColor = palette.ringAccentColor,
    onExpandFullScreen = onExpandFullScreen,
    modifier = modifier,
    inlineTrailing = {
      TopBarUtilityButtons(
        showPause = snap != null && !snap.isCompleted,
        isRunning = snap?.isRunning == true,
        tonalPause = true,
        fgColor = palette.onCardColor,
        onTogglePause = onTogglePause,
        onReset = null,
        onDismiss = onDismiss
      )
    }
  )
}

@Composable
fun NormalRestTopBar(
  state: RestBarSnapshot,
  onExpandFullScreen: () -> Unit,
  onAdjustSeconds: (Int) -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier
) {
  val palette = rememberAnimatedTimerPalette(TimerVisualTheme.resolveTone(state))
  CountdownTopBarShell(
    visible = state.isVisible,
    bgColor = palette.cardColor,
    fgColor = palette.onCardColor,
    title = if (state.isCompleted) "${tr("Rest Done", "Pause beendet")} • ${state.exerciseName}" else "${tr("Rest", "Pause")} • ${state.exerciseName}",
    subtitle = when {
      state.isCompleted -> tr("Ready for your next set", "Bereit für den nächsten Satz")
      !state.isRunning -> tr("Paused • Tap for full screen", "Pausiert • Für Vollbild tippen")
      else -> tr("Rest countdown • Tap for full screen", "Pausen-Countdown • Für Vollbild tippen")
    },
    timeText = formatSecondsShort(state.remainingSeconds),
    timeFontSize = 20.sp,
    counterPill = TimerVisualTheme.resolveCounter(state)?.compactPill,
    countdownBannerSeconds = state.countdownBannerSeconds,
    progress = state.progress,
    progressColor = palette.ringAccentColor,
    onExpandFullScreen = onExpandFullScreen,
    modifier = modifier,
    bottomControls = {
      NormalRestControlsRow(state, palette.onCardColor, onAdjustSeconds, onTogglePause, onReset, onDismiss)
    }
  )
}

@Composable
private fun CountdownTopBarShell(
  visible: Boolean,
  bgColor: Color,
  fgColor: Color,
  title: String,
  subtitle: String,
  timeText: String,
  counterPill: String?,
  countdownBannerSeconds: Int?,
  progress: Float?,
  progressColor: Color,
  onExpandFullScreen: () -> Unit,
  modifier: Modifier = Modifier,
  timeFontSize: TextUnit = 18.sp,
  inlineTrailing: (@Composable RowScope.() -> Unit)? = null,
  bottomControls: (@Composable () -> Unit)? = null
) {
  AnimatedVisibility(visible = visible, enter = expandVertically(), exit = shrinkVertically(), modifier = modifier) {
    Surface(
      onClick = onExpandFullScreen,
      color = bgColor,
      contentColor = fgColor,
      shape = RoundedCornerShape(20.dp),
      tonalElevation = 4.dp,
      modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
      Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TopBarHeaderRow(title, subtitle, timeText, timeFontSize, counterPill, countdownBannerSeconds, fgColor, inlineTrailing)
        bottomControls?.invoke()
        val barModifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)
        val trackColor = fgColor.copy(alpha = 0.20f)
        if (progress != null) {
          LinearProgressIndicator(progress = { progress }, modifier = barModifier, color = progressColor, trackColor = trackColor)
        } else {
          LinearProgressIndicator(modifier = barModifier, color = progressColor, trackColor = trackColor)
        }
      }
    }
  }
}

@Composable
private fun TopBarHeaderRow(
  title: String,
  subtitle: String,
  timeText: String,
  timeFontSize: TextUnit,
  counterPill: String?,
  countdownBannerSeconds: Int?,
  fgColor: Color,
  inlineTrailing: (@Composable RowScope.() -> Unit)?
) {
  Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
    Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
      Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(subtitle, style = MaterialTheme.typography.bodySmall, color = fgColor.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (inlineTrailing != null) 4.dp else 6.dp)) {
      countdownBannerSeconds?.let { sec ->
        Surface(
          shape = CircleShape,
          color = TimerVisualTheme.CountdownPillContainerColor,
          contentColor = TimerVisualTheme.CountdownPillContentColor
        ) {
          Text("${sec}s", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
        }
      }
      counterPill?.let { pill ->
        Surface(shape = CircleShape, color = fgColor.copy(alpha = 0.20f), contentColor = fgColor) {
          Text(pill, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
        }
      }
      Text(
        text = timeText,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.ExtraBold,
        fontSize = timeFontSize,
        maxLines = 1,
        softWrap = false,
        modifier = if (inlineTrailing != null) Modifier.padding(end = 4.dp) else Modifier
      )
      inlineTrailing?.invoke(this)
    }
  }
}

@Composable
private fun FailureTopBarControlsRow(
  state: FailureSetBarSnapshot,
  bgColor: Color,
  fgColor: Color,
  onAdvancePhase: () -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    if (!state.isCompleted) {
      val actionLabel = when {
        state.isPrepPhase -> tr("Skip Prep → Set 1", "Vorbereitung überspr. → Satz 1")
        state.isRestPhase -> tr("Skip Rest → Set ${state.currentSetNumber + 1}", "Pause überspr. → Satz ${state.currentSetNumber + 1}")
        state.currentSetNumber < state.totalSets -> tr("Failure (Start 1:00 Rest)", "Versagen (1:00 Pause)")
        else -> tr("Done", "Fertig")
      }
      if (state.isPrepPhase || state.isRestPhase) {
        FilledTonalButton(
          onClick = onAdvancePhase,
          colors = ButtonDefaults.filledTonalButtonColors(containerColor = fgColor.copy(alpha = 0.20f), contentColor = fgColor),
          shape = CircleShape,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
          modifier = Modifier.height(32.dp)
        ) { Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
      } else {
        Button(
          onClick = onAdvancePhase,
          colors = ButtonDefaults.buttonColors(containerColor = fgColor, contentColor = bgColor),
          shape = CircleShape,
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
          modifier = Modifier.height(32.dp)
        ) { Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
      }
    } else {
      Text(text = tr("Log your 3-set reps below", "Trage deine 3 Sätze unten ein"), style = MaterialTheme.typography.labelMedium, color = fgColor)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
      TopBarUtilityButtons(
        showPause = !state.isCompleted,
        isRunning = state.isRunning,
        tonalPause = false,
        fgColor = fgColor,
        onTogglePause = onTogglePause,
        onReset = onReset,
        onDismiss = onDismiss
      )
    }
  }
}

@Composable
private fun NormalRestControlsRow(
  state: RestBarSnapshot,
  fgColor: Color,
  onAdjustSeconds: (Int) -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      if (!state.isCompleted) {
        CompactRestDeltaButton("-15s", fgColor) { onAdjustSeconds(-15) }
      }
      CompactRestDeltaButton("+15s", fgColor) { onAdjustSeconds(15) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
      TopBarUtilityButtons(
        showPause = !state.isCompleted,
        isRunning = state.isRunning,
        tonalPause = false,
        fgColor = fgColor,
        onTogglePause = onTogglePause,
        onReset = onReset,
        onDismiss = onDismiss
      )
    }
  }
}

@Composable
private fun CompactRestDeltaButton(label: String, fgColor: Color, onClick: () -> Unit) {
  FilledTonalButton(
    onClick = onClick,
    colors = ButtonDefaults.filledTonalButtonColors(containerColor = fgColor.copy(alpha = 0.20f), contentColor = fgColor),
    shape = CircleShape,
    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
    modifier = Modifier.height(30.dp)
  ) { Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun TopBarUtilityButtons(
  showPause: Boolean,
  isRunning: Boolean,
  tonalPause: Boolean,
  fgColor: Color,
  onTogglePause: () -> Unit,
  onReset: (() -> Unit)?,
  onDismiss: () -> Unit
) {
  val textColors = ButtonDefaults.textButtonColors(contentColor = fgColor)
  if (showPause) {
    val label = if (isRunning) "Pause" else tr("Resume", "Weiter")
    if (tonalPause) {
      FilledTonalButton(
        onClick = onTogglePause,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = fgColor.copy(alpha = 0.20f), contentColor = fgColor),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        modifier = Modifier.height(30.dp)
      ) { Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
    } else {
      TextButton(
        onClick = onTogglePause,
        colors = textColors,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        modifier = Modifier.height(30.dp)
      ) { Text(label, fontSize = 11.sp) }
    }
  }
  if (onReset != null) {
    TextButton(
      onClick = onReset,
      colors = textColors,
      contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
      modifier = Modifier.height(30.dp)
    ) { Text(tr("Reset", "Reset"), fontSize = 11.sp) }
  }
  TextButton(
    onClick = onDismiss,
    colors = textColors,
    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
    modifier = Modifier.height(30.dp)
  ) { Text("✕", fontSize = 12.sp) }
}
