package com.cyril.workouttracker.timer

import android.content.Context
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.SetLogHelper
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TemplateItem
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.WodConfig
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.data.parseDurationToSeconds

/**
 * Pure round/phase-preserving live re-anchor transforms, smart duration stepping,
 * and `TemplateItem` timing diff/patch helpers for on-the-fly workout adjustments.
 */
object LiveTimerAdjuster {

  const val MIN_SETS = 1
  const val MAX_SETS = 12
  const val DENSE_MIN_INTERVAL_SEC = 15
  const val DENSE_MAX_INTERVAL_SEC = 300
  const val STRENGTH_MIN_REST_SEC = 15
  const val STRENGTH_MAX_REST_SEC = 600
  const val EMOM_MIN_STEP_SEC = 15
  const val EMOM_MAX_STEP_SEC = 600
  const val INTERVAL_MIN_WORK_SEC = 5
  const val INTERVAL_MIN_REST_SEC = 0
  const val INTERVAL_MAX_SEC = 3600

  fun stepDurationSec(
    currentSec: Int,
    increase: Boolean,
    minSec: Int,
    maxSec: Int = INTERVAL_MAX_SEC
  ): Int {
    val next = if (increase) {
      when {
        currentSec < 45 -> currentSec + 5
        currentSec < 60 -> 60
        else -> currentSec + 15
      }
    } else {
      when {
        currentSec > 60 -> currentSec - 15
        currentSec > 45 -> 45
        else -> currentSec - 5
      }
    }
    return next.coerceIn(minSec, maxSec)
  }

  fun stepFixedSec(currentSec: Int, deltaSec: Int, minSec: Int, maxSec: Int): Int =
    (currentSec + deltaSec).coerceIn(minSec, maxSec)

  fun effectiveDenseRounds(draft: DraftEntryInput): Int =
    (if (draft.setLogs.isNotEmpty()) draft.setLogs.size else draft.setsText.trim().toIntOrNull() ?: 5)
      .coerceIn(MIN_SETS, MAX_SETS)

  fun effectiveDenseIntervalSec(draft: DraftEntryInput): Int =
    (parseDurationToSeconds(draft.workSecText) ?: 60).coerceIn(DENSE_MIN_INTERVAL_SEC, DENSE_MAX_INTERVAL_SEC)

  fun effectiveFailureSets(draft: DraftEntryInput): Int =
    (if (draft.setLogs.isNotEmpty()) draft.setLogs.size else draft.setsText.trim().toIntOrNull() ?: 3)
      .coerceIn(MIN_SETS, MAX_SETS)

  fun effectiveFailureRestSec(draft: DraftEntryInput): Int =
    (parseDurationToSeconds(draft.restSecText) ?: 60).coerceIn(STRENGTH_MIN_REST_SEC, STRENGTH_MAX_REST_SEC)

  fun effectiveNormalRestSec(draft: DraftEntryInput, globalNormalRestSec: Int): Int =
    (parseDurationToSeconds(draft.restSecText) ?: AppSettings.clampNormalRestSec(globalNormalRestSec))
      .coerceIn(STRENGTH_MIN_REST_SEC, STRENGTH_MAX_REST_SEC)

  fun resizeDraftSetCount(
    draft: DraftEntryInput,
    targetSets: Int,
    markCompleted: Boolean = true
  ): DraftEntryInput {
    val clamped = targetSets.coerceIn(MIN_SETS, MAX_SETS)
    var next = draft
    var cur = SetLogHelper.effectiveSetLogs(next).size
    while (cur < clamped) {
      next = SetLogHelper.addSet(next, maxSets = MAX_SETS, markCompleted = markCompleted)
      cur++
    }
    while (cur > clamped) {
      next = SetLogHelper.removeLastSet(next, markCompleted = markCompleted)
      cur--
    }
    return next.copy(setsText = clamped.toString(), intervalsText = if (next.kind == BlockKind.STRENGTH) "" else next.intervalsText)
  }

