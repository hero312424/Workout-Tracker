package com.cyril.workouttracker.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.AppViewModel
import com.cyril.workouttracker.data.CatalogExercise
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.ExerciseCatalog
import com.cyril.workouttracker.data.ExerciseProgressionAnalyzer
import com.cyril.workouttracker.data.ExerciseProgressionSummary
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.timer.RoundSplits
import com.cyril.workouttracker.hr.HrZone
import com.cyril.workouttracker.i18n.AppLanguage
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.localizeTemplateDisplayTitle
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.ui.theme.AppIcons
import com.cyril.workouttracker.ui.train.SessionRpeSlider
import com.cyril.workouttracker.ui.train.DraftEntryFieldsEditor
import com.cyril.workouttracker.ui.train.TonalSignalBadge

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(viewModel: AppViewModel) {
  val cs = MaterialTheme.colorScheme
  val lang = LocalAppLanguage.current
  val appState by viewModel.appState.collectAsState()
  var searchQuery by remember { mutableStateOf("") }
  var editingSession by remember { mutableStateOf<WorkoutSession?>(null) }
  var inspectingProgressionSummary by remember { mutableStateOf<ExerciseProgressionSummary?>(null) }

  val matchedProgression = remember(appState.sessions, searchQuery) {
    ExerciseProgressionAnalyzer.analyzeForSearchQuery(appState.sessions, searchQuery)
  }
  val filteredSessions = remember(appState.sessions, searchQuery, lang) {
    filterHistorySessions(appState.sessions, searchQuery, lang)
  }

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    item {
      OutlinedTextField(
        value = searchQuery,
        onValueChange = { searchQuery = it },
        label = { Text(tr("Search exercise history (e.g. Squat, Intervals)", "Verlauf durchsuchen (z. B. Squat, Intervalle)")) },
        singleLine = true,
        shape = CircleShape,
        modifier = Modifier.fillMaxWidth()
      )
    }
    if (searchQuery.isNotBlank() && matchedProgression != null) {
      item(key = "matched_progression_sparkline") {
        ExerciseProgressionSparklineCard(
          summary = matchedProgression,
          showHeaderTitle = true,
          onClick = { inspectingProgressionSummary = matchedProgression }
        )
      }
    }
    if (filteredSessions.isEmpty()) {
      item { EmptyHistoryCard(searchQuery = searchQuery, hasBaselines = appState.latestByItem.isNotEmpty()) }
    } else {
      items(filteredSessions, key = { it.id }) { session ->
        SessionHistoryCard(
          session = session,
          onEdit = { editingSession = session },
          onDelete = { viewModel.deleteLoggedSession(session.id) }
        )
      }
    }
  }

  editingSession?.let { sessionToEdit ->
    val catalog = remember(appState.sessions, appState.templates, appState.seedBaselines) {
      ExerciseCatalog.buildCatalog(appState)
    }
    ModalBottomSheet(onDismissRequest = { editingSession = null }, containerColor = cs.surfaceContainerLow) {
      SessionEditorSheetContent(
        session = sessionToEdit,
        catalog = catalog,
        onSave = { updatedTitle, updatedDrafts, updatedRpe ->
          viewModel.updateLoggedSession(sessionToEdit.id, updatedTitle, updatedDrafts, updatedRpe)
          editingSession = null
        },
        onCancel = { editingSession = null }
      )
    }
  }

  inspectingProgressionSummary?.let { summary ->
    ExerciseProgressionSheet(summary = summary, onDismiss = { inspectingProgressionSummary = null })
  }
}

private fun filterHistorySessions(
  sessions: List<WorkoutSession>,
  rawQuery: String,
  lang: AppLanguage
): List<WorkoutSession> {
  val q = rawQuery.trim()
  if (q.isEmpty()) return sessions
  return sessions.filter { session ->
    session.title.contains(q, ignoreCase = true) ||
      localizeTemplateDisplayTitle(session.title, lang).contains(q, ignoreCase = true) ||
      session.entries.any { entry ->
        entry.exerciseName.contains(q, ignoreCase = true) ||
          entry.difficultyNote.contains(q, ignoreCase = true) ||
          entry.wodConfig?.movements?.any { it.exerciseName.contains(q, ignoreCase = true) } == true
      }
  }
}

