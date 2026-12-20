package com.cyril.workouttracker.ui.timer

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.timer.ActivePhaseKind
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.DenseBarSnapshot
import com.cyril.workouttracker.timer.FailureSetBarSnapshot
import com.cyril.workouttracker.timer.RestBarSnapshot
import com.cyril.workouttracker.timer.TimerRuntimeSnapshot

enum class TimerVisualTone {
  PREP,
  WORK,
  REST,
  COMPLETE
}

data class TimerCounterDisplay(
  val label: String,
  val value: String,
  val compactPill: String
)

data class TimerTonePalette(
  val canvasColor: Color,
  val onCanvasColor: Color,
  val cardColor: Color,
  val onCardColor: Color,
  val ringAccentColor: Color,
  val ringTrackColor: Color
)

object TimerVisualTheme {
  val CountdownPillContainerColor = Color(0xFFF59E0B)
  val CountdownPillContentColor = Color(0xFF1C1300)

  private val workPalette = TimerTonePalette(
    canvasColor = Color(0xFF2A0B0E),
    onCanvasColor = Color(0xFFFFECEE),
    cardColor = Color(0xFF5E141B),
    onCardColor = Color(0xFFFFECEE),
    ringAccentColor = Color(0xFFFF5A5F),
    ringTrackColor = Color(0x38FFECEE)
  )

  private val restPalette = TimerTonePalette(
    canvasColor = Color(0xFF09192B),
    onCanvasColor = Color(0xFFE8F3FF),
    cardColor = Color(0xFF123B66),
    onCardColor = Color(0xFFE8F3FF),
    ringAccentColor = Color(0xFF4DA6FF),
    ringTrackColor = Color(0x38E8F3FF)
  )

  private val prepPalette = TimerTonePalette(
    canvasColor = Color(0xFF241A08),
    onCanvasColor = Color(0xFFFEF3C7),
    cardColor = Color(0xFF523A0E),
    onCardColor = Color(0xFFFEF3C7),
    ringAccentColor = Color(0xFFFBBF24),
    ringTrackColor = Color(0x38FEF3C7)
  )

  private val completePalette = TimerTonePalette(
    canvasColor = Color(0xFF092116),
    onCanvasColor = Color(0xFFE6FFF3),
    cardColor = Color(0xFF134E35),
    onCardColor = Color(0xFFE6FFF3),
    ringAccentColor = Color(0xFF34D399),
    ringTrackColor = Color(0x38E6FFF3)
  )

  fun paletteFor(tone: TimerVisualTone): TimerTonePalette = when (tone) {
    TimerVisualTone.PREP -> prepPalette
    TimerVisualTone.WORK -> workPalette
    TimerVisualTone.REST -> restPalette
    TimerVisualTone.COMPLETE -> completePalette
  }

  fun resolveTone(snap: TimerRuntimeSnapshot): TimerVisualTone = when (snap.phaseKind) {
    ActivePhaseKind.PREP -> TimerVisualTone.PREP
    ActivePhaseKind.WORK -> TimerVisualTone.WORK
    ActivePhaseKind.REST, ActivePhaseKind.TRANSITION -> TimerVisualTone.REST
    ActivePhaseKind.COMPLETE -> TimerVisualTone.COMPLETE
  }

  fun resolveTone(state: DenseBarSnapshot): TimerVisualTone = when {
    state.isCompleted -> TimerVisualTone.COMPLETE
    state.isPrepPhase -> TimerVisualTone.PREP
    else -> TimerVisualTone.WORK
  }

  fun resolveTone(state: FailureSetBarSnapshot): TimerVisualTone = when {
    state.isCompleted -> TimerVisualTone.COMPLETE
    state.isPrepPhase -> TimerVisualTone.PREP
    state.isRestPhase -> TimerVisualTone.REST
    else -> TimerVisualTone.WORK
  }

  fun resolveTone(state: RestBarSnapshot): TimerVisualTone =
    if (state.isCompleted) TimerVisualTone.COMPLETE else TimerVisualTone.REST

  fun resolveActiveTone(state: ActiveTimerUiState): TimerVisualTone = when (state) {
    ActiveTimerUiState.Idle -> TimerVisualTone.PREP
    is ActiveTimerUiState.Wod -> resolveTone(state.snapshot)
    is ActiveTimerUiState.Dense -> resolveTone(state.snapshot)
    is ActiveTimerUiState.Failure -> resolveTone(state.snapshot)
    is ActiveTimerUiState.NormalRest -> resolveTone(state.snapshot)
  }

  fun resolveCounter(state: ActiveTimerUiState): TimerCounterDisplay? = when (state) {
    ActiveTimerUiState.Idle -> null
    is ActiveTimerUiState.Wod -> resolveCounter(state.snapshot)
    is ActiveTimerUiState.Dense -> resolveCounter(state.snapshot)
    is ActiveTimerUiState.Failure -> resolveCounter(state.snapshot)
    is ActiveTimerUiState.NormalRest -> resolveCounter(state.snapshot)
  }

