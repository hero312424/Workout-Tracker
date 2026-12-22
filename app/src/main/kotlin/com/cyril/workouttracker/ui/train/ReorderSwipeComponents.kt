package com.cyril.workouttracker.ui.train

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.i18n.tr

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwipeActionRow(
  onSwipeLeftDelete: () -> Unit,
  onSwipeRightArchive: (() -> Unit)? = null,
  rightActionLabel: String = "Archive",
  cornerRadius: Dp = 16.dp,
  modifier: Modifier = Modifier,
  content: @Composable RowScope.() -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val dismissState = rememberSwipeToDismissBoxState()
  val latestDelete by rememberUpdatedState(onSwipeLeftDelete)
  val latestArchive by rememberUpdatedState(onSwipeRightArchive)

  LaunchedEffect(dismissState.currentValue) {
    when (dismissState.currentValue) {
      SwipeToDismissBoxValue.EndToStart -> {
        latestDelete()
        dismissState.snapTo(SwipeToDismissBoxValue.Settled)
      }
      SwipeToDismissBoxValue.StartToEnd -> {
        latestArchive?.invoke()
        dismissState.snapTo(SwipeToDismissBoxValue.Settled)
      }
      SwipeToDismissBoxValue.Settled -> Unit
    }
  }

  SwipeToDismissBox(
    state = dismissState,
    modifier = modifier,
    enableDismissFromStartToEnd = onSwipeRightArchive != null,
    enableDismissFromEndToStart = true,
    backgroundContent = {
      val direction = dismissState.dismissDirection
      val (bgColor, fgColor, label, alignment) = when (direction) {
        SwipeToDismissBoxValue.EndToStart -> Quad(cs.errorContainer, cs.onErrorContainer, tr("Delete", "Löschen"), Alignment.CenterEnd)
        SwipeToDismissBoxValue.StartToEnd -> Quad(cs.tertiaryContainer, cs.onTertiaryContainer, rightActionLabel, Alignment.CenterStart)
        SwipeToDismissBoxValue.Settled -> Quad(Color.Transparent, Color.Transparent, "", Alignment.Center)
      }
      Box(
        modifier = Modifier
          .fillMaxSize()
          .clip(RoundedCornerShape(cornerRadius))
          .background(bgColor)
          .padding(horizontal = 18.dp),
        contentAlignment = alignment
      ) {
        if (label.isNotEmpty()) {
          Text(label, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = fgColor)
        }
      }
    },
    content = content
  )
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

/**
 * Compact drag handle supporting vertical drag-and-drop swapping inside a list.
 */
@Composable
internal fun DragReorderHandle(
  index: Int,
  itemCount: Int,
  stepHeightDp: Dp = 54.dp,
  onMove: (from: Int, to: Int) -> Unit,
  onDragOffsetChanged: (Float) -> Unit = {},
  modifier: Modifier = Modifier
) {
  val cs = MaterialTheme.colorScheme
  val stepPx = with(LocalDensity.current) { stepHeightDp.toPx() }.coerceAtLeast(24f)
  val latestIndex by rememberUpdatedState(index)
  val latestCount by rememberUpdatedState(itemCount)
  val latestOnMove by rememberUpdatedState(onMove)
  val latestOnDragOffset by rememberUpdatedState(onDragOffsetChanged)
  var activeIndex by remember { mutableIntStateOf(index) }
  var accumY by remember { mutableFloatStateOf(0f) }

  Box(
    modifier = modifier
      .pointerInput(Unit) {
        detectVerticalDragGestures(
          onDragStart = {
            activeIndex = latestIndex
            accumY = 0f
            latestOnDragOffset(0f)
          },
          onVerticalDrag = { change, dragAmount ->
            change.consume()
            accumY += dragAmount
            while (accumY >= stepPx && activeIndex < latestCount - 1) {
              val next = activeIndex + 1
              latestOnMove(activeIndex, next)
              activeIndex = next
              accumY -= stepPx
            }
            while (accumY <= -stepPx && activeIndex > 0) {
              val prev = activeIndex - 1
              latestOnMove(activeIndex, prev)
              activeIndex = prev
              accumY += stepPx
            }
            latestOnDragOffset(accumY.coerceIn(-stepPx, stepPx))
          },
          onDragEnd = {
            accumY = 0f
            latestOnDragOffset(0f)
          },
          onDragCancel = {
            accumY = 0f
            latestOnDragOffset(0f)
          }
        )
      }
      .padding(horizontal = 8.dp, vertical = 6.dp),
    contentAlignment = Alignment.Center
  ) {
    Text(
      text = "☰",
      fontSize = 15.sp,
      fontWeight = FontWeight.Bold,
      color = cs.onSurfaceVariant
    )
  }
}

@Composable
internal fun TrainReorderDraftRow(
  draft: DraftEntryInput,
  index: Int,
  totalCount: Int,
  onMove: (Int, Int) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var dragOffsetY by remember { mutableFloatStateOf(0f) }
  Surface(
    color = cs.surfaceContainerHigh,
    shape = RoundedCornerShape(16.dp),
    modifier = Modifier.fillMaxWidth().graphicsLayer { translationY = dragOffsetY }
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      DragReorderHandle(
        index = index,
        itemCount = totalCount,
        stepHeightDp = 50.dp,
        onMove = onMove,
        onDragOffsetChanged = { dragOffsetY = it }
      )
      Text(
        text = draft.exerciseName.ifBlank { tr("Untitled", "Ohne Titel") },
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f)
      )
      Text(draft.kind.name, fontSize = 10.sp, color = cs.onSurfaceVariant)
    }
  }
}