@Composable
private fun EmptyHistoryCard(searchQuery: String, hasBaselines: Boolean) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        text = if (searchQuery.isBlank()) tr("No logged workouts yet", "Noch keine gespeicherten Workouts") else tr("No matches for \"$searchQuery\"", "Keine Treffer für „$searchQuery“"),
        style = MaterialTheme.typography.titleSmall,
        color = cs.onSurfaceVariant
      )
      if (searchQuery.isBlank()) {
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = if (hasBaselines) {
            tr("Your Week A & Week B baselines are active in Train.", "Deine Woche-A- & Woche-B-Basiswerte sind unter Training aktiv.")
          } else {
            tr("Complete a workout in Train or link an encrypted .wtenc vault in Settings.", "Schließe ein Workout unter Training ab oder verknüpfe einen verschlüsselten .wtenc-Tresor in den Einstellungen.")
          },
          style = MaterialTheme.typography.bodySmall,
          color = cs.onSurfaceVariant
        )
      }
    }
  }
}

@Composable
private fun SessionHistoryCard(
  session: WorkoutSession,
  onEdit: () -> Unit,
  onDelete: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var confirmDelete by remember { mutableStateOf(false) }

  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(localizeTemplateDisplayTitle(session.title, LocalAppLanguage.current), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "${session.dateIso}  •  ${session.entries.size} ${tr("movement(s)", "Übung(en)")}",
              style = MaterialTheme.typography.bodySmall,
              color = cs.onSurfaceVariant
            )
            session.sessionRpe?.let { rpe ->
              Surface(color = cs.secondaryContainer, shape = CircleShape) {
                Text(
                  text = "RPE $rpe/10",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = cs.onSecondaryContainer,
                  modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
              }
            }
          }
        }
        if (!confirmDelete) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onEdit, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) {
              Text(tr("Edit", "Bearbeiten"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            TextButton(onClick = { confirmDelete = true }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp), modifier = Modifier.height(32.dp)) {
              Text(tr("Delete", "Löschen"), fontSize = 12.sp, color = cs.onSurfaceVariant)
            }
          }
        } else {
          Row {
            TextButton(onClick = { confirmDelete = false }) { Text(tr("Cancel", "Abbrechen"), fontSize = 12.sp) }
            TextButton(onClick = onDelete) { Text(tr("Confirm", "Bestätigen"), fontSize = 12.sp, color = cs.error, fontWeight = FontWeight.Bold) }
          }
        }
      }
      session.avgHrBpm?.let { avgHr ->
        SessionHrSummaryRow(avgHrBpm = avgHr, peakHrBpm = session.peakHrBpm, hrZoneSec = session.hrZoneSec)
      }
      session.entries.forEach { entry ->
        val summary = ExerciseProgressionAnalyzer.formatEntrySummary(entry, includeNote = true)
        Row(
          modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "${entry.exerciseName}  •  $summary",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurface,
            modifier = Modifier.weight(1f)
          )
          if (entry.progressionSignal != ProgressionSignal.NONE) {
            Spacer(modifier = Modifier.width(6.dp))
            TonalSignalBadge(signal = entry.progressionSignal)
          }
        }
        RoundSplits.historyLine(entry)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant) }
      }
    }
  }
}

private val HR_DISPLAY_ZONES = listOf(HrZone.Z1, HrZone.Z2, HrZone.Z3, HrZone.Z4, HrZone.Z5)

