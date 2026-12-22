package com.cyril.workouttracker.timer

import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.data.parseDurationToSeconds
import com.cyril.workouttracker.data.parseMinutesToSeconds
import java.util.Locale

enum class SoundCueType {
  NONE,
  LOW_BEEP,         // 3, 2, 1 countdown tick
  TEN_SEC_WARNING,  // 10s warning double-beep before prep end, full minute, or phase end
  HIGH_BEEP,        // GO / Next minute / Work-Rest switch
  HALFWAY,          // Subtle double-pip at 50% of AMRAP/FOR_TIME stage >= 2 min
  STAGE_TRANSITION, // Rising triad when advancing between chained COMBINED stages
  FINISH_BEEP       // Workout complete triple-beep
}

enum class ActivePhaseKind {
  PREP,
  WORK,
  REST,
  TRANSITION,
  COMPLETE
}

data class LinkedTimerOrigin(
  val draftKey: String,
  val itemId: String,
  val exerciseName: String,
  val initialAvgPowerText: String = "",
  val initialDifficultyNote: String = "",
  val initialSignal: ProgressionSignal = ProgressionSignal.EQUAL
)

data class TimerRuntimeSnapshot(
  val presetName: String = "",
  val phaseKind: ActivePhaseKind = ActivePhaseKind.PREP,
  val stageIndex: Int = 0,
  val totalStages: Int = 1,
  val stageLabel: String = "",
  val nextStageLabel: String? = null,
  val stageType: TimerStageType = TimerStageType.EMOM,
  val currentRound: Int = 1,
  val totalRounds: Int = 1,
  val displaySeconds: Int = 0, // counts down for EMOM/INTERVAL/AMRAP/PREP/REST; counts up for FOR_TIME
  val phaseProgress: Float = 0f,
  val totalWorkoutElapsedSec: Int = 0,
  val manualCounter: Int = 0,
  val countdownBannerSeconds: Int? = null,
  val isRunning: Boolean = false,
  val isCompleted: Boolean = false,
  val activeMovementLines: List<String> = emptyList(),
  val nextMovementLines: List<String> = emptyList(),
  val stageDurationSec: Int = 0
)

object TimerEngine {

  private fun countdownWindow(remSec: Int): Int? =
    if (remSec <= 0) null else (remSec % 60).takeIf { it in 1..10 }

  /**
   * Computes total planned duration of a single stage in ms.
   * For [TimerStageType.FOR_TIME] with durationSec <= 0 (uncapped), uses 3600s ceiling until manually finished.
   */
  fun stagePlannedDurationMs(stage: TimerStageConfig, earlyFinishSec: Int? = null): Long {
    if (earlyFinishSec != null) return earlyFinishSec.coerceAtLeast(0) * 1000L
    return when (stage.type) {
      TimerStageType.EMOM -> stage.rounds.coerceAtLeast(1) * stage.intervalSec.coerceAtLeast(5) * 1000L
      TimerStageType.INTERVAL -> {
        val r = stage.rounds.coerceAtLeast(1)
        val work = stage.workSec.coerceAtLeast(1) * 1000L
        val rest = stage.restSec.coerceAtLeast(0) * 1000L
        r * work + (r - 1) * rest
      }
      TimerStageType.FOR_TIME -> {
        val cap = if (stage.durationSec > 0) stage.durationSec else 3600
        cap * 1000L
      }
      TimerStageType.AMRAP, TimerStageType.TRANSITION_REST -> {
        stage.durationSec.coerceAtLeast(1) * 1000L
      }
    }
  }

