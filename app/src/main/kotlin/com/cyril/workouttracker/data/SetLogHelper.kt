package com.cyril.workouttracker.data

import java.util.Locale
import kotlin.math.roundToLong

/**
 * Pure per-set parsing, formatting, Set-1 cascade, and automatic +/− progression logic
 * for Strength exercises. Encodes per-set reps and weights losslessly into `LoggedEntry`
 * fields (`setsCompleted`, `repsCompleted`, `weightKg`) for byte-exact WTV1 `.wtenc` interop.
 */
object SetLogHelper {

  private const val MAX_PARSE_SETS = 64
  private const val MAX_NESTING_DEPTH = 32
  private const val MAX_WEIGHT_KG = 1_000_000.0
  internal val BW_WEIGHT_REGEX = Regex("^(BW\\s*\\+\\s*|\\+\\s*)(\\d+(?:\\.\\d+)?)$", RegexOption.IGNORE_CASE)
  internal val UNILATERAL_REPS_REGEX = Regex("^(\\d+)\\s*\\+\\s*(\\d+)$")
  internal val SIMPLE_REPS_REGEX = Regex("^(\\d+)(\\+?)$")

  fun defaultSetCount(draft: DraftEntryInput): Int {
    val parsed = draft.setsText.trim().toIntOrNull()
    if (parsed != null && parsed >= 1) return parsed.coerceAtMost(12)
    return when (draft.setMode) {
      SetMode.DENSE -> 5
      SetMode.THREE_X_MAX -> 3
      SetMode.NORMAL -> 2
    }
  }

  fun effectiveSetLogs(draft: DraftEntryInput): List<SetLogInput> {
    if (draft.setLogs.isNotEmpty()) return draft.setLogs
    val count = defaultSetCount(draft)
    val reps = parseSetReps(count, draft.repsText)
    val weights = parseSetWeights(count, draft.weightText)
    return List(count) { idx ->
      SetLogInput(
        reps = reps.getOrElse(idx) { "" },
        weightKg = weights.getOrElse(idx) { "" }
      )
    }
  }

  fun isSingleParenthesizedGroup(s: String): Boolean {
    val trimmed = s.trim()
    if (trimmed.length < 2 || trimmed.first() != '(' || trimmed.last() != ')') return false
    var depth = 0
    for (i in trimmed.indices) {
      when (trimmed[i]) {
        '(' -> depth++
        ')' -> {
          depth--
          if (depth < 0) return false
          if (depth == 0 && i < trimmed.lastIndex) return false
        }
      }
    }
    return depth == 0
  }

  fun splitTopLevelCommas(s: String): List<String> {
    val parts = mutableListOf<String>()
    var depth = 0
    var start = 0
    for (i in s.indices) {
      when (s[i]) {
        '(' -> depth++
        ')' -> depth = (depth - 1).coerceAtLeast(0)
        ',' -> if (depth == 0) {
          parts.add(s.substring(start, i))
          start = i + 1
        }
      }
    }
    parts.add(s.substring(start))
    return parts
  }

  fun parseSetReps(setsCount: Int, rawReps: String): List<String> {
    val safeCount = setsCount.coerceIn(1, MAX_PARSE_SETS)
    val trimmed = rawReps.trim()
    if (trimmed.isEmpty() || trimmed == "-") return List(safeCount) { "" }
    if (isSingleParenthesizedGroup(trimmed)) {
      return List(safeCount) { trimmed }
    }
    val topItems = splitTopLevelCommas(trimmed).map { tok ->
      val t = tok.trim()
      if (t == "-") "" else t
    }
    return if (topItems.size > 1) {
      val fallback = topItems.last()
      List(safeCount) { idx -> topItems.getOrElse(idx) { fallback } }
    } else {
      List(safeCount) { trimmed }
    }
  }

