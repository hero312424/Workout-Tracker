package com.cyril.workouttracker.ui.train

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.i18n.tr

private val TRACK_SEGMENT_WIDTH = 38.dp
private val TRACK_HEIGHT = 34.dp
private val TRACK_PADDING = 2.dp
private val THUMB_HEIGHT = TRACK_HEIGHT - TRACK_PADDING * 2
private val SIGNAL_ORDER = listOf(
  ProgressionSignal.MINUS,
  ProgressionSignal.EQUAL,
  ProgressionSignal.PLUS
)

private data class SignalSegmentStyle(
  val symbol: String,
  val containerColor: Color,
  val contentColor: Color,
  val description: String
)

@Composable
private fun signalSegmentStyle(signal: ProgressionSignal): SignalSegmentStyle {
  val cs = MaterialTheme.colorScheme
  return when (signal) {
    ProgressionSignal.MINUS -> SignalSegmentStyle("−", cs.tertiaryContainer, cs.onTertiaryContainer, tr("Next session: less", "Nächste Einheit: weniger"))
    ProgressionSignal.PLUS -> SignalSegmentStyle("+", cs.primaryContainer, cs.onPrimaryContainer, tr("Next session: more", "Nächste Einheit: mehr"))
    ProgressionSignal.EQUAL, ProgressionSignal.NONE ->
      SignalSegmentStyle("=", cs.secondaryContainer, cs.onSecondaryContainer, tr("Next session: same", "Nächste Einheit: gleich"))
  }
}

@Composable
fun ProgressionSignalSelector(
  selected: ProgressionSignal,
  onSelect: (ProgressionSignal) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val currentSelected by rememberUpdatedState(selected)
  val currentOnSelect by rememberUpdatedState(onSelect)
  val activeIndex = SIGNAL_ORDER.indexOf(selected).takeIf { it >= 0 } ?: 1
  val totalWidthDp = TRACK_SEGMENT_WIDTH * SIGNAL_ORDER.size
  val totalWidthPx = with(LocalDensity.current) { totalWidthDp.toPx() }
  val thumbOffsetX by animateDpAsState(
    targetValue = TRACK_SEGMENT_WIDTH * activeIndex,
    animationSpec = tween(durationMillis = 160),
    label = "signalThumbOffset"
  )
  val thumbColor by animateColorAsState(
    targetValue = signalSegmentStyle(SIGNAL_ORDER[activeIndex]).containerColor,
    animationSpec = tween(durationMillis = 160),
    label = "signalThumbColor"
  )

  fun signalForX(xPx: Float): ProgressionSignal {
    if (totalWidthPx <= 0f) return ProgressionSignal.EQUAL
    val idx = ((xPx.coerceIn(0f, totalWidthPx) / totalWidthPx) * SIGNAL_ORDER.size).toInt().coerceIn(0, SIGNAL_ORDER.lastIndex)
    return SIGNAL_ORDER[idx]
  }

  Box(
    modifier = Modifier
      .width(totalWidthDp + TRACK_PADDING * 2)
      .height(TRACK_HEIGHT)
      .clip(CircleShape)
      .background(cs.surfaceContainerLowest)
      .padding(TRACK_PADDING)
      .pointerInput(totalWidthPx) {
        detectHorizontalDragGestures(
          onDragStart = { offset ->
            val next = signalForX(offset.x)
            if (next != currentSelected) currentOnSelect(next)
          },
          onHorizontalDrag = { change, _ ->
            change.consume()
            val next = signalForX(change.position.x)
            if (next != currentSelected) currentOnSelect(next)
          }
        )
      }
  ) {
    Box(
      modifier = Modifier
        .offset(x = thumbOffsetX)
        .width(TRACK_SEGMENT_WIDTH)
        .height(THUMB_HEIGHT)
        .clip(CircleShape)
        .background(thumbColor)
    )
    Row(modifier = Modifier.width(totalWidthDp).fillMaxHeight()) {
      SIGNAL_ORDER.forEachIndexed { idx, sig ->
        ProgressionSignalSegment(
          style = signalSegmentStyle(sig),
          isSelected = idx == activeIndex,
          onClick = { onSelect(sig) }
        )
      }
    }
  }
}

@Composable
private fun ProgressionSignalSegment(
  style: SignalSegmentStyle,
  isSelected: Boolean,
  onClick: () -> Unit
) {
  val textColor = if (isSelected) style.contentColor else MaterialTheme.colorScheme.onSurfaceVariant
  Box(
    modifier = Modifier
      .width(TRACK_SEGMENT_WIDTH)
      .fillMaxHeight()
      .semantics {
        contentDescription = style.description
        semanticsSelected = isSelected
      }
      .clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        role = Role.RadioButton,
        onClick = onClick
      ),
    contentAlignment = Alignment.Center
  ) {
    Text(text = style.symbol, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = textColor)
  }
}

@Composable
internal fun PreviousNoteCaption(previousNote: String) {
  if (previousNote.isBlank()) return
  Text(
    text = "${tr("Last session", "Letzte Einheit")}: $previousNote",
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = 3,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.padding(horizontal = 4.dp)
  )
}