  private fun prepSnapshot(
    preset: TimerPreset,
    safeElapsedMs: Long,
    prepMs: Long,
    manualCounter: Int,
    isRunning: Boolean
  ): TimerRuntimeSnapshot {
    val first = preset.stages.first()
    val remSec = ceilSeconds(prepMs - safeElapsedMs)
    val firstTotalRounds = first.rounds.coerceAtLeast(1)
    val upcomingLines = first.wodConfig?.activeAndNextMovementLines(1, firstTotalRounds)?.first.orEmpty()
    return TimerRuntimeSnapshot(
      presetName = preset.name,
      phaseKind = ActivePhaseKind.PREP,
      stageIndex = 0,
      totalStages = preset.stages.size,
      stageLabel = "Get Ready",
      nextStageLabel = first.label,
      stageType = first.type,
      currentRound = 1,
      totalRounds = firstTotalRounds,
      displaySeconds = remSec,
      phaseProgress = (safeElapsedMs.toFloat() / prepMs.toFloat()).coerceIn(0f, 1f),
      totalWorkoutElapsedSec = 0,
      manualCounter = manualCounter,
      countdownBannerSeconds = remSec.takeIf { it in 1..10 },
      isRunning = isRunning,
      isCompleted = false,
      nextMovementLines = upcomingLines
    )
  }

  private fun completedSnapshot(
    preset: TimerPreset,
    totalDurationMs: Long,
    manualCounter: Int
  ): TimerRuntimeSnapshot {
    val lastStage = preset.stages.last()
    val totalSec = (totalDurationMs / 1000L).toInt()
    val rounds = lastStage.rounds.coerceAtLeast(1)
    return TimerRuntimeSnapshot(
      presetName = preset.name,
      phaseKind = ActivePhaseKind.COMPLETE,
      stageIndex = preset.stages.lastIndex,
      totalStages = preset.stages.size,
      stageLabel = "Workout Complete",
      nextStageLabel = null,
      stageType = lastStage.type,
      currentRound = rounds,
      totalRounds = rounds,
      displaySeconds = totalSec,
      phaseProgress = 1f,
      totalWorkoutElapsedSec = totalSec,
      manualCounter = manualCounter,
      isRunning = false,
      isCompleted = true
    )
  }

  fun evaluate(
    preset: TimerPreset,
    elapsedMs: Long,
    isRunning: Boolean,
    manualCounter: Int = 0,
    earlyFinishedStagesSec: Map<Int, Int> = emptyMap()
  ): TimerRuntimeSnapshot {
    if (preset.stages.isEmpty()) {
      return TimerRuntimeSnapshot(presetName = preset.name, phaseKind = ActivePhaseKind.COMPLETE, isCompleted = true)
    }

    val prepMs = preset.prepCountdownSec.coerceAtLeast(0) * 1000L
    val safeElapsed = elapsedMs.coerceAtLeast(0L)
    if (safeElapsed < prepMs) {
      return prepSnapshot(preset, safeElapsed, prepMs, manualCounter, isRunning)
    }

    val workoutElapsedMs = safeElapsed - prepMs
    var cursorMs = 0L
    preset.stages.forEachIndexed { idx, stage ->
      val stageLenMs = stagePlannedDurationMs(stage, earlyFinishedStagesSec[idx])
      val stageEndMs = cursorMs + stageLenMs
      if (workoutElapsedMs < stageEndMs) {
        return evaluateInsideStage(
          presetName = preset.name,
          stage = stage,
          stageIndex = idx,
          totalStages = preset.stages.size,
          nextStageLabel = preset.stages.getOrNull(idx + 1)?.label,
          inStageMs = workoutElapsedMs - cursorMs,
          stageLenMs = stageLenMs,
          totalWorkoutElapsedSec = (workoutElapsedMs / 1000L).toInt(),
          manualCounter = manualCounter,
          isRunning = isRunning
        )
      }
      cursorMs = stageEndMs
    }
    return completedSnapshot(preset, cursorMs, manualCounter)
  }