  fun resolveCounter(snap: TimerRuntimeSnapshot): TimerCounterDisplay? = when (snap.stageType) {
    TimerStageType.TRANSITION_REST -> null
    TimerStageType.FOR_TIME, TimerStageType.AMRAP -> {
      val rounds = snap.manualCounter.coerceAtLeast(0)
      TimerCounterDisplay(label = "ROUNDS", value = "$rounds", compactPill = "Rd $rounds")
    }
    TimerStageType.INTERVAL -> {
      val total = snap.totalRounds.coerceAtLeast(1)
      val current = snap.currentRound.coerceIn(1, total)
      TimerCounterDisplay(label = "SET", value = "$current / $total", compactPill = "$current/$total")
    }
    TimerStageType.EMOM -> {
      val total = snap.totalRounds.coerceAtLeast(1)
      val current = snap.currentRound.coerceIn(1, total)
      TimerCounterDisplay(label = "ROUND", value = "$current / $total", compactPill = "$current/$total")
    }
  }

  fun resolveCounter(state: DenseBarSnapshot): TimerCounterDisplay {
    val total = state.totalMinutes.coerceAtLeast(1)
    val current = state.currentMinuteNumber.coerceIn(1, total)
    return TimerCounterDisplay(label = "MIN", value = "$current / $total", compactPill = "Min $current/$total")
  }

  fun resolveCounter(state: FailureSetBarSnapshot): TimerCounterDisplay {
    val total = state.totalSets.coerceAtLeast(1)
    val current = state.currentSetNumber.coerceIn(1, total)
    return TimerCounterDisplay(label = "SET", value = "$current / $total", compactPill = "Set $current/$total")
  }

  @Suppress("UNUSED_PARAMETER")
  fun resolveCounter(state: RestBarSnapshot): TimerCounterDisplay? = null
}

fun timerSweepAngleDegrees(progress: Float): Float =
  if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f) * 360f

@Composable
fun rememberAnimatedTimerPalette(tone: TimerVisualTone): TimerTonePalette {
  val target = TimerVisualTheme.paletteFor(tone)
  val canvas by animateColorAsState(target.canvasColor, label = "timerCanvas")
  val onCanvas by animateColorAsState(target.onCanvasColor, label = "timerOnCanvas")
  val card by animateColorAsState(target.cardColor, label = "timerCard")
  val onCard by animateColorAsState(target.onCardColor, label = "timerOnCard")
  val ringAccent by animateColorAsState(target.ringAccentColor, label = "timerRingAccent")
  val ringTrack by animateColorAsState(target.ringTrackColor, label = "timerRingTrack")
  return TimerTonePalette(canvas, onCanvas, card, onCard, ringAccent, ringTrack)
}

@Composable
fun CircularTimerRing(
  progress: Float,
  accentColor: Color,
  trackColor: Color,
  diameter: Dp,
  strokeWidth: Dp = 14.dp,
  modifier: Modifier = Modifier,
  content: @Composable BoxScope.() -> Unit
) {
  val sweepDegrees = timerSweepAngleDegrees(progress)
  Box(
    modifier = modifier.size(diameter),
    contentAlignment = Alignment.Center
  ) {
    Canvas(modifier = Modifier.fillMaxSize()) {
      val strokePx = strokeWidth.toPx()
      val inset = strokePx / 2f
      val arcSize = Size(
        width = (size.width - strokePx).coerceAtLeast(0f),
        height = (size.height - strokePx).coerceAtLeast(0f)
      )
      val strokeStyle = Stroke(width = strokePx, cap = StrokeCap.Round)
      drawArc(
        color = trackColor,
        startAngle = 0f,
        sweepAngle = 360f,
        useCenter = false,
        topLeft = Offset(inset, inset),
        size = arcSize,
        style = strokeStyle
      )
      if (sweepDegrees > 0f) {
        drawArc(
          color = accentColor,
          startAngle = -90f,
          sweepAngle = sweepDegrees,
          useCenter = false,
          topLeft = Offset(inset, inset),
          size = arcSize,
          style = strokeStyle
        )
      }
    }
    Box(
      modifier = Modifier.fillMaxSize().padding(strokeWidth + 8.dp),
      contentAlignment = Alignment.Center,
      content = content
    )
  }
}

@Composable
internal fun primaryTimerButtonColors(palette: TimerTonePalette) =
  ButtonDefaults.buttonColors(containerColor = palette.onCanvasColor, contentColor = palette.canvasColor)

@Composable
internal fun tonalTimerButtonColors(palette: TimerTonePalette) =
  ButtonDefaults.filledTonalButtonColors(containerColor = palette.onCanvasColor.copy(alpha = 0.16f), contentColor = palette.onCanvasColor)

@Composable
internal fun textTimerButtonColors(palette: TimerTonePalette) =
  ButtonDefaults.textButtonColors(contentColor = palette.onCanvasColor.copy(alpha = 0.88f))

