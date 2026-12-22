package com.cyril.workouttracker.data

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ProgressionMetricKind {
  WEIGHT_KG,
  TOTAL_REPS,
  POWER_WATTS,
  DURATION_MIN,
  SESSION_COUNT
}

data class ExerciseProgressionPoint(
  val dateIso: String,
  val sessionTitle: String,
  val value: Double,
  val valueLabel: String,
  val shortDateLabel: String
)

data class ExerciseHistoryEntry(
  val sessionId: String,
  val dateIso: String,
  val sessionTitle: String,
  val summaryText: String,
  val note: String,
  val signal: ProgressionSignal,
  val entry: LoggedEntry
)

data class ExerciseProgressionSummary(
  val itemId: String?,
  val exerciseName: String,
  val kind: BlockKind,
  val count: Int,
  val metricKind: ProgressionMetricKind,
  val metricUnitLabel: String,
  val points: List<ExerciseProgressionPoint>,
  val entriesNewestFirst: List<ExerciseHistoryEntry>,
  val latestMetricLabel: String,
  val bestMetricLabel: String,
  val deltaLabel: String?,
  val deltaPositive: Boolean?,
  val dateSpanLabel: String,
  val secondarySummaryLabel: String? = null
)

/**
 * Pure domain analyzer extracting chronological progression points, summary metrics,
 * and formatted history entries for an exercise across logged [WorkoutSession]s.
 * Shared identically by Train ("History (N)") and History (search sparkline header).
 */
object ExerciseProgressionAnalyzer {

  private data class MatchedEntry(
    val session: WorkoutSession,
    val entry: LoggedEntry
  )

  internal fun matchesItem(
    entry: LoggedEntry,
    cleanId: String,
    targetKey: String,
    requestedKind: BlockKind?
  ): Boolean {
    if (ExerciseCatalog.isQuickIsolatedItemId(cleanId)) return entry.itemId == cleanId
    val isWodRequest = requestedKind == BlockKind.WOD
    if (isWodRequest) {
      if (entry.kind != BlockKind.WOD) return false
      return (cleanId.isNotEmpty() && entry.itemId == cleanId) ||
        (targetKey.isNotEmpty() && ExerciseCatalog.canonicalExerciseKey(entry.exerciseName) == targetKey)
    }
    if (ExerciseCatalog.isQuickIsolatedItemId(entry.itemId)) return false
    if (entry.kind == BlockKind.WOD) {
      return requestedKind == null && cleanId.isNotEmpty() && entry.itemId == cleanId
    }
    val idMatch = cleanId.isNotEmpty() && entry.itemId == cleanId
    val nameMatch = targetKey.isNotEmpty() &&
      ExerciseCatalog.canonicalExerciseKey(entry.exerciseName) == targetKey
    return idMatch || nameMatch
  }

  fun countForItem(
    sessions: List<WorkoutSession>,
    itemId: String,
    exerciseName: String = "",
    kind: BlockKind? = null
  ): Int {
    val cleanId = itemId.trim()
    val targetKey = ExerciseCatalog.canonicalExerciseKey(exerciseName)
    return sessions.sumOf { session ->
      session.entries.count { entry -> matchesItem(entry, cleanId, targetKey, kind) }
    }
  }

  fun analyzeForItem(
    sessions: List<WorkoutSession>,
    itemId: String,
    exerciseName: String = "",
    fallbackKind: BlockKind = BlockKind.STRENGTH
  ): ExerciseProgressionSummary {
    val matched = matchEntriesForItem(sessions, itemId, exerciseName, fallbackKind)
    val resolvedName = matched.lastOrNull()?.entry?.exerciseName
      ?: exerciseName.ifBlank { itemId.ifBlank { "Exercise" } }
    val resolvedKind = matched.lastOrNull()?.entry?.kind ?: fallbackKind
    return buildSummary(
      itemId = itemId.ifBlank { null },
      exerciseName = resolvedName,
      kind = resolvedKind,
      matchedOldestFirst = matched
    )
  }

