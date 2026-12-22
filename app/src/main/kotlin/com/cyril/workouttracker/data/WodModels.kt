package com.cyril.workouttracker.data

import com.cyril.workouttracker.i18n.AppLanguage
import kotlinx.serialization.Serializable

@Serializable
enum class WodFormat {
  EMOM,
  FOR_TIME,
  ROUNDS,
  AMRAP;

  fun chipLabel(lang: AppLanguage = AppLanguage.EN): String = when (this) {
    EMOM -> "EMOM"
    FOR_TIME -> "For Time"
    ROUNDS -> lang.pick("Rounds", "Runden")
    AMRAP -> "AMRAP"
  }
}

@Serializable
enum class EmomMode {
  ALL_PER_INTERVAL,
  ALTERNATING;

  fun chipLabel(lang: AppLanguage = AppLanguage.EN): String = when (this) {
    ALL_PER_INTERVAL -> lang.pick("All / Min", "Alle / Min")
    ALTERNATING -> lang.pick("Alternating A/B/C", "Wechselnd A/B/C")
  }
}

@Serializable
data class WodMovement(
  val id: String,
  val exerciseName: String,
  val reps: String = "",
  val weightKg: String = "",
  val stationIndex: Int = 0
)

@Serializable
data class WodConfig(
  val format: WodFormat = WodFormat.EMOM,
  val emomMode: EmomMode = EmomMode.ALL_PER_INTERVAL,
  val rounds: Int = 10,
  val intervalSec: Int = 60,
  val timeCapSec: Int = 0,
  val durationSec: Int = 600,
  val movements: List<WodMovement> = emptyList()
) {
  fun sanitized(): WodConfig = copy(
    rounds = rounds.coerceAtLeast(1),
    intervalSec = intervalSec.coerceAtLeast(5),
    timeCapSec = timeCapSec.coerceAtLeast(0),
    durationSec = durationSec.coerceAtLeast(30),
    movements = movements.map { m ->
      m.copy(
        exerciseName = m.exerciseName.trim(),
        reps = m.reps.trim(),
        weightKg = m.weightKg.trim(),
        stationIndex = m.stationIndex.coerceAtLeast(0)
      )
    }
  )

  fun stationCycle(): List<Int> =
    movements
      .filter { it.exerciseName.isNotBlank() }
      .map { it.stationIndex.coerceAtLeast(0) }
      .distinct()
      .sorted()

  fun activeAndNextMovementLines(
    currentRound: Int,
    totalRounds: Int
  ): Pair<List<String>, List<String>> {
    val named = movements.filter { it.exerciseName.isNotBlank() }
    if (named.isEmpty()) return emptyList<String>() to emptyList()
    if (format == WodFormat.EMOM && emomMode == EmomMode.ALTERNATING) {
      val stations = stationCycle()
      val activePos = (currentRound - 1).coerceAtLeast(0) % stations.size
      val activeStation = stations[activePos]
      val activeLabel = stationLabel(activePos)
      val activeLines = named
        .filter { it.stationIndex.coerceAtLeast(0) == activeStation }
        .map { formatMovementLine(it, activeLabel) }
      val nextLines = if (currentRound < totalRounds) {
        val nextPos = currentRound.coerceAtLeast(0) % stations.size
        val nextStation = stations[nextPos]
        val nextLabel = stationLabel(nextPos)
        named
          .filter { it.stationIndex.coerceAtLeast(0) == nextStation }
          .map { formatMovementLine(it, nextLabel) }
      } else {
        emptyList()
      }
      return activeLines to nextLines
    }
    return named.map { formatMovementLine(it, null) } to emptyList()
  }

  fun compactSummary(
    completedRounds: Int? = null,
    totalDurationSec: Int? = null
  ): String {
    val clean = sanitized()
    val header = when (clean.format) {
      WodFormat.EMOM -> {
        val modeTag = if (clean.emomMode == EmomMode.ALTERNATING) "Alt " else ""
        "${modeTag}EMOM ${clean.rounds}×${formatSecondsShort(clean.intervalSec)}"
      }
      WodFormat.FOR_TIME -> {
        val cap = if (clean.timeCapSec > 0) " (${formatSecondsShort(clean.timeCapSec)} cap)" else ""
        "${clean.rounds}R For Time$cap"
      }
      WodFormat.ROUNDS -> "${clean.rounds} Rounds"
      WodFormat.AMRAP -> "AMRAP ${formatSecondsShort(clean.durationSec)}"
    }
    val parts = buildList {
      add(header)
      if (completedRounds != null && completedRounds > 0) add("$completedRounds rds")
      if (totalDurationSec != null && totalDurationSec > 0) add(formatSecondsShort(totalDurationSec))
      val mvPreview = clean.movements
        .filter { it.exerciseName.isNotBlank() }
        .take(3)
        .joinToString(", ") { formatMovementLine(it, null) }
      if (mvPreview.isNotBlank()) {
        val suffix = if (clean.movements.count { it.exerciseName.isNotBlank() } > 3) "…" else ""
        add("$mvPreview$suffix")
      }
    }
    return parts.joinToString(" · ")
  }

  companion object {
    fun stationLabel(index: Int): String =
      if (index in 0..25) ('A' + index).toString() else "S${index + 1}"

    fun formatMovementLine(movement: WodMovement, stationPrefix: String? = null): String {
      val reps = movement.reps.trim()
      val name = movement.exerciseName.trim()
      val weight = movement.weightKg.trim()
      val core = buildString {
        if (reps.isNotEmpty()) append("$reps ")
        append(name)
        if (weight.isNotEmpty()) append(" @ ${weight}kg")
      }.trim()
      return if (!stationPrefix.isNullOrBlank()) "$stationPrefix: $core" else core
    }
  }
}
