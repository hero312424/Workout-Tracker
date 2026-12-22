package com.cyril.workouttracker.ui.train

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.CatalogExercise
import com.cyril.workouttracker.data.DayTemplate
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.TemplateQuickImportParser
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.i18n.tr
import java.util.UUID

private val MANUAL_SETS_REGEX = Regex("^(\\d+)\\s*[×x]")
private val MANUAL_REPS_REGEX = Regex("[×x]\\s*(.+)$")

@Composable
internal fun TemplateEditorSheetContent(
  template: DayTemplate,
  catalog: List<CatalogExercise>,
  onSave: (DayTemplate) -> Unit,
  onCancel: () -> Unit
) {
  var title by remember { mutableStateOf(template.title) }
  var items by remember { mutableStateOf(template.items) }
  var archivedItems by remember { mutableStateOf(template.archivedItems) }
  var showArchived by remember { mutableStateOf(false) }
  var showBulkPaste by remember { mutableStateOf(false) }
  var bulkPasteText by remember { mutableStateOf("") }
  var editingKbIndex by remember { mutableStateOf<Int?>(null) }
  var undoRemoved by remember { mutableStateOf<Pair<Int, TemplateItem>?>(null) }

  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      Text(tr("Edit ${template.slotId}", "${template.slotId} bearbeiten"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
      Row {
        TextButton(onClick = onCancel) { Text(tr("Cancel", "Abbrechen")) }
        Button(
          onClick = { onSave(template.copy(title = title.ifBlank { template.title }, items = items, archivedItems = archivedItems)) },
          shape = CircleShape
        ) { Text(tr("Save", "Speichern"), fontWeight = FontWeight.Bold) }
      }
    }
    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(tr("Workout Title", "Workout-Titel")) }, singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth())
    undoRemoved?.let { (idx, removedItem) ->
      TemplateUndoBanner(removedItem.exerciseName) {
        items = items.toMutableList().apply { add(idx.coerceIn(0, size), removedItem) }
        undoRemoved = null
      }
    }
    TemplateAddExerciseCard(template.slotId, catalog, showBulkPaste, { showBulkPaste = !showBulkPaste }) { items = items + it }
    if (showBulkPaste) {
      BulkPasteTemplateSection(bulkPasteText, { bulkPasteText = it }) {
        items = items + TemplateQuickImportParser.parseLines(template.slotId, bulkPasteText)
        bulkPasteText = ""
      }
    }
    TemplateItemsLazyList(
      items = items,
      archivedItems = archivedItems,
      showArchived = showArchived,
      editingKbIndex = editingKbIndex,
      onToggleArchived = { showArchived = !showArchived },
      onToggleKb = { idx -> editingKbIndex = if (editingKbIndex == idx) null else idx },
      onMove = { from, to ->
        if (from in items.indices && to in items.indices) {
          items = items.toMutableList().apply { val m = removeAt(from); add(to, m) }
          editingKbIndex = null
        }
      },
      onArchive = { index, item ->
        items = items.filterIndexed { i, _ -> i != index }
        archivedItems = archivedItems + item
        editingKbIndex = null
      },
      onRemove = { index, item ->
        items = items.filterIndexed { i, _ -> i != index }
        undoRemoved = index to item
        editingKbIndex = null
      },
      onUpdateKbSwap = { index, kb ->
        items = items.mapIndexed { i, existing -> if (i == index) existing.copy(kbSwapName = kb) else existing }
      },
      onRestoreArchived = { arch ->
        archivedItems = archivedItems.filterNot { it.id == arch.id }
        items = items + arch
      },
      onDeleteArchived = { arch -> archivedItems = archivedItems.filterNot { it.id == arch.id } }
    )
    Spacer(modifier = Modifier.height(12.dp))
  }
}

@Composable
private fun TemplateUndoBanner(exerciseName: String, onUndo: () -> Unit) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.inverseSurface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
      Text(tr("Deleted $exerciseName", "$exerciseName gelöscht"), color = cs.inverseOnSurface, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      TextButton(onClick = onUndo) { Text(tr("Undo", "Rückgängig"), color = cs.inversePrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
    }
  }
}