  private fun evaluateInsideStage(
    presetName: String,
    stage: TimerStageConfig,
    stageIndex: Int,
    totalStages: Int,
    nextStageLabel: String?,
    inStageMs: Long,
    stageLenMs: Long,
    totalWorkoutElapsedSec: Int,
    manualCounter: Int,
    isRunning: Boolean
  ): TimerRuntimeSnapshot {
    val base = TimerRuntimeSnapshot(
      presetName = presetName,
      phaseKind = ActivePhaseKind.WORK,
      stageIndex = stageIndex,
      totalStages = totalStages,
      stageLabel = stage.label,
      nextStageLabel = nextStageLabel,
      stageType = stage.type,
      totalWorkoutElapsedSec = totalWorkoutElapsedSec,
      manualCounter = manualCounter,
      isRunning = isRunning,
      stageDurationSec = if (stage.type == TimerStageType.FOR_TIME && stage.durationSec <= 0) 0 else (stageLenMs / 1000L).toInt()
    )
    return when (stage.type) {
      TimerStageType.EMOM -> evaluateEmomStage(base, stage, inStageMs)
      TimerStageType.INTERVAL -> evaluateIntervalStage(base, stage, nextStageLabel, inStageMs)
      TimerStageType.FOR_TIME -> evaluateForTimeStage(base, stage, inStageMs, stageLenMs, manualCounter)
      TimerStageType.AMRAP, TimerStageType.TRANSITION_REST -> {
        val remSec = ceilSeconds(stageLenMs - inStageMs)
        val isRest = stage.type == TimerStageType.TRANSITION_REST
        val (activeLines, nextLines) = if (isRest) {
          emptyList<String>() to emptyList()
        } else {
          stage.wodConfig?.activeAndNextMovementLines(manualCounter + 1, 1)
            ?: (emptyList<String>() to emptyList())
        }
        base.copy(
          phaseKind = if (isRest) ActivePhaseKind.TRANSITION else ActivePhaseKind.WORK,
          currentRound = if (isRest) 1 else manualCounter,
          totalRounds = 1,
          displaySeconds = remSec,
          phaseProgress = (inStageMs.toFloat() / stageLenMs.toFloat()).coerceIn(0f, 1f),
          countdownBannerSeconds = countdownWindow(remSec),
          activeMovementLines = activeLines,
          nextMovementLines = nextLines
        )
      }
    }
  }

  private fun evaluateEmomStage(
    base: TimerRuntimeSnapshot,
    stage: TimerStageConfig,
    inStageMs: Long
  ): TimerRuntimeSnapshot {
    val intervalMs = stage.intervalSec.coerceAtLeast(5) * 1000L
    val totalRounds = stage.rounds.coerceAtLeast(1)
    val roundIdx = (inStageMs / intervalMs).toInt().coerceIn(0, totalRounds - 1)
    val inRoundMs = inStageMs % intervalMs
    val remSec = ceilSeconds(intervalMs - inRoundMs)
    val (activeLines, nextLines) = stage.wodConfig?.activeAndNextMovementLines(roundIdx + 1, totalRounds)
      ?: (emptyList<String>() to emptyList())
    return base.copy(
      currentRound = roundIdx + 1,
      totalRounds = totalRounds,
      displaySeconds = remSec,
      phaseProgress = (inRoundMs.toFloat() / intervalMs.toFloat()).coerceIn(0f, 1f),
      countdownBannerSeconds = countdownWindow(remSec),
      activeMovementLines = activeLines,
      nextMovementLines = nextLines
    )
  }

  private fun evaluateForTimeStage(
    base: TimerRuntimeSnapshot,
    stage: TimerStageConfig,
    inStageMs: Long,
    stageLenMs: Long,
    manualCounter: Int
  ): TimerRuntimeSnapshot {
    val elapsedSec = (inStageMs / 1000L).toInt()
    val capSec = if (stage.durationSec > 0) stage.durationSec else 0
    val remCapBanner = if (capSec > 0) (capSec - elapsedSec).takeIf { it in 1..10 } else null
    val minBanner = (60 - (elapsedSec % 60)).takeIf { it in 1..10 }
    val (activeLines, nextLines) = stage.wodConfig?.activeAndNextMovementLines(manualCounter + 1, stage.rounds.coerceAtLeast(1))
      ?: (emptyList<String>() to emptyList())
    return base.copy(
      currentRound = manualCounter + 1,
      totalRounds = stage.rounds.coerceAtLeast(1),
      displaySeconds = elapsedSec,
      phaseProgress = if (stageLenMs > 0L) (inStageMs.toFloat() / stageLenMs.toFloat()).coerceIn(0f, 1f) else 0f,
      countdownBannerSeconds = remCapBanner ?: minBanner,
      activeMovementLines = activeLines,
      nextMovementLines = nextLines
    )
  }

