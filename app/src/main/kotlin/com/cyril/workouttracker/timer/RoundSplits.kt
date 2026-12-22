package com.cyril.workouttracker.timer

import com.cyril.workouttracker.data.ExerciseCatalog
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.data.formatSecondsShort
import kotlin.math.roundToInt

/** Pure helpers for per-round WOD lap splits, repeat-WOD ghost pacing and History split strips. */
object RoundSplits {
  fun splitsFromCumulative(cumSec: List<Int>): List<Int> =
    cumSec.mapIndexed { i, c -> c - (if (i == 0) 0 else cumSec[i - 1]) }

  /** Latest round vs ghost in seconds (negative = ahead); null without rounds or when beyond the ghost. */
  fun ghostDeltaSec(cumSec: List<Int>, ghostCumSec: List<Int>): Int? {
    val k = cumSec.size
    return if (k == 0 || k > ghostCumSec.size) null else cumSec[k - 1] - ghostCumSec[k - 1]
  }

  /** Cumulative split targets of the best prior run (most rounds, then fastest) with the same canonical name + format. */
  fun bestGhostCumulativeSec(sessions: List<WorkoutSession>, name: String, format: WodFormat?): List<Int> {
    val key = ExerciseCatalog.canonicalExerciseKey(name)
    if (key.isEmpty() || format == null) return emptyList()
    val best = sessions.flatMap { it.entries }
      .filter { it.roundSplitsSec.isNotEmpty() && it.wodConfig?.format == format && ExerciseCatalog.canonicalExerciseKey(it.exerciseName) == key }
      .minWithOrNull(compareBy<LoggedEntry>({ -(it.wodCompletedRounds ?: it.roundSplitsSec.size) }, { it.totalDurationSec ?: Int.MAX_VALUE }))
      ?: return emptyList()
    return best.roundSplitsSec.runningFold(0) { a, b -> a + b }.drop(1)
  }

  /** `R1 1:12 (152 bpm) · R2 1:18 (161 bpm) · Fade +8%`; null when the entry has no splits. */
  fun historyLine(entry: LoggedEntry): String? {
    val splits = entry.roundSplitsSec
    if (splits.isEmpty()) return null
    val hr = entry.roundAvgHrBpm
    val showHr = hr.size == splits.size && hr.count { it > 0 } >= 2
    val parts = splits.mapIndexed { i, s ->
      "R${i + 1} ${formatSecondsShort(s)}" + if (showHr && hr[i] > 0) " (${hr[i]} bpm)" else ""
    }
    val first = splits.first()
    if (splits.size < 2 || first <= 0) return parts.joinToString(" · ")
    val fade = ((splits.last() - first) * 100.0 / first).roundToInt()
    return parts.joinToString(" · ") + " · Fade ${if (fade >= 0) "+" else ""}$fade%"
  }
}