  fun hasTimingDiffFromTemplate(
    draft: DraftEntryInput,
    templateItem: TemplateItem?,
    globalNormalRestSec: Int
  ): Boolean {
    if (templateItem == null || draft.itemId != templateItem.id) return false
    return when (draft.kind) {
      BlockKind.STRENGTH -> when (draft.setMode) {
        SetMode.DENSE -> {
          val tmplSets = (templateItem.defaultSets ?: 5).coerceIn(MIN_SETS, MAX_SETS)
          val tmplInterval = (templateItem.defaultWorkSec ?: 60).coerceIn(DENSE_MIN_INTERVAL_SEC, DENSE_MAX_INTERVAL_SEC)
          effectiveDenseRounds(draft) != tmplSets || effectiveDenseIntervalSec(draft) != tmplInterval
        }
        SetMode.THREE_X_MAX -> {
          val tmplSets = (templateItem.defaultSets ?: 3).coerceIn(MIN_SETS, MAX_SETS)
          val tmplRest = (templateItem.defaultRestSec ?: 60).coerceIn(STRENGTH_MIN_REST_SEC, STRENGTH_MAX_REST_SEC)
          effectiveFailureSets(draft) != tmplSets || effectiveFailureRestSec(draft) != tmplRest
        }
        SetMode.NORMAL -> {
          val tmplRest = (templateItem.defaultRestSec ?: AppSettings.clampNormalRestSec(globalNormalRestSec))
            .coerceIn(STRENGTH_MIN_REST_SEC, STRENGTH_MAX_REST_SEC)
          effectiveNormalRestSec(draft, globalNormalRestSec) != tmplRest
        }
      }
      BlockKind.INTERVAL -> {
        val r = draft.intervalsText.trim().toIntOrNull()
        val w = parseDurationToSeconds(draft.workSecText)
        val rest = parseDurationToSeconds(draft.restSecText)
        (r != null && r != templateItem.defaultIntervals) ||
          (w != null && w != templateItem.defaultWorkSec) ||
          (rest != null && rest != templateItem.defaultRestSec)
      }
      BlockKind.WOD -> {
        val cur = draft.wodConfig?.sanitized() ?: return false
        val tmpl = templateItem.wodConfig?.sanitized() ?: return false
        cur.format != tmpl.format || cur.emomMode != tmpl.emomMode || cur.rounds != tmpl.rounds ||
          cur.intervalSec != tmpl.intervalSec || cur.timeCapSec != tmpl.timeCapSec || cur.durationSec != tmpl.durationSec
      }
      else -> false
    }
  }

  fun patchTemplateItemFromDraft(
    templateItem: TemplateItem,
    draft: DraftEntryInput,
    globalNormalRestSec: Int
  ): TemplateItem = when (draft.kind) {
    BlockKind.STRENGTH -> when (draft.setMode) {
      SetMode.DENSE -> templateItem.copy(
        defaultSets = effectiveDenseRounds(draft),
        defaultWorkSec = effectiveDenseIntervalSec(draft)
      )
      SetMode.THREE_X_MAX -> templateItem.copy(
        defaultSets = effectiveFailureSets(draft),
        defaultRestSec = effectiveFailureRestSec(draft)
      )
      SetMode.NORMAL -> templateItem.copy(
        defaultRestSec = effectiveNormalRestSec(draft, globalNormalRestSec)
      )
    }
    BlockKind.INTERVAL -> templateItem.copy(
      defaultIntervals = draft.intervalsText.trim().toIntOrNull()?.coerceAtLeast(1) ?: templateItem.defaultIntervals,
      defaultWorkSec = parseDurationToSeconds(draft.workSecText)?.coerceAtLeast(INTERVAL_MIN_WORK_SEC) ?: templateItem.defaultWorkSec,
      defaultRestSec = parseDurationToSeconds(draft.restSecText)?.coerceAtLeast(INTERVAL_MIN_REST_SEC) ?: templateItem.defaultRestSec
    )
    BlockKind.WOD -> {
      val cur = draft.wodConfig?.sanitized() ?: return templateItem
      val base = templateItem.wodConfig?.sanitized() ?: cur
      val patched = base.copy(
        format = cur.format,
        emomMode = cur.emomMode,
        rounds = cur.rounds,
        intervalSec = cur.intervalSec,
        timeCapSec = cur.timeCapSec,
        durationSec = cur.durationSec
      )
      templateItem.copy(wodConfig = patched, targetPrescription = patched.compactSummary())
    }
    else -> templateItem
  }