  private fun evaluateIntervalStage(
    base: TimerRuntimeSnapshot,
    stage: TimerStageConfig,
    nextStageLabel: String?,
    inStageMs: Long
  ): TimerRuntimeSnapshot {
    val workMs = stage.workSec.coerceAtLeast(1) * 1000L
    val restMs = stage.restSec.coerceAtLeast(0) * 1000L
    val cycleMs = workMs + restMs
    val totalRounds = stage.rounds.coerceAtLeast(1)
    val roundIdx = if (cycleMs > 0L) (inStageMs / cycleMs).toInt().coerceIn(0, totalRounds - 1) else 0
    val inCycleMs = inStageMs - roundIdx * cycleMs
    val isWork = inCycleMs < workMs || restMs == 0L
    val phaseDurMs = if (isWork) workMs else restMs
    val inPhaseMs = if (isWork) inCycleMs else (inCycleMs - workMs)
    val remSec = ceilSeconds(phaseDurMs - inPhaseMs)
    return base.copy(
      phaseKind = if (isWork) ActivePhaseKind.WORK else ActivePhaseKind.REST,
      stageLabel = if (isWork) "${stage.label} • WORK" else "${stage.label} • REST",
      nextStageLabel = when {
        !isWork -> "Round ${roundIdx + 2}/${stage.rounds} Work"
        roundIdx < stage.rounds - 1 && restMs > 0L -> "Rest (${stage.restSec}s)"
        else -> nextStageLabel
      },
      currentRound = roundIdx + 1,
      totalRounds = totalRounds,
      displaySeconds = remSec,
      phaseProgress = (inPhaseMs.toFloat() / phaseDurMs.toFloat()).coerceIn(0f, 1f),
      countdownBannerSeconds = countdownWindow(remSec)
    )
  }

  fun detectCueBetween(prev: TimerRuntimeSnapshot?, curr: TimerRuntimeSnapshot): SoundCueType {
    if (prev == null) return SoundCueType.NONE
    if (!prev.isCompleted && curr.isCompleted) return SoundCueType.FINISH_BEEP
    if (prev.stageIndex != curr.stageIndex && prev.phaseKind != ActivePhaseKind.PREP) {
      return SoundCueType.STAGE_TRANSITION
    }
    if (prev.phaseKind != curr.phaseKind ||
      ((curr.stageType == TimerStageType.EMOM || curr.stageType == TimerStageType.INTERVAL) &&
        prev.currentRound != curr.currentRound)
    ) {
      return SoundCueType.HIGH_BEEP
    }
    if (curr.phaseKind == ActivePhaseKind.WORK &&
      (curr.stageType == TimerStageType.AMRAP || curr.stageType == TimerStageType.FOR_TIME) &&
      curr.stageDurationSec >= 120 &&
      prev.phaseProgress < 0.5f && curr.phaseProgress >= 0.5f
    ) {
      return SoundCueType.HALFWAY
    }
    if (prev.displaySeconds == curr.displaySeconds) return SoundCueType.NONE

    if (curr.phaseKind != ActivePhaseKind.PREP && curr.stageType == TimerStageType.FOR_TIME) {
      val sec = curr.displaySeconds
      val secInMin = sec % 60
      return when {
        sec > 0 && secInMin == 0 -> SoundCueType.HIGH_BEEP
        curr.countdownBannerSeconds == 10 -> SoundCueType.TEN_SEC_WARNING
        curr.countdownBannerSeconds in 1..3 -> SoundCueType.LOW_BEEP
        else -> SoundCueType.NONE
      }
    }

    val rem = curr.displaySeconds
    val remInMin = rem % 60
    return when {
      rem > 0 && remInMin == 0 -> SoundCueType.HIGH_BEEP
      remInMin == 10 -> SoundCueType.TEN_SEC_WARNING
      remInMin in 1..3 -> SoundCueType.LOW_BEEP
      else -> SoundCueType.NONE
    }
  }

