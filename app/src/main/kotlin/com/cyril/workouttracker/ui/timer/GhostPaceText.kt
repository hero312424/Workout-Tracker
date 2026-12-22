package com.cyril.workouttracker.ui.timer

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.RoundSplits

/** Ahead/behind pill vs the best prior run of this WOD; shown only once a ghost exists and a round was tapped. */
@Composable
internal fun GhostPaceText(wod: ActiveTimerUiState.Wod, palette: TimerTonePalette, modifier: androidx.compose.ui.Modifier) {
  if (wod.ghostCumSec.isEmpty() || wod.roundCumSec.isEmpty()) return
  val delta = RoundSplits.ghostDeltaSec(wod.roundCumSec, wod.ghostCumSec)
  val beyond = wod.roundCumSec.size - wod.ghostCumSec.size
  val text = when {
    delta == null -> tr("Beyond ghost (+$beyond rd)", "Jenseits Ghost (+$beyond Rd)")
    delta < 0 -> tr("${-delta}s ahead", "${-delta}s voraus")
    delta > 0 -> tr("+${delta}s behind", "+${delta}s zurück")
    else -> tr("0s on pace", "0s im Plan")
  }
  Text(text, color = palette.onCanvasColor, fontWeight = FontWeight.Bold, modifier = modifier)
}