@Composable
private fun SessionHrSummaryRow(
  avgHrBpm: Int,
  peakHrBpm: Int?,
  hrZoneSec: List<Int>
) {
  val cs = MaterialTheme.colorScheme
  val headerText = if (peakHrBpm != null) tr("Avg $avgHrBpm · Peak $peakHrBpm bpm", "Ø $avgHrBpm · Max $peakHrBpm bpm") else tr("Avg $avgHrBpm bpm", "Ø $avgHrBpm bpm")
  val nonZeroZones = HR_DISPLAY_ZONES.mapIndexedNotNull { idx, zone ->
    val sec = hrZoneSec.getOrElse(idx) { 0 }.coerceAtLeast(0)
    if (sec > 0) zone to sec else null
  }

  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(AppIcons.Heart, contentDescription = tr("Heart rate summary", "Herzfrequenz-Übersicht"), tint = Color(HrZone.Z5.colorArgb), modifier = Modifier.size(13.dp))
        Text(headerText, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
      }
      if (nonZeroZones.isNotEmpty()) {
        Row(
          modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
          horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
          nonZeroZones.forEach { (zone, sec) ->
            Box(modifier = Modifier.weight(sec.toFloat()).fillMaxHeight().background(Color(zone.colorArgb)))
          }
        }
        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          nonZeroZones.forEach { (zone, sec) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Color(zone.colorArgb)))
              Text(
                text = "${zone.shortLabel} ${formatSecondsShort(sec)}",
                fontSize = 11.sp,
                color = cs.onSurfaceVariant
              )
            }
          }
        }
      }
    }
  }
}

private data class EditableSessionEntry(
  val key: String,
  val draft: DraftEntryInput
)

@Composable
private fun SessionEditorSheetContent(
  session: WorkoutSession,
  catalog: List<CatalogExercise>,
  onSave: (title: String, drafts: List<DraftEntryInput>, sessionRpe: Int?) -> Unit,
  onCancel: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var title by remember(session.id) { mutableStateOf(session.title) }
  var sessionRpe by remember(session.id) { mutableStateOf(session.sessionRpe) }
  var entries by remember(session.id) {
    mutableStateOf(session.entries.mapIndexed { idx, entry -> EditableSessionEntry("${idx}_${entry.itemId}", entry.toDraftEntryInput()) })
  }

  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
      Column(modifier = Modifier.weight(1f)) {
        Text(tr("Edit Session", "Einheit bearbeiten"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("${session.dateIso}  •  ${entries.size} ${tr("movement(s)", "Übung(en)")}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onCancel) { Text(tr("Cancel", "Abbrechen")) }
        Button(onClick = { onSave(title, entries.map { it.draft }, sessionRpe) }, enabled = entries.any { it.draft.exerciseName.isNotBlank() }, shape = CircleShape) {
          Text(tr("Save", "Speichern"), fontWeight = FontWeight.Bold)
        }
      }
    }
    OutlinedTextField(
      value = title, onValueChange = { title = it }, label = { Text(tr("Session Title", "Titel der Einheit")) },
      singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
    )
    sessionRpe?.let { rpe ->
      SessionRpeSlider(rpe = rpe, onRpeChange = { sessionRpe = it })
    } ?: TextButton(onClick = { sessionRpe = WorkoutSession.DEFAULT_RPE }, contentPadding = PaddingValues(0.dp)) {
      Text(tr("+ Add Session RPE", "+ Session-RPE hinzufügen"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      items(entries, key = { it.key }) { item ->
        EditableSessionEntryCard(
          draft = item.draft, catalog = catalog, canRemove = entries.size > 1,
          onUpdate = { updated -> entries = entries.map { if (it.key == item.key) it.copy(draft = updated) else it } },
          onRemove = { entries = entries.filterNot { it.key == item.key } }
        )
      }
    }
    Spacer(modifier = Modifier.height(16.dp))
  }
}

@Composable
private fun EditableSessionEntryCard(
  draft: DraftEntryInput,
  catalog: List<CatalogExercise>,
  canRemove: Boolean,
  onUpdate: (DraftEntryInput) -> Unit,
  onRemove: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = draft.exerciseName,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          modifier = Modifier.weight(1f)
        )
        if (canRemove) {
          TextButton(
            onClick = onRemove,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier.height(28.dp)
          ) {
            Text(tr("Remove", "Entfernen"), fontSize = 11.sp, color = cs.error)
          }
        }
      }
      DraftEntryFieldsEditor(
        draft = draft,
        onUpdate = onUpdate,
        markCompletedOnEdit = false,
        showDurationField = true,
        catalog = catalog
      )
    }
  }
}