  fun normalizeStandaloneTimerLog(title: String, draft: DraftEntryInput): Pair<String, DraftEntryInput> {
    val cleanTitle = title.trim().ifEmpty { draft.exerciseName.trim().ifEmpty { "Timer Session" } }
    val cleanDraft = draft.copy(
      exerciseName = draft.exerciseName.trim().ifEmpty { cleanTitle },
      isCompleted = true
    )
    return cleanTitle to cleanDraft
  }

  /**
   * Builds a pre-populated [DraftEntryInput] from a finished (or stopped) timer run
   * so the user only needs to enter Avg Power (W), Difficulty, and + / = / −.
   */
  fun buildLogDraftFromRun(preset: TimerPreset, finalSnapshot: TimerRuntimeSnapshot): DraftEntryInput {
    val elapsedSec = finalSnapshot.totalWorkoutElapsedSec.coerceAtLeast(0)
    val totalMin = String.format(Locale.US, if (elapsedSec % 6 == 0) "%.1f" else "%.2f", elapsedSec / 60.0)
    val wodStage = preset.stages.firstOrNull { it.wodConfig != null }
    if (wodStage != null) {
      return DraftEntryInput(
        itemId = "timer_${preset.id}",
        exerciseName = preset.name,
        kind = BlockKind.WOD,
        isCompleted = true,
        durationMinText = totalMin,
        progressionSignal = ProgressionSignal.EQUAL,
        wodConfig = wodStage.wodConfig,
        wodCompletedRoundsText = if (finalSnapshot.manualCounter > 0) finalSnapshot.manualCounter.toString() else ""
      )
    }
    val primaryInterval = preset.stages.firstOrNull { it.type == TimerStageType.INTERVAL }
    val primaryEmom = preset.stages.firstOrNull { it.type == TimerStageType.EMOM }

    return when {
      primaryInterval != null -> DraftEntryInput(
        itemId = "timer_${preset.id}",
        exerciseName = preset.name,
        kind = BlockKind.INTERVAL,
        isCompleted = true,
        intervalsText = primaryInterval.rounds.toString(),
        workSecText = primaryInterval.workSec.toString(),
        restSecText = primaryInterval.restSec.toString(),
        durationMinText = totalMin,
        progressionSignal = ProgressionSignal.EQUAL
      )
      primaryEmom != null && preset.stages.size == 1 -> DraftEntryInput(
        itemId = "timer_${preset.id}",
        exerciseName = preset.name,
        kind = BlockKind.INTERVAL,
        isCompleted = true,
        intervalsText = primaryEmom.rounds.toString(),
        workSecText = primaryEmom.intervalSec.toString(),
        restSecText = "0",
        durationMinText = totalMin,
        progressionSignal = ProgressionSignal.EQUAL
      )
      else -> DraftEntryInput(
        itemId = "timer_${preset.id}",
        exerciseName = preset.name,
        kind = BlockKind.INTERVAL,
        isCompleted = true,
        intervalsText = preset.stages.count { it.type != TimerStageType.TRANSITION_REST }.toString(),
        durationMinText = totalMin,
        difficultyNote = if (finalSnapshot.manualCounter > 0) "Rounds/Reps: ${finalSnapshot.manualCounter}" else "",
        progressionSignal = ProgressionSignal.EQUAL
      )
    }
  }

  /**
   * Builds a runnable single-stage [TimerPreset] directly from an interval [DraftEntryInput] row.
   */
  fun buildPresetFromIntervalDraft(draft: DraftEntryInput, prepCountdownSec: Int = 10): TimerPreset {
    val name = draft.exerciseName.trim().ifEmpty { "Intervals" }
    val rounds = draft.intervalsText.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
    val workSec = (
      parseDurationToSeconds(draft.workSecText)
        ?: parseMinutesToSeconds(draft.durationMinText)
        ?: 60
      ).coerceAtLeast(5)
    val restSec = (parseDurationToSeconds(draft.restSecText) ?: 0).coerceAtLeast(0)
    val stageLabel = if (restSec > 0) {
      "$rounds × ${formatSecondsShort(workSec)}/${formatSecondsShort(restSec)}"
    } else {
      "$rounds × ${formatSecondsShort(workSec)}"
    }
    return TimerPreset(
      id = "linked_${draft.itemId}",
      name = name,
      prepCountdownSec = prepCountdownSec,
      stages = listOf(
        TimerStageConfig(
          id = "s1",
          label = stageLabel,
          type = TimerStageType.INTERVAL,
          rounds = rounds,
          workSec = workSec,
          restSec = restSec
        )
      )
    )
  }