  fun resetDraftTimingToTemplate(draft: DraftEntryInput, templateItem: TemplateItem): DraftEntryInput = when (draft.kind) {
    BlockKind.STRENGTH -> when (draft.setMode) {
      SetMode.DENSE -> resizeDraftSetCount(
        draft.copy(workSecText = (templateItem.defaultWorkSec ?: 60).toString(), intervalsText = ""),
        templateItem.defaultSets ?: 5,
        markCompleted = false
      )
      SetMode.THREE_X_MAX -> resizeDraftSetCount(
        draft.copy(restSecText = (templateItem.defaultRestSec ?: 60).toString(), intervalsText = ""),
        templateItem.defaultSets ?: 3,
        markCompleted = false
      )
      SetMode.NORMAL -> draft.copy(restSecText = templateItem.defaultRestSec?.toString().orEmpty(), intervalsText = "")
    }
    BlockKind.INTERVAL -> draft.copy(
      intervalsText = templateItem.defaultIntervals?.toString().orEmpty(),
      workSecText = templateItem.defaultWorkSec?.toString().orEmpty(),
      restSecText = templateItem.defaultRestSec?.toString().orEmpty()
    )
    BlockKind.WOD -> {
      val tmpl = templateItem.wodConfig?.sanitized() ?: return draft
      val cur = draft.wodConfig?.sanitized() ?: tmpl
      draft.copy(
        wodConfig = cur.copy(
          format = tmpl.format,
          emomMode = tmpl.emomMode,
          rounds = tmpl.rounds,
          intervalSec = tmpl.intervalSec,
          timeCapSec = tmpl.timeCapSec,
          durationSec = tmpl.durationSec
        )
      )
    }
    else -> draft
  }

  fun refreshStageLabel(stage: TimerStageConfig): TimerStageConfig {
    val label = when (stage.type) {
      TimerStageType.EMOM -> "EMOM ${stage.rounds} × ${formatSecondsShort(stage.intervalSec)}"
      TimerStageType.INTERVAL -> if (stage.restSec > 0) {
        "${stage.rounds} × ${formatSecondsShort(stage.workSec)}/${formatSecondsShort(stage.restSec)}"
      } else {
        "${stage.rounds} × ${formatSecondsShort(stage.workSec)}"
      }
      TimerStageType.FOR_TIME -> if (stage.wodConfig?.format == WodFormat.ROUNDS) {
        "${stage.rounds} Rounds"
      } else if (stage.durationSec > 0) {
        "${stage.rounds}R For Time (${formatSecondsShort(stage.durationSec)} cap)"
      } else {
        "${stage.rounds}R For Time"
      }
      TimerStageType.AMRAP -> "AMRAP ${formatSecondsShort(stage.durationSec)}"
      TimerStageType.TRANSITION_REST -> "Rest ${formatSecondsShort(stage.durationSec)}"
    }
    val nextWod = stage.wodConfig?.let { wod ->
      when (stage.type) {
        TimerStageType.EMOM -> wod.copy(rounds = stage.rounds, intervalSec = stage.intervalSec)
        TimerStageType.FOR_TIME -> wod.copy(rounds = stage.rounds, timeCapSec = if (wod.format == WodFormat.ROUNDS) 0 else stage.durationSec)
        TimerStageType.AMRAP -> wod.copy(durationSec = stage.durationSec)
        else -> wod
      }
    }
    return stage.copy(label = label, wodConfig = nextWod)
  }