  fun analyzeForSearchQuery(
    sessions: List<WorkoutSession>,
    query: String
  ): ExerciseProgressionSummary? {
    val q = query.trim()
    if (q.isEmpty()) return null

    val orderedSessions = sessions.sortedWith(
      compareBy<WorkoutSession>({ it.dateIso }, { it.completedAtEpochMs })
    )
    val qKey = ExerciseCatalog.canonicalExerciseKey(q)
    val allMatches = buildList {
      orderedSessions.forEach { session ->
        session.entries.forEach { entry ->
          val entryKey = ExerciseCatalog.canonicalExerciseKey(entry.exerciseName)
          if (entry.exerciseName.contains(q, ignoreCase = true) || (qKey.isNotEmpty() && entryKey.contains(qKey))) {
            add(MatchedEntry(session = session, entry = entry))
          }
        }
      }
    }
    if (allMatches.isEmpty()) return null

    val byIsolatedKey = allMatches.groupBy { (_, entry) ->
      val key = ExerciseCatalog.canonicalExerciseKey(entry.exerciseName)
      when {
        ExerciseCatalog.isQuickIsolatedItemId(entry.itemId) -> "quick:${entry.itemId}"
        entry.kind == BlockKind.WOD -> "wod:$key"
        else -> "std:$key"
      }
    }
    val selectedGroup = byIsolatedKey.values.maxWithOrNull(
      compareBy<List<MatchedEntry>>(
        { group -> if (ExerciseCatalog.canonicalExerciseKey(group.first().entry.exerciseName) == qKey) 1 else 0 },
        { group -> if (ExerciseCatalog.canonicalExerciseKey(group.first().entry.exerciseName).startsWith(qKey)) 1 else 0 },
        { group -> if (group.first().entry.kind != BlockKind.WOD && !ExerciseCatalog.isQuickIsolatedItemId(group.first().entry.itemId)) 1 else 0 },
        { group -> group.size },
        { group -> group.last().session.dateIso },
        { group -> group.last().session.completedAtEpochMs }
      )
    ) ?: return null

    val latestMatch = selectedGroup.last()
    val summary = buildSummary(
      itemId = selectedGroup.map { it.entry.itemId }.distinct().singleOrNull(),
      exerciseName = latestMatch.entry.exerciseName,
      kind = latestMatch.entry.kind,
      matchedOldestFirst = selectedGroup
    )
    val extraMatchHint = if (byIsolatedKey.size > 1) {
      "Top match (${byIsolatedKey.size} exercises)"
    } else null
    val mergedSecondary = listOfNotNull(extraMatchHint, summary.secondarySummaryLabel)
      .joinToString(" · ")
      .ifBlank { null }
    return summary.copy(secondarySummaryLabel = mergedSecondary)
  }

  private fun matchEntriesForItem(
    sessions: List<WorkoutSession>,
    itemId: String,
    exerciseName: String,
    requestedKind: BlockKind? = null
  ): List<MatchedEntry> {
    val cleanId = itemId.trim()
    val targetKey = ExerciseCatalog.canonicalExerciseKey(exerciseName)

    return sessions
      .sortedWith(compareBy<WorkoutSession>({ it.dateIso }, { it.completedAtEpochMs }))
      .flatMap { session ->
        session.entries.mapNotNull { entry ->
          if (matchesItem(entry, cleanId, targetKey, requestedKind)) MatchedEntry(session, entry) else null
        }
      }
  }

  private fun emptySummary(
    itemId: String?,
    exerciseName: String,
    kind: BlockKind
  ): ExerciseProgressionSummary = ExerciseProgressionSummary(
    itemId = itemId,
    exerciseName = exerciseName,
    kind = kind,
    count = 0,
    metricKind = ProgressionMetricKind.SESSION_COUNT,
    metricUnitLabel = "No logs yet",
    points = emptyList(),
    entriesNewestFirst = emptyList(),
    latestMetricLabel = "—",
    bestMetricLabel = "—",
    deltaLabel = null,
    deltaPositive = null,
    dateSpanLabel = "",
    secondarySummaryLabel = null
  )

  private fun computeDelta(
    metricKind: ProgressionMetricKind,
    points: List<ExerciseProgressionPoint>
  ): Pair<String?, Boolean?> {
    if (metricKind == ProgressionMetricKind.SESSION_COUNT || points.size < 2) return null to null
    val diff = points.last().value - points.first().value
    val positive = when {
      abs(diff) < 1e-6 -> null
      diff > 0.0 -> true
      else -> false
    }
    return formatDelta(diff, metricKind) to positive
  }