@Composable
internal fun FullScreenClockCard(
  tone: TimerVisualTone,
  palette: TimerTonePalette,
  badgeText: String,
  stageTitle: String,
  displaySeconds: Int,
  progress: Float,
  countdownBannerSeconds: Int?,
  counter: TimerCounterDisplay?,
  rightFooter: String?,
  activeMovementLines: List<String> = emptyList(),
  nextMovementLines: List<String> = emptyList()
) {
  BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    val isCompact = maxHeight < 410.dp || activeMovementLines.isNotEmpty()
    val targetRing = if (counter != null) 204.dp else 218.dp
    val movementExtra = if (activeMovementLines.isNotEmpty() || nextMovementLines.isNotEmpty()) 84.dp else 0.dp
    val reserved = (if (counter != null) (if (isCompact) 180.dp else 196.dp) else (if (isCompact) 114.dp else 130.dp)) + movementExtra
    val ringDiameter = (maxHeight - reserved).coerceIn(118.dp, targetRing)
    val ringStroke = if (ringDiameter < 164.dp) 12.dp else 14.dp
    val counterSize = when {
      ringDiameter < 164.dp -> 32.sp
      counter != null && counter.value.length >= 6 -> 38.sp
      else -> 44.sp
    }

    Surface(
      color = palette.cardColor, contentColor = palette.onCardColor,
      shape = RoundedCornerShape(32.dp), tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()
    ) {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = if (isCompact) 16.dp else 24.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp)
      ) {
        ClockCardBadgeRow(badgeText, countdownBannerSeconds, palette)
        Text(stageTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (counter != null) {
          Text(
            text = formatSecondsShort(displaySeconds),
            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black,
            fontSize = if (isCompact) 54.sp else 64.sp, maxLines = 1, softWrap = false
          )
        }
        CircularTimerRing(progress = progress, accentColor = palette.ringAccentColor, trackColor = palette.ringTrackColor, diameter = ringDiameter, strokeWidth = ringStroke) {
          CircularRingInnerContent(
            tone = tone, palette = palette, counter = counter, displaySeconds = displaySeconds,
            counterFontSize = counterSize, centeredTimeFontSize = if (ringDiameter < 176.dp) 44.sp else 56.sp
          )
        }
        if (activeMovementLines.isNotEmpty() || nextMovementLines.isNotEmpty()) {
          ClockMovementPreviewCard(palette, activeMovementLines, nextMovementLines)
        }
        rightFooter?.let {
          Text(it, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.onCardColor.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }
}

@Composable
private fun ClockMovementPreviewCard(
  palette: TimerTonePalette,
  activeMovementLines: List<String>,
  nextMovementLines: List<String>
) {
  Surface(
    color = palette.onCardColor.copy(alpha = 0.12f),
    shape = RoundedCornerShape(16.dp),
    modifier = Modifier.fillMaxWidth()
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      activeMovementLines.forEach { line ->
        Text(line, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = palette.onCardColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      if (nextMovementLines.isNotEmpty()) {
        Text(
          text = "Next: ${nextMovementLines.joinToString(" + ")}",
          fontSize = 12.sp,
          fontWeight = FontWeight.Medium,
          color = palette.onCardColor.copy(alpha = 0.78f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
    }
  }
}

@Composable
private fun CircularRingInnerContent(
  tone: TimerVisualTone,
  palette: TimerTonePalette,
  counter: TimerCounterDisplay?,
  displaySeconds: Int,
  counterFontSize: TextUnit,
  centeredTimeFontSize: TextUnit
) {
  val sublabelColor = palette.onCardColor.copy(alpha = 0.78f)
  Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    if (counter != null) {
      Text(counter.label, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp, color = sublabelColor, maxLines = 1, softWrap = false)
      Text(counter.value, fontSize = counterFontSize, fontWeight = FontWeight.Black, color = palette.onCardColor, maxLines = 1, softWrap = false)
    } else {
      val status = when (tone) {
        TimerVisualTone.COMPLETE -> "DONE"
        TimerVisualTone.PREP -> "GET READY"
        else -> "REST"
      }
      Text(formatSecondsShort(displaySeconds), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Black, fontSize = centeredTimeFontSize, color = palette.onCardColor, maxLines = 1, softWrap = false)
      Text(status, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp, color = sublabelColor, maxLines = 1, softWrap = false)
    }
  }
}

@Composable
private fun ClockCardBadgeRow(badgeText: String, countdownBannerSeconds: Int?, palette: TimerTonePalette) {
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Surface(shape = CircleShape, color = palette.onCardColor.copy(alpha = 0.16f), contentColor = palette.onCardColor) {
      Text(badgeText, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
    }
    countdownBannerSeconds?.let { sec ->
      Surface(shape = CircleShape, color = TimerVisualTheme.CountdownPillContainerColor, contentColor = TimerVisualTheme.CountdownPillContentColor) {
        Text("COUNTDOWN: ${sec}s", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
      }
    }
  }
}
