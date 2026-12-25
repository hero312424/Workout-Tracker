package com.cyril.workouttracker.data

import com.cyril.workouttracker.i18n.AppLanguage
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

@Serializable
enum class WeekParity {
  A,
  B
}

@Serializable
enum class BlockKind {
  SKILL_PREP,
  PLYO,
  STRENGTH,
  INTERVAL,
  WOD
}

@Serializable
enum class SetMode {
  NORMAL,
  DENSE,
  THREE_X_MAX
}

@Serializable
enum class WorkoutTimeMode {
  FULL,
  HALF_SETS,
  PLYO_AND_5D,
  QUICK_KB;

  fun chipLabel(lang: AppLanguage = AppLanguage.EN): String = when (this) {
    FULL -> lang.pick("Full", "Voll")
    HALF_SETS -> lang.pick("½ Sets", "½ Sätze")
    PLYO_AND_5D -> "Plyo + 5D"
    QUICK_KB -> "Quick KB"
  }

  fun sessionSuffix(lang: AppLanguage = AppLanguage.EN): String = when (this) {
    FULL -> ""
    HALF_SETS -> lang.pick(" • ½ Sets", " • ½ Sätze")
    PLYO_AND_5D -> " • Plyo + 5D"
    QUICK_KB -> " • Quick KB"
  }
}

@Serializable
enum class ProgressionSignal {
  PLUS,
  EQUAL,
  MINUS,
  NONE;

  fun symbol(): String = when (this) {
    PLUS -> "+"
    EQUAL -> "="
    MINUS -> "−"
    NONE -> "·"
  }
}

@Serializable
data class TemplateItem(
  val id: String,
  val exerciseName: String,
  val kind: BlockKind = BlockKind.STRENGTH,
  val defaultSetMode: SetMode = SetMode.NORMAL,
  val targetPrescription: String = "",
  val defaultSets: Int? = null,
  val defaultReps: String = "",
  val defaultIntervals: Int? = null,
  val defaultWorkSec: Int? = null,
  val defaultRestSec: Int? = null,
  val kbSwapName: String = "",
  val quickOverrideId: String = "",
  val quickOverrideReps: String = "",
  val wodConfig: WodConfig? = null
)

@Serializable
data class DayTemplate(
  val slotId: String,
  val week: WeekParity,
  val dayOfWeek: Int, // 1 = Monday .. 7 = Sunday
  val title: String,
  val items: List<TemplateItem> = emptyList(),
  val archivedItems: List<TemplateItem> = emptyList(),
  val updatedAtEpochMs: Long = 0L
) {
  companion object {
    const val REST_OPEN_SLOT_ID = "REST_OPEN"
    fun slotIdFor(week: WeekParity, dayOfWeek: Int): String = "${week.name}_$dayOfWeek"
  }
}

@Serializable
data class LoggedEntry(
  val itemId: String,
  val exerciseName: String,
  val kind: BlockKind = BlockKind.STRENGTH,
  val setMode: SetMode? = null,
  val setsCompleted: Int? = null,
  val repsCompleted: String? = null,
  val weightKg: String? = null,
  val intervals: Int? = null,
  val workSec: Int? = null,
  val restSec: Int? = null,
  val avgPowerWatts: Int? = null,
  val totalDurationSec: Int? = null,
  val difficultyNote: String = "",
  val progressionSignal: ProgressionSignal = ProgressionSignal.NONE,
  val loggedDateIso: String = "",
  val wodConfig: WodConfig? = null,
  val wodCompletedRounds: Int? = null,
  val roundSplitsSec: List<Int> = emptyList(),
  val roundAvgHrBpm: List<Int> = emptyList()
) {
  fun toDraftEntryInput(): DraftEntryInput {
    val durationMin = totalDurationSec?.let(::formatSecondsToMinutesText).orEmpty()
    return DraftEntryInput(
      itemId = itemId,
      exerciseName = exerciseName,
      kind = kind,
      isCompleted = true,
      setMode = setMode ?: SetMode.NORMAL,
      setsText = setsCompleted?.toString().orEmpty(),
      repsText = repsCompleted.orEmpty(),
      weightText = weightKg.orEmpty(),
      intervalsText = intervals?.toString().orEmpty(),
      workSecText = workSec?.toString().orEmpty(),
      restSecText = restSec?.toString().orEmpty(),
      avgPowerText = avgPowerWatts?.toString().orEmpty(),
      durationMinText = durationMin,
      difficultyNote = difficultyNote,
      progressionSignal = progressionSignal,
      wodConfig = wodConfig,
      wodCompletedRoundsText = wodCompletedRounds?.toString().orEmpty(),
      roundSplitsSec = roundSplitsSec,
      roundAvgHrBpm = roundAvgHrBpm
    )
  }
}