  private fun buildSummary(
    itemId: String?,
    exerciseName: String,
    kind: BlockKind,
    matchedOldestFirst: List<MatchedEntry>
  ): ExerciseProgressionSummary {
    if (matchedOldestFirst.isEmpty()) return emptySummary(itemId, exerciseName, kind)

    val metricKind = chooseMetricKind(kind, matchedOldestFirst)
    val metricUnitLabel = when (metricKind) {
      ProgressionMetricKind.WEIGHT_KG -> "Max Weight (kg)"
      ProgressionMetricKind.TOTAL_REPS -> if (kind == BlockKind.WOD) "Completed Rounds" else "Total Reps"
      ProgressionMetricKind.POWER_WATTS -> "Avg Power (W)"
      ProgressionMetricKind.DURATION_MIN -> "Duration (min)"
      ProgressionMetricKind.SESSION_COUNT -> "Logged Sessions"
    }

    val points = matchedOldestFirst.mapNotNull { (session, entry) ->
      val value = extractNumericMetric(entry, metricKind) ?: return@mapNotNull null
      ExerciseProgressionPoint(
        dateIso = session.dateIso,
        sessionTitle = session.title,
        value = value,
        valueLabel = formatMetricValue(value, metricKind),
        shortDateLabel = formatShortDate(session.dateIso)
      )
    }

    val entriesNewestFirst = matchedOldestFirst.asReversed().map { (session, entry) ->
      ExerciseHistoryEntry(
        sessionId = session.id,
        dateIso = session.dateIso,
        sessionTitle = session.title,
        summaryText = formatEntrySummary(entry),
        note = entry.difficultyNote,
        signal = entry.progressionSignal,
        entry = entry
      )
    }

    val latestMetricLabel = points.lastOrNull()?.valueLabel
      ?: entriesNewestFirst.first().summaryText.ifBlank { "Done" }
    val bestMetricLabel = when {
      metricKind == ProgressionMetricKind.SESSION_COUNT -> "${matchedOldestFirst.size} logs"
      points.isNotEmpty() -> formatMetricValue(points.maxOf { it.value }, metricKind)
      else -> "—"
    }
    val (deltaLabel, deltaPositive) = computeDelta(metricKind, points)
    val firstDate = matchedOldestFirst.first().session.dateIso
    val lastDate = matchedOldestFirst.last().session.dateIso
    val dateSpanLabel = if (firstDate == lastDate || matchedOldestFirst.size == 1) {
      firstDate
    } else {
      "${formatShortDate(firstDate)} → ${formatShortDate(lastDate)}"
    }

    return ExerciseProgressionSummary(
      itemId = itemId,
      exerciseName = exerciseName,
      kind = kind,
      count = matchedOldestFirst.size,
      metricKind = metricKind,
      metricUnitLabel = metricUnitLabel,
      points = points,
      entriesNewestFirst = entriesNewestFirst,
      latestMetricLabel = latestMetricLabel,
      bestMetricLabel = bestMetricLabel,
      deltaLabel = deltaLabel,
      deltaPositive = deltaPositive,
      dateSpanLabel = dateSpanLabel,
      secondarySummaryLabel = buildSecondarySummary(kind, metricKind, matchedOldestFirst)
    )
  }