  internal fun reanchorDense(
    session: RuntimeTimerSession.Dense,
    current: ActiveTimerUiState.Dense,
    newTotalMinutes: Int,
    newIntervalSec: Int,
    nowMs: Long
  ): TimerStepResult? {
    if (current.isCompleted) return null
    val safeRounds = newTotalMinutes.coerceIn(MIN_SETS, MAX_SETS)
    val safeIntervalSec = newIntervalSec.coerceIn(DENSE_MIN_INTERVAL_SEC, DENSE_MAX_INTERVAL_SEC)
    val nowElapsed = if (current.isRunning) session.accumulatedMs + (nowMs - session.lastStartRealtimeMs).coerceAtLeast(0L) else session.accumulatedMs
    val prepMs = session.prepCountdownSec.coerceAtLeast(0) * 1000L
    if (nowElapsed < prepMs) {
      val next = session.copy(totalMinutes = safeRounds, intervalSec = safeIntervalSec, accumulatedMs = nowElapsed, lastStartRealtimeMs = nowMs, prevTickElapsedMs = nowElapsed)
      val snap = DenseBarSnapshot.compute(next.exerciseName, nowElapsed, safeRounds, current.isRunning, next.prepCountdownSec, safeIntervalSec)
      return TimerStepResult(next, current.copy(snapshot = snap))
    }
    val oldIntervalMs = session.intervalSec.coerceAtLeast(5) * 1000L
    val workElapsed = nowElapsed - prepMs
    val roundIdx = (workElapsed / oldIntervalMs).toInt().coerceIn(0, session.totalMinutes.coerceAtLeast(1) - 1)
    val inRoundMs = workElapsed % oldIntervalMs
    val newIntervalMs = safeIntervalSec * 1000L
    if (safeRounds <= roundIdx) {
      val finalElapsed = prepMs + safeRounds * newIntervalMs
      val next = session.copy(totalMinutes = safeRounds, intervalSec = safeIntervalSec, accumulatedMs = finalElapsed, lastStartRealtimeMs = nowMs, prevTickElapsedMs = finalElapsed)
      val snap = DenseBarSnapshot.compute(next.exerciseName, finalElapsed, safeRounds, false, next.prepCountdownSec, safeIntervalSec)
      return TimerStepResult(next, current.copy(snapshot = snap), SoundCueType.FINISH_BEEP)
    }
    val clampedInRound = inRoundMs.coerceAtMost((newIntervalMs - 1_000L).coerceAtLeast(0L))
    val newElapsed = prepMs + roundIdx * newIntervalMs + clampedInRound
    val next = session.copy(totalMinutes = safeRounds, intervalSec = safeIntervalSec, accumulatedMs = newElapsed, lastStartRealtimeMs = nowMs, prevTickElapsedMs = newElapsed)
    val snap = DenseBarSnapshot.compute(next.exerciseName, newElapsed, safeRounds, current.isRunning, next.prepCountdownSec, safeIntervalSec)
    return TimerStepResult(next, current.copy(snapshot = snap))
  }

  internal fun reanchorFailure(
    session: RuntimeTimerSession.Failure,
    current: ActiveTimerUiState.Failure,
    newTotalSets: Int,
    newRestDurationSec: Int,
    nowMs: Long
  ): TimerStepResult? {
    if (current.isCompleted) return null
    val safeSets = newTotalSets.coerceIn(MIN_SETS, MAX_SETS)
    val safeRestSec = newRestDurationSec.coerceIn(STRENGTH_MIN_REST_SEC, STRENGTH_MAX_REST_SEC)
    val nowElapsed = if (current.isRunning) session.accumulatedMs + (nowMs - session.lastStartRealtimeMs).coerceAtLeast(0L) else session.accumulatedMs
    val donePhase = FailureSetBarSnapshot.finalPhaseIndex(safeSets)
    if (session.phaseIndex >= donePhase) {
      val next = session.copy(totalSets = safeSets, restDurationSec = safeRestSec, phaseIndex = donePhase, accumulatedMs = 0L, lastStartRealtimeMs = nowMs, prevTickElapsedMs = 0L)
      val snap = FailureSetBarSnapshot.compute(next.exerciseName, donePhase, 0L, safeSets, safeRestSec, false, next.prepCountdownSec)
      return TimerStepResult(next, current.copy(snapshot = snap), SoundCueType.FINISH_BEEP)
    }
    val isRest = session.phaseIndex >= 0 && session.phaseIndex % 2 == 1
    val clampedElapsed = if (isRest) nowElapsed.coerceAtMost((safeRestSec * 1000L - 1_000L).coerceAtLeast(0L)) else nowElapsed
    val next = session.copy(totalSets = safeSets, restDurationSec = safeRestSec, accumulatedMs = clampedElapsed, lastStartRealtimeMs = nowMs, prevTickElapsedMs = clampedElapsed)
    val snap = FailureSetBarSnapshot.compute(next.exerciseName, next.phaseIndex, clampedElapsed, safeSets, safeRestSec, current.isRunning, next.prepCountdownSec)
    return TimerStepResult(next, current.copy(snapshot = snap))
  }