@Serializable
data class SetLogInput(
  val reps: String = "",
  val weightKg: String = ""
)

@Serializable
data class DraftEntryInput(
  val itemId: String,
  val exerciseName: String,
  val kind: BlockKind,
  val isCompleted: Boolean = false,
  val setMode: SetMode = SetMode.NORMAL,
  val setsText: String = "",
  val repsText: String = "",
  val weightText: String = "",
  val intervalsText: String = "",
  val workSecText: String = "",
  val restSecText: String = "",
  val avgPowerText: String = "",
  val durationMinText: String = "",
  val difficultyNote: String = "",
  val progressionSignal: ProgressionSignal = ProgressionSignal.NONE,
  val setLogs: List<SetLogInput> = emptyList(),
  val wodConfig: WodConfig? = null,
  val wodCompletedRoundsText: String = "",
  val roundSplitsSec: List<Int> = emptyList(),
  val roundAvgHrBpm: List<Int> = emptyList()
) {
  fun toLoggedEntry(dateIso: String): LoggedEntry {
    val workSec = parseDurationToSeconds(workSecText)
    val restSec = parseDurationToSeconds(restSecText)
    val totalSec = parseMinutesToSeconds(durationMinText)
      ?: if (workSec != null && intervalsText.toIntOrNull() != null) {
        val count = intervalsText.toInt()
        count * workSec + (count - 1).coerceAtLeast(0) * (restSec ?: 0)
      } else null

    val hasExplicitSetLogs = kind == BlockKind.STRENGTH && setLogs.isNotEmpty()
    val resolvedSetsCompleted = if (hasExplicitSetLogs) {
      setLogs.size
    } else {
      setsText.trim().toIntOrNull()
    }
    val resolvedReps = if (hasExplicitSetLogs) {
      SetLogHelper.formatSetReps(setLogs.map { it.reps }).takeIf { it.isNotEmpty() }
    } else {
      repsText.trim().takeIf { it.isNotEmpty() }
    }
    val resolvedWeight = if (hasExplicitSetLogs) {
      SetLogHelper.formatSetWeights(setLogs.map { it.weightKg }).takeIf { it.isNotEmpty() }
    } else {
      weightText.trim().takeIf { it.isNotEmpty() }
    }

    return LoggedEntry(
      itemId = itemId,
      exerciseName = exerciseName.trim(),
      kind = kind,
      setMode = if (kind == BlockKind.STRENGTH) setMode else null,
      setsCompleted = resolvedSetsCompleted,
      repsCompleted = resolvedReps,
      weightKg = resolvedWeight,
      intervals = intervalsText.trim().toIntOrNull(),
      workSec = workSec,
      restSec = restSec,
      avgPowerWatts = avgPowerText.trim().toIntOrNull(),
      totalDurationSec = totalSec,
      difficultyNote = difficultyNote.trim(),
      progressionSignal = progressionSignal,
      loggedDateIso = dateIso,
      wodConfig = if (kind == BlockKind.WOD) (wodConfig ?: WodConfig()).sanitized() else null,
      wodCompletedRounds = if (kind == BlockKind.WOD) {
        wodCompletedRoundsText.trim().toIntOrNull()?.takeIf { it > 0 }
      } else null,
      roundSplitsSec = roundSplitsSec,
      roundAvgHrBpm = roundAvgHrBpm
    )
  }
}

fun parseMinutesToSeconds(raw: String, maxMinutes: Double = 1440.0): Int? {
  val mins = raw.trim().replace(',', '.').toDoubleOrNull() ?: return null
  if (!mins.isFinite() || mins !in 0.0..maxMinutes) return null
  return (mins * 60.0).roundToInt()
}

fun parseDurationToSeconds(raw: String): Int? {
  val trimmed = raw.trim()
  if (trimmed.isEmpty()) return null
  if (trimmed.contains(":")) {
    val parts = trimmed.split(":")
    if (parts.size == 2) {
      val mins = parts[0].trim().toLongOrNull() ?: return null
      val secs = parts[1].trim().toLongOrNull() ?: return null
      if (mins < 0L || secs < 0L || mins > Int.MAX_VALUE / 60L) return null
      val total = mins * 60L + secs
      return if (total in 0L..Int.MAX_VALUE.toLong()) total.toInt() else null
    }
  }
  if (trimmed.endsWith("s", ignoreCase = true)) {
    return trimmed.dropLast(1).trim().toIntOrNull()?.takeIf { it >= 0 }
  }
  if (trimmed.endsWith("m", ignoreCase = true)) {
    return parseMinutesToSeconds(trimmed.dropLast(1))
  }
  return trimmed.toIntOrNull()?.takeIf { it >= 0 }
}