  private fun chooseMetricKind(
    kind: BlockKind,
    matched: List<MatchedEntry>
  ): ProgressionMetricKind {
    return when (kind) {
      BlockKind.STRENGTH -> when {
        matched.any { parseWeightValuesKg(it.entry.weightKg).isNotEmpty() } -> ProgressionMetricKind.WEIGHT_KG
        matched.any { estimateTotalReps(it.entry) != null } -> ProgressionMetricKind.TOTAL_REPS
        else -> ProgressionMetricKind.SESSION_COUNT
      }
      BlockKind.INTERVAL -> when {
        matched.any { (it.entry.avgPowerWatts ?: 0) > 0 } -> ProgressionMetricKind.POWER_WATTS
        matched.any { effectiveDurationSec(it.entry) != null } -> ProgressionMetricKind.DURATION_MIN
        matched.any { (it.entry.intervals ?: 0) > 0 } -> ProgressionMetricKind.TOTAL_REPS
        else -> ProgressionMetricKind.SESSION_COUNT
      }
      BlockKind.SKILL_PREP, BlockKind.PLYO -> when {
        matched.any { (it.entry.avgPowerWatts ?: 0) > 0 } -> ProgressionMetricKind.POWER_WATTS
        matched.any { (it.entry.totalDurationSec ?: 0) > 0 } -> ProgressionMetricKind.DURATION_MIN
        matched.any { estimateTotalReps(it.entry) != null } -> ProgressionMetricKind.TOTAL_REPS
        else -> ProgressionMetricKind.SESSION_COUNT
      }
      BlockKind.WOD -> when {
        matched.any {
          (it.entry.wodCompletedRounds ?: 0) > 0 &&
            (it.entry.wodConfig?.format == WodFormat.AMRAP || it.entry.wodConfig?.format == WodFormat.ROUNDS)
        } -> ProgressionMetricKind.TOTAL_REPS
        matched.any { (it.entry.totalDurationSec ?: 0) > 0 } -> ProgressionMetricKind.DURATION_MIN
        matched.any { (it.entry.wodCompletedRounds ?: 0) > 0 } -> ProgressionMetricKind.TOTAL_REPS
        else -> ProgressionMetricKind.SESSION_COUNT
      }
    }
  }

  private fun extractNumericMetric(
    entry: LoggedEntry,
    metricKind: ProgressionMetricKind
  ): Double? {
    return when (metricKind) {
      ProgressionMetricKind.WEIGHT_KG -> parseWeightValuesKg(entry.weightKg).maxOrNull()
      ProgressionMetricKind.TOTAL_REPS -> when (entry.kind) {
        BlockKind.INTERVAL -> entry.intervals?.toDouble()
        BlockKind.WOD -> entry.wodCompletedRounds?.takeIf { it > 0 }?.toDouble()
        else -> estimateTotalReps(entry)?.toDouble()
      }
      ProgressionMetricKind.POWER_WATTS -> entry.avgPowerWatts?.takeIf { it > 0 }?.toDouble()
      ProgressionMetricKind.DURATION_MIN -> effectiveDurationSec(entry)?.let { it / 60.0 }
      ProgressionMetricKind.SESSION_COUNT -> 1.0
    }
  }

  private fun buildSecondarySummary(
    kind: BlockKind,
    metricKind: ProgressionMetricKind,
    matched: List<MatchedEntry>
  ): String? {
    return when (kind) {
      BlockKind.STRENGTH -> {
        val volumes = matched.mapNotNull { estimateVolumeKg(it.entry) }
        val bestVol = volumes.maxOrNull()
        if (bestVol != null && bestVol > 0.0) {
          "Best vol: ${SetLogHelper.formatKg(bestVol)} kg"
        } else if (metricKind == ProgressionMetricKind.WEIGHT_KG) {
          val reps = matched.last().entry.repsCompleted
          if (!reps.isNullOrBlank()) "Latest reps: $reps" else null
        } else null
      }
      BlockKind.INTERVAL -> {
        val latest = matched.last().entry
        val parts = buildList {
          if (latest.intervals != null && latest.workSec != null) {
            val restStr = latest.restSec?.let { if (it > 0) "/${formatSecondsShort(it)}" else "" }.orEmpty()
            add("${latest.intervals}×${formatSecondsShort(latest.workSec)}$restStr")
          }
          if (metricKind != ProgressionMetricKind.DURATION_MIN) {
            effectiveDurationSec(latest)?.let { add(formatSecondsShort(it)) }
          }
          if (metricKind != ProgressionMetricKind.POWER_WATTS) {
            latest.avgPowerWatts?.let { add("${it}W") }
          }
        }
        parts.joinToString(" · ").ifBlank { null }
      }
      BlockKind.SKILL_PREP, BlockKind.PLYO -> null
      BlockKind.WOD -> matched.last().entry.wodConfig?.compactSummary()?.ifBlank { null }
    }
  }