  internal fun reanchorNormalRest(
    session: RuntimeTimerSession.NormalRest,
    current: ActiveTimerUiState.NormalRest,
    newDurationSec: Int,
    nowMs: Long
  ): TimerStepResult? {
    if (current.isCompleted) return null
    val safeSec = newDurationSec.coerceIn(STRENGTH_MIN_REST_SEC, STRENGTH_MAX_REST_SEC)
    val remMs = if (current.isRunning) (session.anchorRemainingMs - (nowMs - session.lastStartRealtimeMs).coerceAtLeast(0L)).coerceAtLeast(0L) else session.anchorRemainingMs.coerceAtLeast(0L)
    val elapsedMs = (session.totalMs - remMs).coerceAtLeast(0L)
    val newTotalMs = safeSec * 1000L
    val nextRemMs = (newTotalMs - elapsedMs).coerceAtLeast(1_000L)
    val snap = RestBarSnapshot.compute(session.exerciseName, newTotalMs, nextRemMs, current.isRunning)
    val next = session.copy(
      initialDurationSec = safeSec,
      totalMs = newTotalMs,
      anchorRemainingMs = nextRemMs,
      lastStartRealtimeMs = nowMs,
      prevTickRemainingMs = nextRemMs,
      cueState = session.cueState.resetForRemainingMs(nextRemMs)
    )
    return TimerStepResult(next, current.copy(snapshot = snap, targetDurationSec = safeSec))
  }

  internal fun reanchorWodStage(
    session: RuntimeTimerSession.Wod,
    current: ActiveTimerUiState.Wod,
    stageIndex: Int,
    transformStage: (TimerStageConfig) -> TimerStageConfig,
    nowMs: Long
  ): TimerStepResult? {
    if (current.isCompleted || stageIndex !in session.preset.stages.indices) return null
    val oldStage = session.preset.stages[stageIndex]
    val newStage = transformStage(oldStage)
    val newPreset = session.preset.copy(stages = session.preset.stages.mapIndexed { i, s -> if (i == stageIndex) newStage else s })
    val nowElapsed = if (current.isRunning) session.accumulatedMs + (nowMs - session.lastStartRealtimeMs).coerceAtLeast(0L) else session.accumulatedMs
    val prepMs = session.preset.prepCountdownSec.coerceAtLeast(0) * 1000L
    if (nowElapsed < prepMs) {
      val next = session.copy(preset = newPreset, accumulatedMs = nowElapsed, lastStartRealtimeMs = nowMs)
      val snap = TimerEngine.evaluate(newPreset, nowElapsed, current.isRunning, session.manualCounter, session.earlyFinishedSec)
      return TimerStepResult(next, current.copy(preset = newPreset, snapshot = snap))
    }
    var stageStartMs = prepMs
    for (i in 0 until stageIndex) {
      stageStartMs += TimerEngine.stagePlannedDurationMs(session.preset.stages[i], session.earlyFinishedSec[i])
    }
    val inStageMs = (nowElapsed - stageStartMs).coerceAtLeast(0L)
    val newInStageMs = reanchorInStageMs(oldStage, newStage, inStageMs)
    val newElapsed = stageStartMs + newInStageMs
    val next = session.copy(preset = newPreset, accumulatedMs = newElapsed, lastStartRealtimeMs = nowMs)
    val snap = TimerEngine.evaluate(newPreset, newElapsed, current.isRunning, session.manualCounter, session.earlyFinishedSec)
    val cue = if (!current.isCompleted && snap.isCompleted) SoundCueType.FINISH_BEEP else SoundCueType.NONE
    return TimerStepResult(next, current.copy(preset = newPreset, snapshot = snap), cue)
  }

