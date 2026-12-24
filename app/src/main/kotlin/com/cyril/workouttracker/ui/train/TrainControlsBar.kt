package com.cyril.workouttracker.ui.train

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CustomWorkoutMode
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.chipLabel
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.ui.theme.AppIcons
import java.util.UUID
import kotlin.math.abs

private sealed interface ModeSegment {
  val key: String
  data class BuiltIn(val mode: WorkoutTimeMode) : ModeSegment {
    override val key: String = "builtin_${mode.name}"
  }
  data class Custom(val mode: CustomWorkoutMode) : ModeSegment {
    override val key: String = "custom_${mode.id}"
  }
}

private val CUSTOM_MODE_KIND_ORDER = listOf(
  BlockKind.SKILL_PREP,
  BlockKind.PLYO,
  BlockKind.STRENGTH,
  BlockKind.INTERVAL,
  BlockKind.WOD
)

private val CUSTOM_MODE_SET_OPTIONS = listOf(
  SetMode.NORMAL to "Normal",
  SetMode.DENSE to "Dense",
  SetMode.THREE_X_MAX to "3×Max"
)

@Composable
internal fun TrainListControlsRow(
  showModeTrack: Boolean,
  availableTimeModes: List<WorkoutTimeMode>,
  effectiveTimeMode: WorkoutTimeMode,
  availableCustomModes: List<CustomWorkoutMode>,
  effectiveCustomMode: CustomWorkoutMode?,
  showAddCustomMode: Boolean,
  showReorderToggle: Boolean,
  isReordering: Boolean,
  onSelectTimeMode: (WorkoutTimeMode) -> Unit,
  onSelectCustomMode: (CustomWorkoutMode) -> Unit,
  onAddCustomMode: () -> Unit,
  onManageCustomMode: (CustomWorkoutMode) -> Unit,
  onToggleReorder: () -> Unit
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp)
  ) {
    if (showModeTrack) {
      SlidingWorkoutModeTrack(
        availableTimeModes = availableTimeModes,
        effectiveTimeMode = effectiveTimeMode,
        availableCustomModes = availableCustomModes,
        effectiveCustomMode = effectiveCustomMode,
        onSelectTimeMode = onSelectTimeMode,
        onSelectCustomMode = onSelectCustomMode,
        onManageCustomMode = onManageCustomMode,
        modifier = Modifier.weight(1f)
      )
    } else {
      Spacer(modifier = Modifier.weight(1f))
    }
    if (showAddCustomMode) {
      ControlsIconToggleButton(AppIcons.Plus, tr("Add custom mode", "Eigenen Modus hinzufügen"), false, onAddCustomMode)
    }
    if (showReorderToggle) {
      ControlsIconToggleButton(AppIcons.Wrench, tr("Reorder", "Sortieren"), isReordering, onToggleReorder)
    }
  }
}

@Composable
internal fun ControlsIconToggleButton(
  icon: ImageVector,
  contentDescription: String,
  active: Boolean,
  onClick: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(
    onClick = onClick,
    shape = CircleShape,
    color = if (active) cs.primaryContainer else cs.surfaceContainerHigh,
    contentColor = if (active) cs.primary else cs.onSurfaceVariant,
    modifier = Modifier.size(40.dp)
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(imageVector = icon, contentDescription = contentDescription, modifier = Modifier.size(18.dp))
    }
  }
}

internal data class SlidingPillSegment(
  val key: String,
  val label: String,
  val muted: Boolean = false
)

internal fun resolveSlidingSegmentKey(
  xPx: Float,
  totalWidthPx: Int,
  keys: List<String>,
  bounds: Map<String, Pair<Float, Float>>
): String? {
  if (totalWidthPx <= 0 || keys.isEmpty()) return null
  val clamped = xPx.coerceIn(0f, totalWidthPx.toFloat())
  return keys.firstOrNull { key ->
    val b = bounds[key] ?: return@firstOrNull false
    clamped >= b.first && clamped <= b.first + b.second
  } ?: keys.minByOrNull { key ->
    val b = bounds[key] ?: return@minByOrNull Float.MAX_VALUE
    abs(clamped - (b.first + b.second / 2f))
  }
}

