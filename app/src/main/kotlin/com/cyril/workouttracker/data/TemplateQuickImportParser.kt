package com.cyril.workouttracker.data

import java.util.UUID

/**
 * Parses multi-line pasted workout lines (e.g. "ATG Split Squat — 5D ×3 @ 50, +" or "Foot Juggling")
 * into structured [TemplateItem] entries for quick in-app template editing.
 */
object TemplateQuickImportParser {

  private const val MAX_IMPORTED_SETS = 12
  private const val MAX_SLUG_LENGTH = 48
  private val LINE_SPLIT_REGEX = Regex("\\s*[—–]\\s*|\\s+-\\s+")
  private val PLYO_KEYWORD_REGEX = Regex("\\b(plyo|jump|jumps|hop|hops|bound|bounds|sprint|sprints|throw|throws)\\b", RegexOption.IGNORE_CASE)
  private val DENSE_REGEX = Regex("\\b5D\\b", RegexOption.IGNORE_CASE)
  private val THREE_X_MAX_REGEX = Regex("\\b3\\s*[×x]\\s*max\\b", RegexOption.IGNORE_CASE)
  private val SETS_PREFIX_REGEX = Regex("^(\\d+)\\s*[×x]", RegexOption.IGNORE_CASE)
  private val REPS_AFTER_X_REGEX = Regex("[×x]\\s*([A-Za-z0-9+() ,]+)")
  private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

  fun parseLines(slotId: String, rawMultiline: String): List<TemplateItem> {
    val prefix = slugify(slotId).ifEmpty { "slot" }
    return rawMultiline
      .lineSequence()
      .map { it.trim().removePrefix("-").removePrefix("•").trim() }
      .filter { it.isNotEmpty() }
      .map { line -> parseSingleLine(prefix, line) }
      .toList()
  }

  fun parseSingleLine(slotPrefix: String, line: String): TemplateItem {
    val cleanLine = line.trim()
    val parts = cleanLine.split(LINE_SPLIT_REGEX, limit = 2)
    val name = parts[0].trim().ifEmpty { cleanLine }
    val detail = if (parts[0].trim().isEmpty()) "" else parts.getOrNull(1)?.trim().orEmpty()
    val safePrefix = slugify(slotPrefix)
    val id = "${safePrefix}_${slugify(name)}_${UUID.randomUUID().toString().take(4)}"

    if (name.contains("interval", ignoreCase = true) || name.contains("cardio", ignoreCase = true)) {
      return TemplateItem(
        id = id,
        exerciseName = name,
        kind = BlockKind.INTERVAL,
        targetPrescription = detail
      )
    }

    if (detail.isEmpty()) {
      val isPlyo = PLYO_KEYWORD_REGEX.containsMatchIn(name)
      return TemplateItem(
        id = id,
        exerciseName = name,
        kind = if (isPlyo) BlockKind.PLYO else BlockKind.SKILL_PREP
      )
    }

    val isDense = DENSE_REGEX.containsMatchIn(detail)
    val isThreeXMax = THREE_X_MAX_REGEX.containsMatchIn(detail)
    val prescBeforeWeight = detail.substringBefore("@").trim().trimEnd(',', '+', '=', '-')
    val setsMatch = SETS_PREFIX_REGEX.find(prescBeforeWeight)
    val parsedSets = (setsMatch?.groupValues?.get(1) ?: prescBeforeWeight)
      .toIntOrNull()
      ?.takeIf { it > 0 }
      ?.coerceAtMost(MAX_IMPORTED_SETS)
    val defaultSets = when {
      isDense -> 5
      isThreeXMax -> 3
      else -> parsedSets
    }
    val repsMatch = REPS_AFTER_X_REGEX.find(prescBeforeWeight)
    val rawParsedReps = repsMatch?.groupValues?.get(1)?.trim().orEmpty()
    val defaultReps = when {
      isThreeXMax && (rawParsedReps.isEmpty() || rawParsedReps.equals("max", ignoreCase = true)) -> "max"
      else -> rawParsedReps
    }

    return TemplateItem(
      id = id,
      exerciseName = name,
      kind = BlockKind.STRENGTH,
      defaultSetMode = when {
        isDense -> SetMode.DENSE
        isThreeXMax -> SetMode.THREE_X_MAX
        else -> SetMode.NORMAL
      },
      targetPrescription = prescBeforeWeight,
      defaultSets = defaultSets,
      defaultReps = defaultReps
    )
  }

  fun slugify(name: String, fallback: String = "item"): String =
    name.lowercase()
      .replace(NON_ALNUM_REGEX, "_")
      .trim('_')
      .take(MAX_SLUG_LENGTH)
      .trim('_')
      .ifEmpty { fallback }
}