  private fun reanchorInStageMs(oldStage: TimerStageConfig, newStage: TimerStageConfig, inStageMs: Long): Long = when (oldStage.type) {
    TimerStageType.EMOM -> {
      val oldIntMs = oldStage.intervalSec.coerceAtLeast(5) * 1000L
      val roundIdx = (inStageMs / oldIntMs).toInt().coerceIn(0, oldStage.rounds.coerceAtLeast(1) - 1)
      val inRoundMs = inStageMs % oldIntMs
      val newRounds = newStage.rounds.coerceAtLeast(1)
      val newIntMs = newStage.intervalSec.coerceAtLeast(5) * 1000L
      if (newRounds <= roundIdx) newRounds * newIntMs
      else roundIdx * newIntMs + inRoundMs.coerceAtMost((newIntMs - 1_000L).coerceAtLeast(0L))
    }
    TimerStageType.INTERVAL -> {
      val oldWorkMs = oldStage.workSec.coerceAtLeast(1) * 1000L
      val oldRestMs = oldStage.restSec.coerceAtLeast(0) * 1000L
      val oldCycleMs = oldWorkMs + oldRestMs
      val roundIdx = if (oldCycleMs > 0L) (inStageMs / oldCycleMs).toInt().coerceIn(0, oldStage.rounds.coerceAtLeast(1) - 1) else 0
      val inCycleMs = inStageMs - roundIdx * oldCycleMs
      val isWork = inCycleMs < oldWorkMs || oldRestMs == 0L
      val inPhaseMs = if (isWork) inCycleMs else (inCycleMs - oldWorkMs)
      val newRounds = newStage.rounds.coerceAtLeast(1)
      val newWorkMs = newStage.workSec.coerceAtLeast(1) * 1000L
      val newRestMs = newStage.restSec.coerceAtLeast(0) * 1000L
      when {
        newRounds <= roundIdx -> TimerEngine.stagePlannedDurationMs(newStage)
        isWork -> roundIdx * (newWorkMs + newRestMs) + inPhaseMs.coerceAtMost((newWorkMs - 1_000L).coerceAtLeast(0L))
        newRestMs == 0L -> (roundIdx + 1) * newWorkMs
        else -> roundIdx * (newWorkMs + newRestMs) + newWorkMs + inPhaseMs.coerceAtMost((newRestMs - 1_000L).coerceAtLeast(0L))
      }
    }
    TimerStageType.AMRAP, TimerStageType.FOR_TIME, TimerStageType.TRANSITION_REST ->
      inStageMs.coerceAtMost(TimerEngine.stagePlannedDurationMs(newStage))
  }

  fun hasTimingChanged(before: DraftEntryInput, after: DraftEntryInput): Boolean =
    before.setsText != after.setsText ||
      before.setLogs.size != after.setLogs.size ||
      before.workSecText != after.workSecText ||
      before.restSecText != after.restSecText ||
      before.intervalsText != after.intervalsText ||
      before.wodConfig != after.wodConfig

  fun syncDraftToActiveTimer(
    context: Context?,
    draftKey: String,
    updated: DraftEntryInput,
    globalNormalRestSec: Int,
    previous: DraftEntryInput? = null
  ) {
    if (previous != null && !hasTimingChanged(previous, updated)) return
    val active = WorkoutTimerCoordinator.timerState.value
    val origin = active.origin ?: return
    if (origin.draftKey != draftKey || origin.itemId != updated.itemId || active.isCompleted) return
    when (active) {
      ActiveTimerUiState.Idle -> Unit
      is ActiveTimerUiState.Dense -> {
        val r = effectiveDenseRounds(updated)
        val interval = effectiveDenseIntervalSec(updated)
        if (r != active.snapshot.totalMinutes || interval != active.snapshot.intervalSec) {
          WorkoutTimerCoordinator.updateDenseConfig(context, r, interval)
        }
      }
      is ActiveTimerUiState.Failure -> {
        val s = effectiveFailureSets(updated)
        val rest = effectiveFailureRestSec(updated)
        if (s != active.snapshot.totalSets || rest != active.snapshot.restDurationSec) {
          WorkoutTimerCoordinator.updateFailureConfig(context, s, rest)
        }
      }
      is ActiveTimerUiState.NormalRest -> {
        val rest = effectiveNormalRestSec(updated, globalNormalRestSec)
        if (rest != active.targetDurationSec) {
          WorkoutTimerCoordinator.updateNormalRestTarget(context, rest)
        }
      }
      is ActiveTimerUiState.Wod -> syncWodDraftToActiveTimer(context, updated, active)
    }
  }