@Composable
internal fun SlidingPillTrack(
  segments: List<SlidingPillSegment>,
  activeKey: String,
  onSelect: (String) -> Unit,
  modifier: Modifier = Modifier,
  scrollable: Boolean = false,
  horizontalPadding: Dp = 12.dp,
  onLongClick: ((String) -> Unit)? = null
) {
  val cs = MaterialTheme.colorScheme
  val density = LocalDensity.current
  val keys = remember(segments) { segments.map { it.key } }
  val bounds = remember { mutableStateMapOf<String, Pair<Float, Float>>() }
  val scrollState = rememberScrollState()
  var viewportWidthPx by remember { mutableIntStateOf(0) }
  var draggingKey by remember { mutableStateOf<String?>(null) }
  val targetKey = draggingKey ?: activeKey
  val targetBounds = bounds[targetKey] ?: bounds[activeKey]
  if (scrollable) {
    LaunchedEffect(targetKey, targetBounds, viewportWidthPx) {
      val (start, width) = targetBounds ?: return@LaunchedEffect
      if (viewportWidthPx <= 0) return@LaunchedEffect
      val left = start.toInt(); val right = (start + width).toInt()
      if (left < scrollState.value) scrollState.animateScrollTo(left.coerceAtLeast(0))
      else if (right > scrollState.value + viewportWidthPx) scrollState.animateScrollTo((right - viewportWidthPx).coerceAtLeast(0))
    }
  }
  val thumbOffsetDp by animateDpAsState(with(density) { (targetBounds?.first ?: 0f).toDp() }, spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy), label = "pillThumbOffset")
  val thumbWidthDp by animateDpAsState(with(density) { (targetBounds?.second ?: 0f).toDp() }, spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy), label = "pillThumbWidth")
  Surface(shape = CircleShape, color = cs.surfaceContainerHigh, modifier = modifier.height(40.dp).onSizeChanged { viewportWidthPx = it.width }) {
    val contentModifier = Modifier
      .fillMaxWidth()
      .let { if (scrollable) it.horizontalScroll(scrollState) else it }
      .padding(3.dp)
      .pointerInput(keys, activeKey, scrollable) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          val hit = resolveSlidingSegmentKey(down.position.x.coerceIn(0f, size.width.toFloat()), size.width, keys, bounds)
          if (scrollable && scrollState.maxValue > 0 && hit != activeKey) return@awaitEachGesture
          val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() } ?: return@awaitEachGesture
          draggingKey = resolveSlidingSegmentKey(drag.position.x.coerceIn(0f, size.width.toFloat()), size.width, keys, bounds)
          var pointer = drag
          while (pointer.pressed) {
            val event = awaitPointerEvent()
            val next = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!next.pressed) break
            next.consume()
            draggingKey = resolveSlidingSegmentKey(next.position.x.coerceIn(0f, size.width.toFloat()), size.width, keys, bounds)
            pointer = next
          }
          val chosen = draggingKey; draggingKey = null; if (chosen != null) onSelect(chosen)
        }
      }
    Box(modifier = contentModifier) {
      if (targetBounds != null && thumbWidthDp > 0.dp) {
        Box(Modifier.offset(x = thumbOffsetDp).width(thumbWidthDp).fillMaxHeight().clip(CircleShape).background(cs.primary))
      }
      SlidingPillLabelsRow(segments, targetKey, bounds, !scrollable, horizontalPadding, onSelect, onLongClick)
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SlidingPillLabelsRow(
  segments: List<SlidingPillSegment>,
  targetKey: String,
  bounds: MutableMap<String, Pair<Float, Float>>,
  equalWidth: Boolean,
  horizontalPadding: Dp,
  onSelect: (String) -> Unit,
  onLongClick: ((String) -> Unit)?
) {
  val cs = MaterialTheme.colorScheme
  Row(
    modifier = if (equalWidth) Modifier.fillMaxWidth() else Modifier,
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(2.dp)
  ) {
    segments.forEach { segment ->
      val isSelected = targetKey == segment.key
      val itemModifier = (if (equalWidth) Modifier.weight(1f) else Modifier)
        .fillMaxHeight()
        .clip(CircleShape)
        .onGloballyPositioned { coords -> bounds[segment.key] = coords.positionInParent().x to coords.size.width.toFloat() }
        .combinedClickable(
          onClick = { onSelect(segment.key) },
          onLongClick = onLongClick?.let { cb -> { cb(segment.key) } }
        )
        .padding(horizontal = horizontalPadding)
      Box(contentAlignment = Alignment.Center, modifier = itemModifier) {
        Text(
          text = segment.label,
          fontSize = 12.sp,
          fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
          color = when {
            isSelected -> cs.onPrimary
            segment.muted -> cs.onSurfaceVariant.copy(alpha = 0.55f)
            else -> cs.onSurfaceVariant
          },
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
    }
  }
}

@Composable
private fun SlidingWorkoutModeTrack(
  availableTimeModes: List<WorkoutTimeMode>,
  effectiveTimeMode: WorkoutTimeMode,
  availableCustomModes: List<CustomWorkoutMode>,
  effectiveCustomMode: CustomWorkoutMode?,
  onSelectTimeMode: (WorkoutTimeMode) -> Unit,
  onSelectCustomMode: (CustomWorkoutMode) -> Unit,
  onManageCustomMode: (CustomWorkoutMode) -> Unit,
  modifier: Modifier = Modifier
) {
  val lang = LocalAppLanguage.current
  val segments = remember(availableTimeModes, availableCustomModes) {
    availableTimeModes.map(ModeSegment::BuiltIn) + availableCustomModes.map(ModeSegment::Custom)
  }
  val pillSegments = remember(segments, lang) {
    segments.map { seg ->
      val label = when (seg) {
        is ModeSegment.BuiltIn -> seg.mode.chipLabel(lang)
        is ModeSegment.Custom -> seg.mode.name
      }
      SlidingPillSegment(seg.key, label)
    }
  }
  val activeKey = if (effectiveCustomMode != null) "custom_${effectiveCustomMode.id}" else "builtin_${effectiveTimeMode.name}"
  SlidingPillTrack(
    segments = pillSegments,
    activeKey = activeKey,
    onSelect = { key ->
      when (val seg = segments.firstOrNull { it.key == key }) {
        is ModeSegment.BuiltIn -> onSelectTimeMode(seg.mode)
        is ModeSegment.Custom -> onSelectCustomMode(seg.mode)
        null -> Unit
      }
    },
    modifier = modifier,
    scrollable = true,
    onLongClick = { key ->
      val custom = (segments.firstOrNull { it.key == key } as? ModeSegment.Custom)?.mode
      if (custom != null) onManageCustomMode(custom)
    }
  )
}

@Composable
internal fun CustomWorkoutModeDialog(
  existingMode: CustomWorkoutMode?,
  onDismiss: () -> Unit,
  onSave: (CustomWorkoutMode) -> Unit,
  onDelete: (String) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var name by remember(existingMode?.id) { mutableStateOf(existingMode?.name.orEmpty()) }
  var selectedKinds by remember(existingMode?.id) { mutableStateOf(existingMode?.kinds ?: setOf(BlockKind.STRENGTH)) }
  var selectedSetModes by remember(existingMode?.id) { mutableStateOf(existingMode?.strengthSetModes ?: SetMode.entries.toSet()) }
  var halveNormalSets by remember(existingMode?.id) { mutableStateOf(existingMode?.halveNormalSets ?: false) }
  val hasStrength = BlockKind.STRENGTH in selectedKinds
  val hasNormalStrength = hasStrength && SetMode.NORMAL in selectedSetModes
  val canSave = name.isNotBlank() && selectedKinds.isNotEmpty() && (!hasStrength || selectedSetModes.isNotEmpty())

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (existingMode == null) tr("Add Custom Mode", "Eigenen Modus erstellen") else tr("Edit Custom Mode", "Eigenen Modus bearbeiten")) },
    text = {
      Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          label = { Text(tr("Mode name", "Modusname")) },
          singleLine = true,
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.fillMaxWidth()
        )
        CustomModeFilterChips(
          selectedKinds = selectedKinds,
          selectedSetModes = selectedSetModes,
          halveNormalSets = halveNormalSets,
          onToggleKind = { k -> selectedKinds = if (k in selectedKinds) selectedKinds - k else selectedKinds + k },
          onToggleSetMode = { s -> selectedSetModes = if (s in selectedSetModes) selectedSetModes - s else selectedSetModes + s },
          onToggleHalve = { halveNormalSets = it }
        )
      }
    },
    confirmButton = {
      Button(
        enabled = canSave,
        onClick = {
          onSave(
            CustomWorkoutMode(
              id = existingMode?.id ?: "cm_${UUID.randomUUID().toString().take(8)}",
              name = name.trim(),
              kinds = selectedKinds,
              strengthSetModes = if (hasStrength) selectedSetModes else SetMode.entries.toSet(),
              halveNormalSets = hasNormalStrength && halveNormalSets,
              updatedAtEpochMs = System.currentTimeMillis()
            )
          )
        }
      ) { Text(tr("Save", "Speichern")) }
    },
    dismissButton = {
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (existingMode != null) {
          TextButton(onClick = { onDelete(existingMode.id) }) { Text(tr("Delete", "Löschen"), color = cs.error) }
        }
        TextButton(onClick = onDismiss) { Text(tr("Cancel", "Abbrechen")) }
      }
    }
  )
}