fun formatSecondsToMinutesText(seconds: Int): String {
  val sec = seconds.coerceAtLeast(0)
  return when {
    sec % 60 == 0 -> (sec / 60).toString()
    (sec * 10) % 60 == 0 -> String.format(Locale.US, "%.1f", sec / 60.0)
    else -> String.format(Locale.US, "%.2f", sec / 60.0)
  }
}

fun formatSecondsShort(seconds: Int): String {
  val safe = seconds.coerceAtLeast(0)
  val mins = safe / 60
  val secs = safe % 60
  return String.format(Locale.US, "%d:%02d", mins, secs)
}

@Serializable
data class WorkoutSession(
  val id: String,
  val dateIso: String,
  val completedAtEpochMs: Long,
  val updatedAtEpochMs: Long = 0L,
  val sourceSlotId: String? = null,
  val title: String,
  val entries: List<LoggedEntry> = emptyList(),
  val avgHrBpm: Int? = null,
  val peakHrBpm: Int? = null,
  val hrZoneSec: List<Int> = emptyList(),
  val sessionRpe: Int? = null
) {
  companion object {
    const val MIN_RPE = 1
    const val MAX_RPE = 10
    const val DEFAULT_RPE = 7
    fun sanitizeRpe(rpe: Int?): Int? = rpe?.coerceIn(MIN_RPE, MAX_RPE)
  }
}

@Serializable
data class CustomWorkoutMode(
  val id: String,
  val name: String,
  val kinds: Set<BlockKind>,
  val strengthSetModes: Set<SetMode> = SetMode.entries.toSet(),
  val halveNormalSets: Boolean = false,
  val updatedAtEpochMs: Long = 0L
) {
  fun sanitized(): CustomWorkoutMode {
    val cleanId = id.trim().replace('|', '_').ifEmpty { "cm_default" }
    val cleanName = name.trim().ifEmpty { "Custom" }
    val cleanKinds = kinds.ifEmpty { setOf(BlockKind.STRENGTH) }
    val hasStrength = BlockKind.STRENGTH in cleanKinds
    val cleanSetModes = if (hasStrength) strengthSetModes.ifEmpty { SetMode.entries.toSet() } else SetMode.entries.toSet()
    return copy(
      id = cleanId,
      name = cleanName,
      kinds = cleanKinds,
      strengthSetModes = cleanSetModes,
      halveNormalSets = halveNormalSets && hasStrength && SetMode.NORMAL in cleanSetModes
    )
  }
}

@Serializable
data class ActiveWorkoutDraftsSnapshot(
  val draftsBySlot: Map<String, List<DraftEntryInput>> = emptyMap(),
  val isCustomMode: Boolean = false,
  val customWorkoutTitle: String = "Custom Session",
  val selectedWeek: WeekParity? = null,
  val selectedDayOfWeek: Int? = null,
  val selectedTimeMode: WorkoutTimeMode = WorkoutTimeMode.FULL,
  val selectedCustomModeId: String? = null,
  val savedAtEpochMs: Long = 0L
)

@Serializable
enum class TimerStageType {
  EMOM,
  INTERVAL,
  FOR_TIME,
  AMRAP,
  TRANSITION_REST
}

@Serializable
data class TimerStageConfig(
  val id: String,
  val label: String,
  val type: TimerStageType,
  val rounds: Int = 1,
  val intervalSec: Int = 60,
  val workSec: Int = 40,
  val restSec: Int = 20,
  val durationSec: Int = 600, // used by FOR_TIME cap (0 = no cap), AMRAP duration, or TRANSITION_REST
  val wodConfig: WodConfig? = null
)

@Serializable
data class TimerPreset(
  val id: String,
  val name: String,
  val prepCountdownSec: Int = 10,
  val stages: List<TimerStageConfig>,
  val updatedAtEpochMs: Long = 0L
)

