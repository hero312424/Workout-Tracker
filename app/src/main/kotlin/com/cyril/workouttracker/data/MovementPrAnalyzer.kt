package com.cyril.workouttracker.data

import kotlin.math.roundToLong

data class RepMaxPr(val targetReps: Int, val label: String, val weightKg: Double, val repsLogged: Int, val dateIso: String)
data class PercentageLoad(val percent: Int, val loadKg: Double)

data class MovementPrSummary(
  val sessionCount: Int,
  val bestE1rmKg: Double?, val bestE1rmWeightKg: Double?, val bestE1rmReps: Int?, val bestE1rmDateIso: String?,
  val bestWeightKg: Double?,
  val bestBodyweightReps: Int?, val bestBodyweightDateIso: String?,
  val repMaxPrs: List<RepMaxPr>,
  val percentageLoads: List<PercentageLoad>
)

data class WodBenchmarkPoint(
  val sessionId: String, val dateIso: String, val sessionTitle: String,
  val format: WodFormat, val scoreLabel: String,
  val completedRounds: Int?, val durationSec: Int?,
  val isPersonalBest: Boolean, val entryIndex: Int = -1
)

/**
 * Offline analyzer deriving Strength PRs (Epley e1RM, 1+/3+/5+/10+ RM table, 60-95% strip),
 * repeat-WOD benchmark timelines, and live Train `NEW PR` detection from [WorkoutSession] history.
 */
object MovementPrAnalyzer {

  private const val MAX_E1RM_REPS = 15
  private const val MAX_VALID_WEIGHT_KG = 10_000.0
  private const val MAX_CLUSTER_DEPTH = 8
  private const val PR_EPSILON = 1e-6
  val REP_MAX_BUCKETS: List<Int> = listOf(1, 3, 5, 10)
  val PERCENTAGE_STEPS: List<Int> = listOf(95, 90, 85, 80, 75, 70, 60)
  private data class ParsedSet(val reps: Int, val weightKg: Double) // 0.0 = bodyweight
  private data class DatedEntry(val sessionId: String, val dateIso: String, val sessionTitle: String, val entry: LoggedEntry, val entryIndex: Int = -1)

  fun computeEpleyE1rm(weightKg: Double, reps: Int): Double? {
    if (!weightKg.isFinite() || weightKg <= 0.0 || weightKg > MAX_VALID_WEIGHT_KG || reps !in 1..MAX_E1RM_REPS) return null
    return if (reps == 1) weightKg else weightKg * (1.0 + reps / 30.0)
  }

  fun roundToHalfKg(kg: Double): Double =
    if (!kg.isFinite() || kg <= 0.0) 0.0 else (kg * 2.0).roundToLong() / 2.0

  fun analyzeStrengthPrs(sessions: List<WorkoutSession>, itemId: String, exerciseName: String): MovementPrSummary =
    analyzeStrengthEntries(matchEntries(sessions, itemId, exerciseName, BlockKind.STRENGTH))

  fun analyzeStrengthPrs(entriesNewestFirst: List<ExerciseHistoryEntry>): MovementPrSummary =
    analyzeStrengthEntries(entriesNewestFirst.mapIndexed { i, it -> DatedEntry(it.sessionId, it.dateIso, it.sessionTitle, it.entry, i) }.asReversed())

  fun isNewStrengthPr(draft: DraftEntryInput, priorSessions: List<WorkoutSession>): Boolean {
    if (draft.kind != BlockKind.STRENGTH) return false
    return isNewStrengthPr(draft, analyzeStrengthPrs(priorSessions, draft.itemId, draft.exerciseName))
  }

  fun isNewStrengthPr(draft: DraftEntryInput, prior: MovementPrSummary): Boolean {
    if (draft.kind != BlockKind.STRENGTH || prior.sessionCount < 1) return false
    val logs = SetLogHelper.effectiveSetLogs(draft)
    val draftMaxWeight = logs.mapNotNull { parseSingleSetWeightKg(it.weightKg) }.filter { it > 0.0 }.maxOrNull()
    if (draftMaxWeight != null) {
      if (prior.bestWeightKg != null && draftMaxWeight > prior.bestWeightKg + PR_EPSILON) return true
      if (prior.bestWeightKg == null && prior.bestBodyweightReps != null) return true
    }
    val draftSets = logs.flatMap { log ->
      val w = parseSingleSetWeightKg(log.weightKg) ?: return@flatMap emptyList()
      parseSingleSetRepsList(log.reps).map { ParsedSet(it, w) }
    }
    val priorBuckets = prior.repMaxPrs.associateBy { it.targetReps }
    return draftSets.any { set ->
      if (set.weightKg > 0.0) {
        val e1rm = computeEpleyE1rm(set.weightKg, set.reps)
        (e1rm != null && prior.bestE1rmKg != null && e1rm > prior.bestE1rmKg + PR_EPSILON) ||
          REP_MAX_BUCKETS.any { b -> set.reps >= b && priorBuckets[b]?.let { set.weightKg > it.weightKg + PR_EPSILON } == true }
      } else {
        prior.bestE1rmKg == null && prior.bestWeightKg == null && prior.bestBodyweightReps != null && set.reps > prior.bestBodyweightReps
      }
    }
  }

