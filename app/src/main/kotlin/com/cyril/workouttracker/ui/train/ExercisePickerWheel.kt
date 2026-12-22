package com.cyril.workouttracker.ui.train

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CatalogExercise
import com.cyril.workouttracker.data.ExerciseCatalog
import com.cyril.workouttracker.i18n.tr
import kotlinx.coroutines.launch

/**
 * Searchable text field paired with a snapping vertical scroll wheel (~132dp, 3 visible rows,
 * centered tonal highlight band) plus a "+ Create" fallback when no exact match exists.
 */
@Composable
internal fun ExercisePickerWheel(
  catalog: List<CatalogExercise>,
  query: String,
  onQueryChange: (String) -> Unit,
  onSelect: (CatalogExercise) -> Unit,
  label: String = "Exercise Name",
  modifier: Modifier = Modifier
) {
  var filterText by remember { mutableStateOf("") }
  LaunchedEffect(query) { if (query.isEmpty()) filterText = "" }
  val filtered = remember(catalog, filterText) { ExerciseCatalog.filterCatalog(catalog, filterText) }
  val cleanQueryKey = remember(query) { ExerciseCatalog.canonicalExerciseKey(query) }
  val hasExactMatch = remember(catalog, cleanQueryKey) {
    cleanQueryKey.isNotEmpty() && catalog.any { it.key == cleanQueryKey }
  }
  val listState = rememberLazyListState()
  val scope = rememberCoroutineScope()
  var userScrolled by remember { mutableStateOf(false) }
  var programmaticScroll by remember { mutableStateOf(false) }

  fun launchProgrammaticScroll(block: suspend () -> Unit) {
    userScrolled = false
    scope.launch {
      programmaticScroll = true
      try {
        block()
      } finally {
        programmaticScroll = false
      }
    }
  }

  val centerIndex by remember { derivedStateOf { findCenterIndex(listState.layoutInfo) } }

  LaunchedEffect(listState.isScrollInProgress) {
    if (listState.isScrollInProgress) {
      if (!programmaticScroll) userScrolled = true
    } else {
      if (userScrolled && !programmaticScroll) {
        filtered.getOrNull(centerIndex)?.let(onSelect)
      }
      userScrolled = false
      programmaticScroll = false
    }
  }

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    OutlinedTextField(
      value = query,
      onValueChange = { next ->
        filterText = next
        onQueryChange(next)
        launchProgrammaticScroll { listState.scrollToItem(0) }
      },
      label = { Text(label, fontSize = 12.sp) },
      singleLine = true,
      shape = RoundedCornerShape(12.dp),
      modifier = Modifier.fillMaxWidth()
    )

    if (filtered.isNotEmpty()) {
      ExerciseWheelViewport(
        filtered = filtered,
        listState = listState,
        centerIndex = centerIndex,
        onItemClick = { idx, item ->
          onSelect(item)
          launchProgrammaticScroll { listState.animateScrollToItem(idx) }
        }
      )
    }

    if (query.isNotBlank() && !hasExactMatch) {
      CreateExerciseHintChip(query = query)
    }
  }
}

private fun findCenterIndex(layout: androidx.compose.foundation.lazy.LazyListLayoutInfo): Int {
  if (layout.visibleItemsInfo.isEmpty()) return 0
  val mid = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
  return layout.visibleItemsInfo.minByOrNull { kotlin.math.abs((it.offset + it.size / 2) - mid) }?.index ?: 0
}

@Composable
private fun CreateExerciseHintChip(query: String) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.secondaryContainer, shape = CircleShape, modifier = Modifier.fillMaxWidth()) {
    Text(
      text = "${tr("+ Create", "+ Neu anlegen")} \"${query.trim()}\"",
      fontSize = 12.sp,
      fontWeight = FontWeight.SemiBold,
      color = cs.onSecondaryContainer,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
    )
  }
}

@Composable
private fun ExerciseWheelViewport(
  filtered: List<CatalogExercise>,
  listState: androidx.compose.foundation.lazy.LazyListState,
  centerIndex: Int,
  onItemClick: (Int, CatalogExercise) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val snapFling = rememberSnapFlingBehavior(lazyListState = listState)
  Box(
    modifier = Modifier.fillMaxWidth().height(132.dp),
    contentAlignment = Alignment.Center
  ) {
    Surface(
      color = cs.primaryContainer.copy(alpha = 0.45f),
      shape = RoundedCornerShape(12.dp),
      modifier = Modifier.fillMaxWidth().height(44.dp)
    ) {}

    LazyColumn(
      state = listState,
      flingBehavior = snapFling,
      contentPadding = PaddingValues(vertical = 44.dp),
      modifier = Modifier.fillMaxWidth().height(132.dp)
    ) {
      itemsIndexed(filtered, key = { _, item -> item.key }) { idx, item ->
        val isCentered = idx == centerIndex
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable { onItemClick(idx, item) }
            .padding(horizontal = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Text(
            text = item.displayName,
            fontSize = if (isCentered) 14.sp else 12.sp,
            fontWeight = if (isCentered) FontWeight.Bold else FontWeight.Normal,
            color = if (isCentered) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.72f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
          )
          Text(
            text = shortKindTag(item.lastKind),
            fontSize = 10.sp,
            color = if (isCentered) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.6f)
          )
        }
      }
    }
  }
}

private fun shortKindTag(kind: BlockKind): String = when (kind) {
  BlockKind.STRENGTH -> "STR"
  BlockKind.PLYO -> "PLYO"
  BlockKind.INTERVAL -> "INT"
  BlockKind.SKILL_PREP -> "SKILL"
  BlockKind.WOD -> "WOD"
}