  fun parseWeightValuesKg(raw: String?): List<Double> {
    val clean = raw.orEmpty().trim()
    if (clean.isEmpty() || clean == "-" || clean.equals("BW", ignoreCase = true)) return emptyList()
    return clean.split('/').mapNotNull { part ->
      val token = part.trim().replace(',', '.')
      if (token.isEmpty() || token == "-" || token.equals("BW", ignoreCase = true)) {
        null
      } else {
        val bwMatch = SetLogHelper.BW_WEIGHT_REGEX.find(token)
        val parsed = bwMatch?.groupValues?.get(2)?.toDoubleOrNull() ?: token.toDoubleOrNull()
        parsed?.takeIf { it.isFinite() && it >= 0.0 }
      }
    }
  }

  fun estimateTotalReps(entry: LoggedEntry): Int? {
    val repsRaw = entry.repsCompleted.orEmpty().trim()
    val sets = entry.setsCompleted?.takeIf { it > 0 }
    if (repsRaw.isEmpty()) return sets

    if (SetLogHelper.isSingleParenthesizedGroup(repsRaw)) {
      val innerSum = SetLogHelper.splitTopLevelCommas(repsRaw.substring(1, repsRaw.lastIndex))
        .mapNotNull { parseRepToken(it.trim()) }
        .sum()
      return if (innerSum > 0) innerSum * (sets ?: 1) else sets
    }

    val topItems = SetLogHelper.splitTopLevelCommas(repsRaw)
      .map { it.trim() }
      .filter { it.isNotEmpty() && it != "-" }
    if (topItems.size > 1) {
      val parsedSets = SetLogHelper.parseSetReps(sets ?: topItems.size, repsRaw)
      val total = parsedSets.sumOf { setStr ->
        val trimmed = setStr.trim()
        if (SetLogHelper.isSingleParenthesizedGroup(trimmed)) {
          SetLogHelper.splitTopLevelCommas(trimmed.substring(1, trimmed.lastIndex))
            .mapNotNull { parseRepToken(it.trim()) }
            .sum()
        } else {
          parseRepToken(trimmed) ?: 0
        }
      }
      return if (total > 0) total else sets
    }

    val single = parseRepToken(repsRaw)
    if (single != null) {
      return single * (sets ?: 1)
    }
    return sets
  }