  fun analyzeWodBenchmarks(
    sessions: List<WorkoutSession>, itemId: String, exerciseName: String, format: WodFormat? = null
  ): List<WodBenchmarkPoint> = buildWodBenchmarks(matchEntries(sessions, itemId, exerciseName, BlockKind.WOD), format)

  fun analyzeWodBenchmarks(entriesNewestFirst: List<ExerciseHistoryEntry>, format: WodFormat? = null): List<WodBenchmarkPoint> =
    buildWodBenchmarks(
      entriesNewestFirst.mapIndexedNotNull { idx, it ->
        if (it.entry.kind == BlockKind.WOD) DatedEntry(it.sessionId, it.dateIso, it.sessionTitle, it.entry, idx) else null
      }.asReversed(),
      format
    )

  private fun analyzeStrengthEntries(oldestFirst: List<DatedEntry>): MovementPrSummary {
    if (oldestFirst.isEmpty()) return MovementPrSummary(0, null, null, null, null, null, null, null, emptyList(), emptyList())
    var bestE1rm: Double? = null; var bestE1rmW: Double? = null; var bestE1rmR: Int? = null; var bestE1rmDate: String? = null
    var bestWeight: Double? = null; var bestBwReps: Int? = null; var bestBwDate: String? = null
    val bucketBest = LinkedHashMap<Int, RepMaxPr>()

    for (item in oldestFirst) {
      val rawMaxW = ExerciseProgressionAnalyzer.parseWeightValuesKg(item.entry.weightKg)
        .filter { it > 0.0 && it <= MAX_VALID_WEIGHT_KG }.maxOrNull()
      if (rawMaxW != null && (bestWeight == null || rawMaxW > bestWeight)) bestWeight = rawMaxW

      for (set in extractSetsFromEntry(item.entry)) {
        if (set.weightKg > 0.0) {
          if (bestWeight == null || set.weightKg > bestWeight) bestWeight = set.weightKg
          val e1rm = computeEpleyE1rm(set.weightKg, set.reps)
          if (e1rm != null && (bestE1rm == null || e1rm > bestE1rm + PR_EPSILON)) {
            bestE1rm = e1rm; bestE1rmW = set.weightKg; bestE1rmR = set.reps; bestE1rmDate = item.dateIso
          }
          for (bucket in REP_MAX_BUCKETS) {
            if (set.reps >= bucket) {
              val cur = bucketBest[bucket]
              if (cur == null || set.weightKg > cur.weightKg + PR_EPSILON || (set.weightKg >= cur.weightKg - PR_EPSILON && set.reps > cur.repsLogged)) {
                bucketBest[bucket] = RepMaxPr(bucket, "$bucket+", set.weightKg, set.reps, item.dateIso)
              }
            }
          }
        } else if (bestBwReps == null || set.reps > bestBwReps) {
          bestBwReps = set.reps; bestBwDate = item.dateIso
        }
      }
    }
    val pctLoads = bestE1rm?.let { e -> PERCENTAGE_STEPS.map { PercentageLoad(it, roundToHalfKg(e * it / 100.0)) } }.orEmpty()
    return MovementPrSummary(
      oldestFirst.size, bestE1rm, bestE1rmW, bestE1rmR, bestE1rmDate, bestWeight,
      bestBwReps, bestBwDate, REP_MAX_BUCKETS.mapNotNull { bucketBest[it] }, pctLoads
    )
  }

  private fun buildWodBenchmarks(oldestFirst: List<DatedEntry>, requestedFormat: WodFormat?): List<WodBenchmarkPoint> {
    val targetFormat = requestedFormat ?: oldestFirst.lastOrNull { it.entry.wodConfig != null }?.entry?.wodConfig?.format ?: return emptyList()
    val filtered = oldestFirst.filter { it.entry.wodConfig?.format == targetFormat }
    if (filtered.isEmpty()) return emptyList()

    val scoreByRounds = targetFormat == WodFormat.AMRAP ||
      ((targetFormat == WodFormat.ROUNDS || targetFormat == WodFormat.EMOM) && filtered.any { (it.entry.wodCompletedRounds ?: 0) > 0 })
    val bestScore: Double? = when {
      targetFormat == WodFormat.FOR_TIME -> filtered.mapNotNull { it.entry.totalDurationSec?.takeIf { s -> s > 0 }?.toDouble() }.minOrNull()
      scoreByRounds -> filtered.mapNotNull { it.entry.wodCompletedRounds?.takeIf { r -> r > 0 }?.toDouble() }.maxOrNull()
      else -> filtered.mapNotNull { maxWodMovementLoad(it.entry) }.maxOrNull()
    }
    return filtered.map { item ->
      val rounds = item.entry.wodCompletedRounds?.takeIf { it > 0 }
      val dur = item.entry.totalDurationSec?.takeIf { it > 0 }
      val load = maxWodMovementLoad(item.entry)
      val isPb = bestScore != null && when {
        targetFormat == WodFormat.FOR_TIME -> dur != null && dur.toDouble() <= bestScore + PR_EPSILON
        scoreByRounds -> rounds != null && rounds.toDouble() >= bestScore - PR_EPSILON
        else -> load != null && load >= bestScore - PR_EPSILON
      }
      WodBenchmarkPoint(item.sessionId, item.dateIso, item.sessionTitle, targetFormat, formatWodScore(targetFormat, rounds, dur, load), rounds, dur, isPb, item.entryIndex)
    }
  }