  fun formatSetReps(perSetReps: List<String>): String {
    val cleaned = perSetReps.map { it.trim() }
    if (cleaned.all { it.isEmpty() }) return ""
    val first = cleaned.first()
    if (cleaned.all { it == first }) {
      return if (cleaned.size > 1 && splitTopLevelCommas(first).size > 1 && !isSingleParenthesizedGroup(first)) {
        "($first)"
      } else {
        first
      }
    }
    return cleaned.joinToString(", ") { entry ->
      when {
        entry.isEmpty() -> "-"
        splitTopLevelCommas(entry).size > 1 && !isSingleParenthesizedGroup(entry) -> "($entry)"
        else -> entry
      }
    }
  }

  fun parseSetWeights(setsCount: Int, rawWeight: String): List<String> {
    val safeCount = setsCount.coerceIn(1, MAX_PARSE_SETS)
    val trimmed = rawWeight.trim()
    if (trimmed.isEmpty() || trimmed == "-") return List(safeCount) { "" }
    val parts = trimmed.split('/').map { tok ->
      val t = tok.trim()
      if (t == "-") "" else t
    }
    return if (parts.size > 1) {
      val fallback = parts.last()
      List(safeCount) { idx -> parts.getOrElse(idx) { fallback } }
    } else {
      List(safeCount) { trimmed }
    }
  }

  fun formatSetWeights(perSetWeights: List<String>): String {
    val cleaned = perSetWeights.map { it.trim() }
    if (cleaned.all { it.isEmpty() }) return ""
    val first = cleaned.first()
    if (cleaned.all { it == first }) return first
    return cleaned.joinToString(" / ") { it.ifEmpty { "-" } }
  }

  fun updateSetReps(
    draft: DraftEntryInput,
    setIndex: Int,
    newReps: String,
    markCompleted: Boolean = true
  ): DraftEntryInput {
    val current = effectiveSetLogs(draft)
    if (setIndex !in current.indices) return draft
    val prevSet0 = current[0].reps
    val updated = current.mapIndexed { idx, row ->
      when {
        idx == setIndex -> row.copy(reps = newReps)
        setIndex == 0 && row.reps == prevSet0 -> row.copy(reps = newReps)
        else -> row
      }
    }
    return syncDraftFromSetLogs(draft, updated, markCompleted)
  }

  fun updateSetWeight(
    draft: DraftEntryInput,
    setIndex: Int,
    newWeight: String,
    markCompleted: Boolean = true
  ): DraftEntryInput {
    val current = effectiveSetLogs(draft)
    if (setIndex !in current.indices) return draft
    val prevSet0 = current[0].weightKg
    val updated = current.mapIndexed { idx, row ->
      when {
        idx == setIndex -> row.copy(weightKg = newWeight)
        setIndex == 0 && row.weightKg == prevSet0 -> row.copy(weightKg = newWeight)
        else -> row
      }
    }
    return syncDraftFromSetLogs(draft, updated, markCompleted)
  }

  fun addSet(
    draft: DraftEntryInput,
    maxSets: Int = 12,
    markCompleted: Boolean = true
  ): DraftEntryInput {
    val current = effectiveSetLogs(draft)
    val safeMax = maxSets.coerceIn(1, MAX_PARSE_SETS)
    if (current.size >= safeMax) return draft
    val appended = current + (current.lastOrNull() ?: SetLogInput())
    return syncDraftFromSetLogs(draft, appended, markCompleted)
  }

  fun removeLastSet(
    draft: DraftEntryInput,
    markCompleted: Boolean = true
  ): DraftEntryInput {
    val current = effectiveSetLogs(draft)
    if (current.size <= 1) return draft
    return syncDraftFromSetLogs(draft, current.dropLast(1), markCompleted)
  }