  private fun syncWodDraftToActiveTimer(context: Context?, updated: DraftEntryInput, active: ActiveTimerUiState.Wod) {
    val stage = active.preset.stages.getOrNull(active.snapshot.stageIndex) ?: return
    if (updated.kind == BlockKind.INTERVAL && stage.type == TimerStageType.INTERVAL) {
      val r = updated.intervalsText.trim().toIntOrNull()?.coerceAtLeast(1) ?: stage.rounds
      val w = parseDurationToSeconds(updated.workSecText)?.coerceAtLeast(INTERVAL_MIN_WORK_SEC) ?: stage.workSec
      val rest = parseDurationToSeconds(updated.restSecText)?.coerceAtLeast(INTERVAL_MIN_REST_SEC) ?: stage.restSec
      if (r != stage.rounds || w != stage.workSec || rest != stage.restSec) {
        WorkoutTimerCoordinator.updateWodActiveStage(context) { refreshStageLabel(it.copy(rounds = r, workSec = w, restSec = rest)) }
      }
    } else if (updated.kind == BlockKind.WOD) {
      val wod = updated.wodConfig?.sanitized() ?: return
      val desired = when (stage.type) {
        TimerStageType.EMOM -> stage.copy(rounds = wod.rounds, intervalSec = wod.intervalSec, wodConfig = wod)
        TimerStageType.FOR_TIME -> stage.copy(rounds = wod.rounds, durationSec = if (wod.format == WodFormat.ROUNDS) 0 else wod.timeCapSec, wodConfig = wod)
        TimerStageType.AMRAP -> stage.copy(durationSec = wod.durationSec, wodConfig = wod)
        else -> return
      }
      if (desired.rounds != stage.rounds || desired.intervalSec != stage.intervalSec || desired.durationSec != stage.durationSec || desired.wodConfig != stage.wodConfig) {
        WorkoutTimerCoordinator.updateWodActiveStage(context) { refreshStageLabel(desired) }
      }
    }
  }

  fun applyActiveTimerToDraft(draft: DraftEntryInput, timer: ActiveTimerUiState): DraftEntryInput = when (timer) {
    ActiveTimerUiState.Idle -> draft
    is ActiveTimerUiState.Dense -> resizeDraftSetCount(
      draft.copy(workSecText = timer.snapshot.intervalSec.toString(), intervalsText = ""),
      timer.snapshot.totalMinutes,
      markCompleted = false
    )
    is ActiveTimerUiState.Failure -> resizeDraftSetCount(
      draft.copy(restSecText = timer.snapshot.restDurationSec.toString(), intervalsText = ""),
      timer.snapshot.totalSets,
      markCompleted = false
    )
    is ActiveTimerUiState.NormalRest -> draft.copy(
      restSecText = timer.targetDurationSec.coerceIn(STRENGTH_MIN_REST_SEC, STRENGTH_MAX_REST_SEC).toString(),
      intervalsText = ""
    )
    is ActiveTimerUiState.Wod -> {
      val stage = timer.preset.stages.getOrNull(timer.snapshot.stageIndex) ?: timer.preset.stages.firstOrNull() ?: return draft
      when {
        draft.kind == BlockKind.INTERVAL && stage.type == TimerStageType.INTERVAL -> draft.copy(
          intervalsText = stage.rounds.toString(),
          workSecText = stage.workSec.toString(),
          restSecText = stage.restSec.toString()
        )
        draft.kind == BlockKind.WOD -> {
          val base = (draft.wodConfig ?: stage.wodConfig ?: WodConfig()).sanitized()
          val nextWod = when (stage.type) {
            TimerStageType.EMOM -> base.copy(rounds = stage.rounds, intervalSec = stage.intervalSec)
            TimerStageType.FOR_TIME -> base.copy(rounds = stage.rounds, timeCapSec = if (base.format == WodFormat.ROUNDS) 0 else stage.durationSec)
            TimerStageType.AMRAP -> base.copy(durationSec = stage.durationSec)
            else -> base
          }
          draft.copy(wodConfig = nextWod)
        }
        else -> draft
      }
    }
  }
}