  private fun matchEntries(sessions: List<WorkoutSession>, itemId: String, exerciseName: String, kind: BlockKind): List<DatedEntry> {
    val cleanId = itemId.trim()
    val targetKey = ExerciseCatalog.canonicalExerciseKey(exerciseName)
    return sessions.sortedWith(compareBy<WorkoutSession>({ it.dateIso }, { it.completedAtEpochMs }))
      .flatMap { s ->
        s.entries.mapNotNull { e ->
          if (ExerciseProgressionAnalyzer.matchesItem(e, cleanId, targetKey, kind)) DatedEntry(s.id, s.dateIso, s.title, e) else null
        }
      }
  }

  private fun extractSetsFromEntry(entry: LoggedEntry): List<ParsedSet> {
    val repsRaw = entry.repsCompleted.orEmpty().trim()
    val weightRaw = entry.weightKg.orEmpty().trim()
    val repParts = if (repsRaw.isEmpty() || SetLogHelper.isSingleParenthesizedGroup(repsRaw)) 1 else SetLogHelper.splitTopLevelCommas(repsRaw).size
    val weightParts = if (weightRaw.isEmpty()) 0 else weightRaw.split('/').size
    val count = maxOf(entry.setsCompleted ?: 1, repParts, weightParts).coerceIn(1, 64)
    val repsList = SetLogHelper.parseSetReps(count, repsRaw)
    val weightsList = SetLogHelper.parseSetWeights(count, weightRaw)
    return (0 until count).flatMap { i ->
      val w = parseSingleSetWeightKg(weightsList[i]) ?: return@flatMap emptyList()
      parseSingleSetRepsList(repsList[i]).map { ParsedSet(it, w) }
    }
  }

  private fun parseSingleSetRepsList(raw: String, depth: Int = 0): List<Int> {
    val token = raw.trim()
    if (token.isEmpty() || token == "-" || depth >= MAX_CLUSTER_DEPTH) return emptyList()
    if (SetLogHelper.isSingleParenthesizedGroup(token)) {
      return parseSingleSetRepsList(token.substring(1, token.lastIndex), depth + 1)
    }
    val parts = SetLogHelper.splitTopLevelCommas(token)
    if (parts.size > 1) return parts.flatMap { parseSingleSetRepsList(it, depth + 1) }
    SetLogHelper.SIMPLE_REPS_REGEX.find(token)?.let { m ->
      return listOfNotNull(m.groupValues[1].toIntOrNull()?.takeIf { it > 0 })
    }
    SetLogHelper.UNILATERAL_REPS_REGEX.find(token)?.let { m ->
      val l = m.groupValues[1].toIntOrNull() ?: return emptyList()
      val r = m.groupValues[2].toIntOrNull() ?: return emptyList()
      return listOfNotNull(minOf(l, r).takeIf { it > 0 })
    }
    return emptyList()
  }

  private fun parseSingleSetWeightKg(raw: String): Double? {
    val token = raw.trim().replace(',', '.')
    if (token.isEmpty() || token == "-" || token.equals("BW", ignoreCase = true)) return 0.0
    val parsed = SetLogHelper.BW_WEIGHT_REGEX.find(token)?.groupValues?.get(2)?.toDoubleOrNull() ?: token.toDoubleOrNull()
    return parsed?.takeIf { it.isFinite() && it >= 0.0 && it <= MAX_VALID_WEIGHT_KG }
  }

  private fun maxWodMovementLoad(entry: LoggedEntry): Double? =
    entry.wodConfig?.movements?.flatMap { ExerciseProgressionAnalyzer.parseWeightValuesKg(it.weightKg) }
      ?.filter { it > 0.0 && it <= MAX_VALID_WEIGHT_KG }?.maxOrNull()

  private fun formatWodScore(format: WodFormat, rounds: Int?, durationSec: Int?, maxLoadKg: Double?): String = when (format) {
    WodFormat.FOR_TIME -> durationSec?.let(::formatSecondsShort) ?: rounds?.let { "$it rds" } ?: "Done"
    WodFormat.AMRAP -> rounds?.let { "$it rds" } ?: durationSec?.let(::formatSecondsShort) ?: "Done"
    WodFormat.ROUNDS, WodFormat.EMOM -> listOfNotNull(rounds?.let { "$it rds" }, durationSec?.let(::formatSecondsShort))
      .joinToString(" · ").ifBlank { maxLoadKg?.let { "@ ${SetLogHelper.formatKg(it)} kg" } ?: "Done" }
  }
}
