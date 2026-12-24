package com.cyril.workouttracker.ui.train

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.i18n.tr
import kotlin.math.roundToInt

@Composable
private fun rpeEffortLabel(rpe: Int): String = when (rpe) {
  in 1..2 -> tr("Very Easy", "Sehr leicht")
  in 3..4 -> tr("Easy", "Leicht")
  in 5..6 -> tr("Moderate", "Mittel")
  in 7..8 -> tr("Hard", "Hart")
  9 -> tr("Very Hard", "Sehr hart")
  else -> tr("Max Effort", "Maximum")
}

@Composable
fun SessionRpeSlider(
  rpe: Int,
  onRpeChange: (Int) -> Unit,
  modifier: Modifier = Modifier
) {
  val cs = MaterialTheme.colorScheme
  val clamped = rpe.coerceIn(WorkoutSession.MIN_RPE, WorkoutSession.MAX_RPE)

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Column {
        Text(
          text = tr("Perceived Effort (RPE)", "Anstrengung (RPE)"),
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold
        )
        Text(
          text = rpeEffortLabel(clamped),
          style = MaterialTheme.typography.bodySmall,
          color = cs.onSurfaceVariant
        )
      }
      Surface(color = cs.secondaryContainer, shape = CircleShape) {
        Text(
          text = "$clamped / 10",
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.Bold,
          color = cs.onSecondaryContainer,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
      }
    }
    Slider(
      value = clamped.toFloat(),
      onValueChange = { onRpeChange(it.roundToInt().coerceIn(WorkoutSession.MIN_RPE, WorkoutSession.MAX_RPE)) },
      valueRange = WorkoutSession.MIN_RPE.toFloat()..WorkoutSession.MAX_RPE.toFloat(),
      steps = WorkoutSession.MAX_RPE - WorkoutSession.MIN_RPE - 1,
      modifier = Modifier.fillMaxWidth()
    )
  }
}

@Composable
fun SaveSessionRpeDialog(
  onDismiss: () -> Unit,
  onConfirm: (Int) -> Unit
) {
  var rpe by remember { mutableIntStateOf(WorkoutSession.DEFAULT_RPE) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(tr("Rate Session Effort", "Anstrengung bewerten"), fontWeight = FontWeight.Bold) },
    text = { SessionRpeSlider(rpe = rpe, onRpeChange = { rpe = it }) },
    dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel", "Abbrechen")) } },
    confirmButton = {
      Button(onClick = { onConfirm(rpe) }, shape = CircleShape) {
        Text(tr("Save", "Speichern"), fontWeight = FontWeight.Bold)
      }
    }
  )
}