  private fun parseRepToken(token: String): Int? {
    val unilateral = SetLogHelper.UNILATERAL_REPS_REGEX.find(token)
    if (unilateral != null) {
      val left = unilateral.groupValues[1].toIntOrNull() ?: return null
      val right = unilateral.groupValues[2].toIntOrNull() ?: return null
      return (left.toLong() + right.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    val simple = SetLogHelper.SIMPLE_REPS_REGEX.find(token)
    return simple?.groupValues?.get(1)?.toIntOrNull()
  }

  fun estimateVolumeKg(entry: LoggedEntry): Double? {
    val weights = parseWeightValuesKg(entry.weightKg)
    if (weights.isEmpty()) return null
    val repsRaw = entry.repsCompleted.orEmpty().trim()
    val sets = entry.setsCompleted ?: 1
    if (weights.size > 1 && repsRaw.isNotEmpty()) {
      val repItems = SetLogHelper.parseSetReps(weights.size, repsRaw)
      val perSetReps = repItems.map { setStr ->
        val trimmed = setStr.trim()
        when {
          trimmed.isEmpty() -> null
          SetLogHelper.isSingleParenthesizedGroup(trimmed) ->
            SetLogHelper.splitTopLevelCommas(trimmed.substring(1, trimmed.lastIndex))
              .mapNotNull { parseRepToken(it.trim()) }
              .takeIf { it.isNotEmpty() }
              ?.sum()
          else -> parseRepToken(trimmed)
        }
      }
      if (perSetReps.size == weights.size && perSetReps.all { it != null }) {
        return weights.zip(perSetReps).sumOf { (w, r) -> w * (r ?: 0) }
      }
    }
    val totalReps = estimateTotalReps(entry) ?: return null
    val avgOrSingleWeight = if (weights.size == 1) weights.first() else weights.average()
    val effectiveTotalReps = if (totalReps > 0) totalReps else sets
    return avgOrSingleWeight * effectiveTotalReps
  }

  private fun effectiveDurationSec(entry: LoggedEntry): Int? {
    return entry.totalDurationSec ?: if (entry.intervals != null && entry.workSec != null) {
      val rounds = entry.intervals.coerceAtLeast(1)
      rounds * entry.workSec + (rounds - 1).coerceAtLeast(0) * (entry.restSec ?: 0)
    } else null
  }

  fun formatEntrySummary(entry: LoggedEntry, includeNote: Boolean = false): String {
    val noteSuffix = if (includeNote && entry.difficultyNote.isNotBlank()) entry.difficultyNote else null
    return when (entry.kind) {
      BlockKind.SKILL_PREP, BlockKind.PLYO -> {
        buildList {
          entry.totalDurationSec?.let { add(formatSecondsShort(it)) }
          noteSuffix?.let { add(it) }
        }.joinToString(" · ").ifBlank { "Done" }
      }
      BlockKind.STRENGTH -> buildList {
        val s = when (entry.setMode) {
          SetMode.DENSE -> "5D"
          SetMode.THREE_X_MAX -> "3×Max"
          else -> entry.setsCompleted?.toString()
        }
        val r = entry.repsCompleted?.let { reps ->
          when {
            entry.setMode == SetMode.THREE_X_MAX && reps.equals("max", ignoreCase = true) -> ""
            entry.setMode == SetMode.THREE_X_MAX -> " ($reps)"
            else -> "×$reps"
          }
        }.orEmpty()
        if (!s.isNullOrBlank() || r.isNotBlank()) add("${s.orEmpty()}$r")
        entry.weightKg?.let { add("@ $it kg") }
        noteSuffix?.let { add("· $it") }
      }.joinToString(" ").ifBlank { "Done" }
      BlockKind.INTERVAL -> buildList {
        if (entry.intervals != null && entry.workSec != null) {
          val restStr = entry.restSec?.let { if (it > 0) "/${formatSecondsShort(it)}" else "" }.orEmpty()
          add("${entry.intervals}×${formatSecondsShort(entry.workSec)}$restStr")
        }
        entry.avgPowerWatts?.let { add("${it}W") }
        entry.totalDurationSec?.let { add("(${formatSecondsShort(it)})") }
        noteSuffix?.let { add("· $it") }
      }.joinToString(" ").ifBlank { "Done" }
      BlockKind.WOD -> buildList {
        val summary = entry.wodConfig?.compactSummary(entry.wodCompletedRounds, entry.totalDurationSec)
        if (!summary.isNullOrBlank()) {
          add(summary)
        } else {
          entry.wodCompletedRounds?.takeIf { it > 0 }?.let { add("$it rds") }
          entry.totalDurationSec?.takeIf { it > 0 }?.let { add(formatSecondsShort(it)) }
        }
        noteSuffix?.let { add(it) }
      }.joinToString(" · ").ifBlank { "Done" }
    }
  }

  private fun formatMetricValue(value: Double, kind: ProgressionMetricKind): String {
    return when (kind) {
      ProgressionMetricKind.WEIGHT_KG -> "${SetLogHelper.formatKg(value)} kg"
      ProgressionMetricKind.TOTAL_REPS -> "${value.roundToInt()}"
      ProgressionMetricKind.POWER_WATTS -> "${value.roundToInt()} W"
      ProgressionMetricKind.DURATION_MIN -> "${SetLogHelper.formatKg(value)} min"
      ProgressionMetricKind.SESSION_COUNT -> "${value.roundToInt()}×"
    }
  }

  private fun formatDelta(diff: Double, kind: ProgressionMetricKind): String {
    val sign = when {
      abs(diff) < 1e-6 -> ""
      diff > 0.0 -> "+"
      else -> "−"
    }
    val mag = abs(diff)
    return when (kind) {
      ProgressionMetricKind.WEIGHT_KG -> "$sign${SetLogHelper.formatKg(mag)} kg"
      ProgressionMetricKind.TOTAL_REPS -> "$sign${mag.roundToInt()}"
      ProgressionMetricKind.POWER_WATTS -> "$sign${mag.roundToInt()} W"
      ProgressionMetricKind.DURATION_MIN -> "$sign${SetLogHelper.formatKg(mag)} min"
      ProgressionMetricKind.SESSION_COUNT -> "$sign${mag.roundToInt()}"
    }
  }

  private fun formatShortDate(dateIso: String): String {
    // Converts "2026-11-29" -> "11-29" for compact chart/span display
    val parts = dateIso.split('-')
    return if (parts.size == 3) "${parts[1]}-${parts[2]}" else dateIso
  }
}