  fun buildPresetFromWodDraft(draft: DraftEntryInput, prepCountdownSec: Int = 10): TimerPreset {
    val wod = (draft.wodConfig ?: WodConfig()).sanitized()
    val name = draft.exerciseName.trim().ifEmpty { wod.format.chipLabel() }
    val stage = when (wod.format) {
      WodFormat.EMOM -> TimerStageConfig(
        id = "s1",
        label = "EMOM ${wod.rounds} × ${formatSecondsShort(wod.intervalSec)}",
        type = TimerStageType.EMOM,
        rounds = wod.rounds,
        intervalSec = wod.intervalSec,
        wodConfig = wod
      )
      WodFormat.FOR_TIME -> TimerStageConfig(
        id = "s1",
        label = if (wod.timeCapSec > 0) "${wod.rounds}R For Time (${formatSecondsShort(wod.timeCapSec)} cap)" else "${wod.rounds}R For Time",
        type = TimerStageType.FOR_TIME,
        rounds = wod.rounds,
        durationSec = wod.timeCapSec,
        wodConfig = wod
      )
      WodFormat.AMRAP -> TimerStageConfig(
        id = "s1",
        label = "AMRAP ${formatSecondsShort(wod.durationSec)}",
        type = TimerStageType.AMRAP,
        durationSec = wod.durationSec,
        wodConfig = wod
      )
      WodFormat.ROUNDS -> TimerStageConfig(
        id = "s1",
        label = "${wod.rounds} Rounds",
        type = TimerStageType.FOR_TIME,
        rounds = wod.rounds,
        durationSec = 0,
        wodConfig = wod
      )
    }
    return TimerPreset(
      id = "linked_${draft.itemId}",
      name = name,
      prepCountdownSec = prepCountdownSec,
      stages = listOf(stage)
    )
  }

  /**
   * Applies the confirmed [editedDraft] from a linked timer run back onto [targetDraft]
   * while preserving [targetDraft]'s canonical `itemId` and kind (`INTERVAL` or `WOD`).
   */
  fun mergeRunIntoLinkedDraft(targetDraft: DraftEntryInput, editedDraft: DraftEntryInput): DraftEntryInput {
    val resolvedName = if (editedDraft.exerciseName.isNotBlank()) editedDraft.exerciseName.trim() else targetDraft.exerciseName
    if (targetDraft.kind == BlockKind.WOD) {
      return targetDraft.copy(
        exerciseName = resolvedName,
        kind = BlockKind.WOD,
        isCompleted = true,
        durationMinText = editedDraft.durationMinText,
        difficultyNote = editedDraft.difficultyNote,
        progressionSignal = editedDraft.progressionSignal,
        wodConfig = targetDraft.wodConfig ?: editedDraft.wodConfig,
        wodCompletedRoundsText = editedDraft.wodCompletedRoundsText.ifBlank { targetDraft.wodCompletedRoundsText },
        roundSplitsSec = editedDraft.roundSplitsSec,
        roundAvgHrBpm = editedDraft.roundAvgHrBpm
      )
    }
    return targetDraft.copy(
      exerciseName = resolvedName,
      kind = BlockKind.INTERVAL,
      isCompleted = true,
      intervalsText = editedDraft.intervalsText,
      workSecText = editedDraft.workSecText,
      restSecText = editedDraft.restSecText,
      avgPowerText = editedDraft.avgPowerText,
      durationMinText = editedDraft.durationMinText,
      difficultyNote = editedDraft.difficultyNote,
      progressionSignal = editedDraft.progressionSignal
    )
  }
}