@Composable
private fun TemplateItemsLazyList(
  items: List<TemplateItem>,
  archivedItems: List<TemplateItem>,
  showArchived: Boolean,
  editingKbIndex: Int?,
  onToggleArchived: () -> Unit,
  onToggleKb: (Int) -> Unit,
  onMove: (Int, Int) -> Unit,
  onArchive: (Int, TemplateItem) -> Unit,
  onRemove: (Int, TemplateItem) -> Unit,
  onUpdateKbSwap: (Int, String) -> Unit,
  onRestoreArchived: (TemplateItem) -> Unit,
  onDeleteArchived: (TemplateItem) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  LazyColumn(modifier = Modifier.fillMaxWidth().height(250.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    itemsIndexed(items, key = { _, it -> it.id }) { index, item ->
      TemplateItemEditorRow(
        item = item,
        index = index,
        totalCount = items.size,
        isEditingKb = editingKbIndex == index,
        onToggleKb = { onToggleKb(index) },
        onMove = onMove,
        onArchive = { onArchive(index, item) },
        onRemove = { onRemove(index, item) },
        onUpdateKbSwap = { onUpdateKbSwap(index, it) }
      )
    }
    if (archivedItems.isNotEmpty()) {
      item(key = "archived_header") {
        TextButton(onClick = onToggleArchived) {
          Text(if (showArchived) "▾ ${tr("Archived", "Archiviert")} (${archivedItems.size})" else "▸ ${tr("Archived", "Archiviert")} (${archivedItems.size})", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
      }
      if (showArchived) {
        items(archivedItems, key = { "arch_${it.id}" }) { arch ->
          Surface(color = cs.surfaceContainerHighest, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
              Text(arch.exerciseName, fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
              Row {
                TextButton(onClick = { onRestoreArchived(arch) }) { Text(tr("Restore", "Wiederherstellen"), fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                TextButton(onClick = { onDeleteArchived(arch) }) { Text("✕", fontSize = 11.sp, color = cs.error) }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun BulkPasteTemplateSection(text: String, onTextChange: (String) -> Unit, onAppend: () -> Unit) {
  OutlinedTextField(
    value = text,
    onValueChange = onTextChange,
    label = { Text(tr("Bulk Paste Lines (e.g. Squat — 5D ×3 @ 100)", "Mehrere Zeilen einfügen (z. B. Squat — 5D ×3 @ 100)")) },
    maxLines = 4,
    shape = RoundedCornerShape(12.dp),
    modifier = Modifier.fillMaxWidth()
  )
  if (text.isNotBlank()) {
    FilledTonalButton(onClick = onAppend, modifier = Modifier.fillMaxWidth(), shape = CircleShape) {
      Text(tr("+ Append Pasted Lines (${text.lines().count { it.isNotBlank() }})", "+ Zeilen übernehmen (${text.lines().count { it.isNotBlank() }})"))
    }
  }
}

@Composable
private fun TemplateAddExerciseCard(
  slotId: String,
  catalog: List<CatalogExercise>,
  showBulkPaste: Boolean,
  onToggleBulkPaste: () -> Unit,
  onAddItem: (TemplateItem) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var newItemName by remember { mutableStateOf("") }
  var newItemKind by remember { mutableStateOf(BlockKind.STRENGTH) }
  var newItemSetMode by remember { mutableStateOf(SetMode.NORMAL) }
  var newItemTarget by remember { mutableStateOf("") }
  var newItemKbSwap by remember { mutableStateOf("") }
  var newWodConfig by remember { mutableStateOf(WodConfig()) }
  var showPicker by remember { mutableStateOf(false) }

  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      TemplateAddCardHeader(
        showPickerButton = newItemKind != BlockKind.WOD,
        showPicker = showPicker,
        showBulkPaste = showBulkPaste,
        onTogglePicker = { showPicker = !showPicker },
        onToggleBulkPaste = onToggleBulkPaste
      )
      TemplateNewItemFields(
        catalog, showPicker, newItemName, newItemKind, newItemSetMode, newItemTarget, newItemKbSwap, newWodConfig,
        onNameChange = { newItemName = it },
        onPickCatalog = { picked ->
          newItemName = picked.displayName
          if (picked.lastKind != BlockKind.WOD) {
            newItemKind = picked.lastKind
            newItemSetMode = picked.lastSetMode
          }
        },
        onTargetChange = { newItemTarget = it },
        onSetModeChange = { newItemSetMode = it },
        onKbSwapChange = { newItemKbSwap = it },
        onWodConfigChange = { newWodConfig = it }
      )
      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        BlockKindChipRow(
          selected = newItemKind,
          labelFontSize = 11.sp,
          onSelect = {
            newItemKind = it
            if (it != BlockKind.STRENGTH) newItemSetMode = SetMode.NORMAL
          }
        )
        Button(
          onClick = {
            val resolvedName = newItemName.trim().ifEmpty { if (newItemKind == BlockKind.WOD) newWodConfig.format.chipLabel() else "" }
            val created = buildManualTemplateItem(
              slotId, resolvedName, newItemKind, newItemSetMode, newItemTarget, newItemKbSwap,
              if (newItemKind == BlockKind.WOD) newWodConfig.sanitized() else null
            ) ?: return@Button
            onAddItem(created)
            newItemName = ""
            newItemTarget = ""
            newItemKbSwap = ""
            newWodConfig = WodConfig()
          },
          enabled = newItemName.isNotBlank() || newItemKind == BlockKind.WOD,
          shape = CircleShape,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
          modifier = Modifier.height(34.dp)
        ) { Text(tr("+ Add", "+ Hinzufügen"), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
      }
    }
  }
}

@Composable
private fun TemplateAddCardHeader(
  showPickerButton: Boolean,
  showPicker: Boolean,
  showBulkPaste: Boolean,
  onTogglePicker: () -> Unit,
  onToggleBulkPaste: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
    Text(tr("Add Exercise / WOD", "Übung / WOD hinzufügen"), style = MaterialTheme.typography.labelLarge, color = cs.primary)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      if (showPickerButton) {
        TextButton(onClick = onTogglePicker, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp), modifier = Modifier.height(26.dp)) {
          Text(if (showPicker) tr("Hide Wheel", "Auswahl ausblenden") else tr("Pick Saved", "Gespeicherte wählen"), fontSize = 11.sp)
        }
      }
      TextButton(onClick = onToggleBulkPaste, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp), modifier = Modifier.height(26.dp)) {
        Text(if (showBulkPaste) tr("Hide Bulk", "Textblock ausblenden") else tr("Bulk Paste", "Mehrere einfügen"), fontSize = 11.sp)
      }
    }
  }
}

@Composable
private fun TemplateNewItemFields(
  catalog: List<CatalogExercise>,
  showPicker: Boolean,
  newItemName: String,
  newItemKind: BlockKind,
  newItemSetMode: SetMode,
  newItemTarget: String,
  newItemKbSwap: String,
  newWodConfig: WodConfig,
  onNameChange: (String) -> Unit,
  onPickCatalog: (CatalogExercise) -> Unit,
  onTargetChange: (String) -> Unit,
  onSetModeChange: (SetMode) -> Unit,
  onKbSwapChange: (String) -> Unit,
  onWodConfigChange: (WodConfig) -> Unit
) {
  if (showPicker && newItemKind != BlockKind.WOD) {
    ExercisePickerWheel(
      catalog = catalog,
      query = newItemName,
      onQueryChange = onNameChange,
      onSelect = onPickCatalog,
      label = tr("Search or pick exercise", "Übung suchen oder wählen")
    )
  } else {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      CompactField(if (newItemKind == BlockKind.WOD) tr("WOD Title", "WOD-Titel") else tr("Exercise / Interval Name", "Übung / Intervall-Name"), newItemName, KeyboardType.Text, onNameChange, Modifier.weight(1.4f))
      if (newItemKind != BlockKind.WOD) {
        CompactField(tr("Target (e.g. 2×10)", "Ziel (z. B. 2×10)"), newItemTarget, KeyboardType.Text, onTargetChange, Modifier.weight(0.9f))
      }
    }
  }
  if (newItemKind == BlockKind.WOD) {
    WodConfigEditor(wodConfig = newWodConfig, catalog = catalog, onChange = onWodConfigChange)
  } else if (newItemKind == BlockKind.STRENGTH) {
    SetModeSegmentedRow(selected = newItemSetMode, onSelect = onSetModeChange)
    if (newItemSetMode == SetMode.DENSE) {
      CompactField(tr("Quick KB Swap (optional, e.g. KB Swings)", "Quick-KB-Tausch (optional, z. B. KB Swings)"), newItemKbSwap, KeyboardType.Text, onKbSwapChange, Modifier.fillMaxWidth())
    }
  }
}

private fun buildManualTemplateItem(
  slotId: String,
  rawName: String,
  kind: BlockKind,
  setMode: SetMode,
  rawTarget: String,
  rawKbSwap: String,
  wodConfig: WodConfig? = null
): TemplateItem? {
  val cleanName = rawName.trim().ifEmpty { return null }
  val target = rawTarget.trim()
  val setsMatch = MANUAL_SETS_REGEX.find(target)
  val repsMatch = MANUAL_REPS_REGEX.find(target)
  val effectiveSetMode = if (kind == BlockKind.STRENGTH) setMode else SetMode.NORMAL
  return TemplateItem(
    id = "${slotId.lowercase()}_${TemplateQuickImportParser.slugify(cleanName)}_${UUID.randomUUID().toString().take(4)}",
    exerciseName = cleanName,
    kind = kind,
    defaultSetMode = effectiveSetMode,
    targetPrescription = when {
      kind == BlockKind.WOD -> wodConfig?.compactSummary().orEmpty()
      target.isNotBlank() -> target
      effectiveSetMode == SetMode.DENSE -> "5D"
      effectiveSetMode == SetMode.THREE_X_MAX -> "3×Max"
      else -> ""
    },
    defaultSets = when (effectiveSetMode) {
      SetMode.DENSE -> 5
      SetMode.THREE_X_MAX -> 3
      SetMode.NORMAL -> setsMatch?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(12)
    },
    defaultReps = when (effectiveSetMode) {
      SetMode.THREE_X_MAX -> repsMatch?.groupValues?.get(1)?.trim().orEmpty().ifBlank { "max" }
      else -> repsMatch?.groupValues?.get(1)?.trim().orEmpty()
    },
    kbSwapName = if (effectiveSetMode == SetMode.DENSE) rawKbSwap.trim() else "",
    wodConfig = if (kind == BlockKind.WOD) wodConfig else null
  )
}

@Composable
private fun TemplateItemEditorRow(
  item: TemplateItem,
  index: Int,
  totalCount: Int,
  isEditingKb: Boolean,
  onToggleKb: () -> Unit,
  onMove: (Int, Int) -> Unit,
  onArchive: () -> Unit,
  onRemove: () -> Unit,
  onUpdateKbSwap: (String) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var dragOffsetY by remember { mutableFloatStateOf(0f) }

  SwipeActionRow(
    onSwipeLeftDelete = onRemove,
    onSwipeRightArchive = onArchive,
    rightActionLabel = tr("Archive", "Archivieren"),
    cornerRadius = 12.dp,
    modifier = Modifier.graphicsLayer { translationY = dragOffsetY }
  ) {
    Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
      Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
          if (totalCount > 1) {
            DragReorderHandle(index = index, itemCount = totalCount, stepHeightDp = 54.dp, onMove = onMove, onDragOffsetChanged = { dragOffsetY = it })
          }
          Column(modifier = Modifier.weight(1f)) {
            Text(item.exerciseName, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val kbHint = if (item.kbSwapName.isNotBlank()) " → KB: ${item.kbSwapName}" else ""
            val modeTag = when (item.defaultSetMode) {
              SetMode.DENSE -> " • 5D"
              SetMode.THREE_X_MAX -> " • 3×Max"
              SetMode.NORMAL -> ""
            }
            val sub = if (item.kind == BlockKind.WOD) item.wodConfig?.compactSummary().orEmpty() else "${item.kind.name}$modeTag ${item.targetPrescription}$kbHint"
            Text(sub, fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          if (item.kind == BlockKind.STRENGTH && item.defaultSetMode == SetMode.DENSE) {
            TextButton(onClick = onToggleKb) { Text("KB", fontSize = 11.sp) }
          }
        }
        if (isEditingKb && item.defaultSetMode == SetMode.DENSE) {
          CompactField(
            label = tr("Quick KB Swap (blank = keep 5D un-swapped)", "Quick-KB-Tausch (leer = 5D unverändert)"),
            value = item.kbSwapName,
            keyboardType = KeyboardType.Text,
            onValueChange = onUpdateKbSwap,
            modifier = Modifier.fillMaxWidth()
          )
        }
      }
    }
  }
}