  /**
   * Applies automatic `+` / `−` progression when hydrating a new draft from [rawWeight]/[rawReps]:
   * - Weighted exercises (`rawWeight` non-blank) adjust weight by +/- [weightStepKg], leaving reps unchanged.
   * - Unweighted / bodyweight exercises (`rawWeight` blank) adjust numeric rep targets by +/- [repStep].
   * - `EQUAL` and `NONE` preserve values verbatim.
   */
  fun applyProgression(
    rawWeight: String?,
    rawReps: String?,
    signal: ProgressionSignal,
    weightStepKg: Double = 2.5,
    repStep: Int = 1
  ): Pair<String, String> {
    val cleanWeight = rawWeight.orEmpty().trim()
    val cleanReps = rawReps.orEmpty().trim()
    if (signal != ProgressionSignal.PLUS && signal != ProgressionSignal.MINUS) {
      return cleanWeight to cleanReps
    }
    val sign = if (signal == ProgressionSignal.PLUS) 1 else -1

    if (cleanWeight.isNotEmpty() && !cleanWeight.equals("BW", ignoreCase = true)) {
      val safeStep = (if (weightStepKg.isFinite()) weightStepKg.coerceIn(0.25, 20.0) else 2.5) * sign
      val parts = cleanWeight.split('/').map { adjustWeightToken(it.trim(), safeStep) }
      val nextWeight = if (parts.size > 1) formatSetWeights(parts) else parts.first()
      return nextWeight to cleanReps
    }

    val safeRepDelta = repStep.coerceIn(1, 10) * sign
    val nextReps = if (cleanReps.isNotEmpty()) adjustRepsExpression(cleanReps, safeRepDelta) else ""
    return cleanWeight to nextReps
  }

  fun formatKg(value: Double): String {
    if (!value.isFinite()) return "0"
    val rounded = (value.coerceIn(0.0, MAX_WEIGHT_KG) * 100.0).roundToLong() / 100.0
    val formatted = String.format(Locale.US, "%.2f", rounded)
    return if (formatted.contains('.')) formatted.trimEnd('0').trimEnd('.') else formatted
  }

  private fun adjustWeightToken(token: String, deltaKg: Double): String {
    if (token.isEmpty() || token == "-") return token
    val normalized = token.replace(',', '.')
    val bwMatch = BW_WEIGHT_REGEX.find(normalized)
    if (bwMatch != null) {
      val prefix = if (bwMatch.groupValues[1].startsWith("BW", ignoreCase = true)) "BW+" else "+"
      val num = bwMatch.groupValues[2].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return token
      return "$prefix${formatKg((num + deltaKg).coerceAtLeast(0.0))}"
    }
    val plain = normalized.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return token
    return formatKg((plain + deltaKg).coerceAtLeast(0.0))
  }

  private fun adjustRepsExpression(raw: String, deltaReps: Int, depth: Int = 0): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed == "-" || depth >= MAX_NESTING_DEPTH) return trimmed
    if (trimmed.equals("max", ignoreCase = true) || trimmed.equals("amrap", ignoreCase = true)) {
      return trimmed
    }
    if (isSingleParenthesizedGroup(trimmed)) {
      val inner = trimmed.substring(1, trimmed.lastIndex)
      return "(${adjustRepsExpression(inner, deltaReps, depth + 1)})"
    }
    val topItems = splitTopLevelCommas(trimmed)
    if (topItems.size > 1) {
      return topItems.joinToString(", ") { adjustRepsExpression(it, deltaReps, depth + 1) }
    }
    // Unilateral split like "5+5"
    val unilateral = UNILATERAL_REPS_REGEX.find(trimmed)
    if (unilateral != null) {
      val leftBase = unilateral.groupValues[1].toIntOrNull() ?: return trimmed
      val rightBase = unilateral.groupValues[2].toIntOrNull() ?: return trimmed
      val left = (leftBase.toLong() + deltaReps).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
      val right = (rightBase.toLong() + deltaReps).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
      return "$left+$right"
    }
    // Plain number or AMRAP "+" suffix like "10" or "8+"
    val simple = SIMPLE_REPS_REGEX.find(trimmed)
    if (simple != null) {
      val base = simple.groupValues[1].toIntOrNull() ?: return trimmed
      val next = (base.toLong() + deltaReps).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
      return "$next${simple.groupValues[2]}"
    }
    return trimmed
  }

  private fun syncDraftFromSetLogs(
    draft: DraftEntryInput,
    logs: List<SetLogInput>,
    markCompleted: Boolean
  ): DraftEntryInput {
    return draft.copy(
      isCompleted = if (markCompleted) true else draft.isCompleted,
      setsText = logs.size.toString(),
      repsText = formatSetReps(logs.map { it.reps }),
      weightText = formatSetWeights(logs.map { it.weightKg }),
      setLogs = logs
    )
  }
}