@Serializable
data class AppSettings(
  val anchorMondayIso: String = "2026-11-16",
  val weightStepKg: Double = 2.5,
  val repStep: Int = 1,
  val normalRestSec: Int = DEFAULT_NORMAL_REST_SEC,
  val updatedAtEpochMs: Long = 0L,
  val maxHrBpm: Int = DEFAULT_MAX_HR_BPM,
  val languageCode: String = AppLanguage.EN.code,
  val defaultStrengthProgressionSignal: ProgressionSignal = ProgressionSignal.EQUAL
) {
  val appLanguage: AppLanguage get() = AppLanguage.fromCode(languageCode)

  fun sanitized(): AppSettings = copy(
    weightStepKg = clampWeightStepKg(weightStepKg),
    repStep = clampRepStep(repStep),
    normalRestSec = clampNormalRestSec(normalRestSec),
    maxHrBpm = clampMaxHrBpm(maxHrBpm),
    languageCode = AppLanguage.fromCode(languageCode).code,
    defaultStrengthProgressionSignal = clampDefaultStrengthProgressionSignal(defaultStrengthProgressionSignal)
  )

  companion object {
    const val MIN_WEIGHT_STEP_KG = 0.25
    const val MAX_WEIGHT_STEP_KG = 20.0
    const val DEFAULT_WEIGHT_STEP_KG = 2.5
    const val MIN_REP_STEP = 1
    const val MAX_REP_STEP = 10
    const val MIN_NORMAL_REST_SEC = 60
    const val MAX_NORMAL_REST_SEC = 240
    const val DEFAULT_NORMAL_REST_SEC = 120
    const val MIN_MAX_HR_BPM = 140
    const val MAX_MAX_HR_BPM = 220
    const val DEFAULT_MAX_HR_BPM = 190

    fun clampWeightStepKg(weightStepKg: Double): Double {
      val safe = if (weightStepKg.isFinite()) weightStepKg else DEFAULT_WEIGHT_STEP_KG
      return (safe.coerceIn(MIN_WEIGHT_STEP_KG, MAX_WEIGHT_STEP_KG) * 4.0).roundToInt() / 4.0
    }

    fun clampRepStep(repStep: Int): Int = repStep.coerceIn(MIN_REP_STEP, MAX_REP_STEP)

    fun clampNormalRestSec(seconds: Int): Int =
      seconds.coerceIn(MIN_NORMAL_REST_SEC, MAX_NORMAL_REST_SEC)

    fun clampMaxHrBpm(bpm: Int): Int = bpm.coerceIn(MIN_MAX_HR_BPM, MAX_MAX_HR_BPM)

    fun clampDefaultStrengthProgressionSignal(signal: ProgressionSignal): ProgressionSignal =
      if (signal == ProgressionSignal.PLUS) ProgressionSignal.PLUS else ProgressionSignal.EQUAL
  }
}

@Serializable
data class DriveVaultConfig(
  val uriString: String = "",
  val displayName: String = "",
  val sealedPassphraseBase64: String = "",
  val sealedIvBase64: String = "",
  val lastSyncedEpochMs: Long = 0L
) {
  val hasUri: Boolean get() = uriString.isNotBlank()
  val hasKey: Boolean get() = sealedPassphraseBase64.isNotBlank() && sealedIvBase64.isNotBlank()
}

sealed interface DriveSyncStatus {
  data object Unconfigured : DriveSyncStatus
  data object KeySetAwaitingFile : DriveSyncStatus
  data class FileLinkedAwaitingKey(val fileName: String) : DriveSyncStatus
  data class Syncing(val fileName: String) : DriveSyncStatus
  data class Synced(val fileName: String, val lastSyncedEpochMs: Long) : DriveSyncStatus
  data class Error(val fileName: String, val message: String) : DriveSyncStatus
}

@Serializable
data class DateSlotOverride(
  val dateIso: String,
  val targetSlotId: String, // e.g. "A_1", "B_3", "REST_OPEN", or "" when cleared back to default
  val updatedAtEpochMs: Long = 0L
)

@Serializable
data class PersistedAppState(
  val seededVersion: Int = 1,
  val settings: AppSettings = AppSettings(),
  val templates: Map<String, DayTemplate> = emptyMap(),
  val dateSlotOverrides: Map<String, DateSlotOverride> = emptyMap(),
  val sessions: List<WorkoutSession> = emptyList(),
  val seedBaselines: Map<String, LoggedEntry> = emptyMap(),
  val latestByItem: Map<String, LoggedEntry> = emptyMap(),
  val timerPresets: List<TimerPreset> = emptyList(),
  val customWorkoutModes: List<CustomWorkoutMode> = emptyList(),
  val deletedSessionIds: Map<String, Long> = emptyMap(),
  val deletedPresetIds: Map<String, Long> = emptyMap(),
  val deletedCustomModeIds: Map<String, Long> = emptyMap()
)