@Composable
private fun CustomModeFilterChips(
  selectedKinds: Set<BlockKind>,
  selectedSetModes: Set<SetMode>,
  halveNormalSets: Boolean,
  onToggleKind: (BlockKind) -> Unit,
  onToggleSetMode: (SetMode) -> Unit,
  onToggleHalve: (Boolean) -> Unit
) {
  val lang = LocalAppLanguage.current
  val cs = MaterialTheme.colorScheme
  val hasStrength = BlockKind.STRENGTH in selectedKinds
  val hasNormalStrength = hasStrength && SetMode.NORMAL in selectedSetModes
  Text(tr("Included blocks", "Enthaltene Blöcke"), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
  Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    CUSTOM_MODE_KIND_ORDER.forEach { kind ->
      FilterChip(
        selected = kind in selectedKinds,
        onClick = { onToggleKind(kind) },
        label = { Text(kind.chipLabel(lang), fontSize = 12.sp) },
        shape = CircleShape
      )
    }
  }
  if (hasStrength) {
    Text(tr("Strength set modes", "Kraft-Satzmodi"), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      CUSTOM_MODE_SET_OPTIONS.forEach { (setMode, label) ->
        FilterChip(
          selected = setMode in selectedSetModes,
          onClick = { onToggleSetMode(setMode) },
          label = { Text(label, fontSize = 12.sp) },
          shape = CircleShape
        )
      }
    }
  }
  if (hasNormalStrength) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Text(tr("½ sets for Normal Strength", "½ Sätze für Normale Kraft"), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
      Switch(checked = halveNormalSets, onCheckedChange = onToggleHalve)
    }
  }
}
