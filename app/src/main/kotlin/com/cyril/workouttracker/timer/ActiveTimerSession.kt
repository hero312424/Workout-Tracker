package com.cyril.workouttracker.timer

import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageType

/** Single mutually-exclusive UI state for all workout timers. */
sealed interface ActiveTimerUiState {
  val isFullScreenOpen: Boolean
  val isRunning: Boolean
  val isCompleted: Boolean

  val isActiveUncompleted: Boolean
    get() = when (this) {
      Idle -> false
      is Dense -> snapshot.isVisible && !isCompleted
      is Failure -> snapshot.isVisible && !isCompleted
      is NormalRest -> snapshot.isVisible && !isCompleted
      is Wod -> !isCompleted
    }

  val origin: LinkedTimerOrigin?
    get() = when (this) {
      Idle -> null
      is Dense -> linkedOrigin
      is Failure -> linkedOrigin
      is NormalRest -> linkedOrigin
      is Wod -> linkedOrigin
    }

  fun withFullScreenOpen(open: Boolean): ActiveTimerUiState = when (this) {
    Idle -> Idle
    is Dense -> copy(isFullScreenOpen = open)
    is Failure -> copy(isFullScreenOpen = open)
    is NormalRest -> copy(isFullScreenOpen = open)
    is Wod -> copy(isFullScreenOpen = open)
  }

  data object Idle : ActiveTimerUiState {
    override val isFullScreenOpen = false
    override val isRunning = false
    override val isCompleted = false
  }

  data class Dense(
    val snapshot: DenseBarSnapshot,
    override val isFullScreenOpen: Boolean,
    val linkedOrigin: LinkedTimerOrigin? = null
  ) : ActiveTimerUiState {
    override val isRunning: Boolean get() = snapshot.isVisible && snapshot.isRunning && !snapshot.isCompleted
    override val isCompleted: Boolean get() = snapshot.isCompleted
  }

  data class Failure(
    val snapshot: FailureSetBarSnapshot,
    override val isFullScreenOpen: Boolean,
    val linkedOrigin: LinkedTimerOrigin? = null
  ) : ActiveTimerUiState {
    override val isRunning: Boolean get() = snapshot.isVisible && snapshot.isRunning && !snapshot.isCompleted
    override val isCompleted: Boolean get() = snapshot.isCompleted
  }

  data class NormalRest(
    val snapshot: RestBarSnapshot,
    override val isFullScreenOpen: Boolean,
    val linkedOrigin: LinkedTimerOrigin? = null,
    val targetDurationSec: Int = snapshot.totalDurationSec
  ) : ActiveTimerUiState {
    override val isRunning: Boolean get() = snapshot.isVisible && snapshot.isRunning && !snapshot.isCompleted
    override val isCompleted: Boolean get() = snapshot.isCompleted
  }

  data class Wod(
    val preset: TimerPreset, val snapshot: TimerRuntimeSnapshot,
    val isStandalone: Boolean, val linkedOrigin: LinkedTimerOrigin?, override val isFullScreenOpen: Boolean,
    /** Cumulative elapsed sec at each `+1 Rd` tap, round-average BLE HR (0 = none) and best prior run's cumulative targets. */
    val roundCumSec: List<Int> = emptyList(), val roundAvgHrBpm: List<Int> = emptyList(), val ghostCumSec: List<Int> = emptyList()
  ) : ActiveTimerUiState {
    override val isCompleted: Boolean get() = snapshot.isCompleted || snapshot.phaseKind == ActivePhaseKind.COMPLETE
    override val isRunning: Boolean get() = snapshot.isRunning && !isCompleted
  }
}

internal fun initialCueForPrep(prepSec: Int): SoundCueType = when {
  prepSec <= 0 -> SoundCueType.HIGH_BEEP
  prepSec == 10 -> SoundCueType.TEN_SEC_WARNING
  prepSec in 1..3 -> SoundCueType.LOW_BEEP
  else -> SoundCueType.NONE
}

private fun elapsedSince(startMs: Long, nowMs: Long): Long = (nowMs - startMs).coerceAtLeast(0L)

internal data class TimerStepResult(val session: RuntimeTimerSession?, val uiState: ActiveTimerUiState, val cue: SoundCueType = SoundCueType.NONE)

internal sealed interface RuntimeTimerSession {
  fun tick(current: ActiveTimerUiState, nowMs: Long): TimerStepResult?
  fun togglePause(current: ActiveTimerUiState, nowMs: Long): TimerStepResult?

  data class Dense(
    val exerciseName: String, val totalMinutes: Int, val prepCountdownSec: Int,
    val accumulatedMs: Long, val lastStartRealtimeMs: Long, val prevTickElapsedMs: Long,
    val intervalSec: Int = 60, val linkedOrigin: LinkedTimerOrigin? = null
  ) : RuntimeTimerSession {
    private fun compute(elapsedMs: Long, running: Boolean) = DenseBarSnapshot.compute(exerciseName, elapsedMs, totalMinutes, running, prepCountdownSec, intervalSec)
    override fun tick(current: ActiveTimerUiState, nowMs: Long): TimerStepResult? {
      if (current !is ActiveTimerUiState.Dense || current.isCompleted) return null
      val nowElapsed = accumulatedMs + elapsedSince(lastStartRealtimeMs, nowMs)
      val cue = DenseBarSnapshot.cueForSecondTransition(prevTickElapsedMs, nowElapsed, totalMinutes, prepCountdownSec, intervalSec)
      return TimerStepResult(copy(prevTickElapsedMs = nowElapsed), current.copy(snapshot = compute(nowElapsed, true)), cue)
    }
    override fun togglePause(current: ActiveTimerUiState, nowMs: Long): TimerStepResult? {
      if (current !is ActiveTimerUiState.Dense || current.isCompleted) return null
      if (!current.isRunning) return TimerStepResult(copy(lastStartRealtimeMs = nowMs, prevTickElapsedMs = accumulatedMs), current.copy(snapshot = current.snapshot.copy(isRunning = true)))
      val acc = accumulatedMs + elapsedSince(lastStartRealtimeMs, nowMs)
      return TimerStepResult(copy(accumulatedMs = acc, prevTickElapsedMs = acc), current.copy(snapshot = compute(acc, false)))
    }
    fun reset(nowMs: Long) = start(exerciseName, totalMinutes, prepCountdownSec, nowMs, intervalSec, linkedOrigin)
    companion object {
      fun start(
        exerciseName: String, totalMinutes: Int, prepCountdownSec: Int, nowMs: Long,
        intervalSec: Int = 60, origin: LinkedTimerOrigin? = null
      ): TimerStepResult {
        val s = Dense(exerciseName, totalMinutes.coerceAtLeast(1), prepCountdownSec.coerceAtLeast(0), 0L, nowMs, 0L, intervalSec.coerceAtLeast(5), origin)
        return TimerStepResult(s, ActiveTimerUiState.Dense(s.compute(0L, true), true, origin), initialCueForPrep(s.prepCountdownSec))
      }
    }
  }

  data class Failure(
    val exerciseName: String, val totalSets: Int, val restDurationSec: Int, val prepCountdownSec: Int,
    val phaseIndex: Int, val accumulatedMs: Long, val lastStartRealtimeMs: Long, val prevTickElapsedMs: Long,
    val linkedOrigin: LinkedTimerOrigin? = null
  ) : RuntimeTimerSession {
    private fun compute(elapsedMs: Long, running: Boolean) =
      FailureSetBarSnapshot.compute(exerciseName, phaseIndex, elapsedMs, totalSets, restDurationSec, running, prepCountdownSec)
    override fun tick(current: ActiveTimerUiState, nowMs: Long): TimerStepResult? {
      if (current !is ActiveTimerUiState.Failure || current.isCompleted) return null
      val nowElapsed = accumulatedMs + elapsedSince(lastStartRealtimeMs, nowMs)
      val tick = FailureSetBarSnapshot.evaluateTick(phaseIndex, prevTickElapsedMs, nowElapsed, totalSets, restDurationSec, prepCountdownSec)
      val next = if (tick.phaseIndex != phaseIndex) copy(phaseIndex = tick.phaseIndex, accumulatedMs = tick.phaseElapsedMs, lastStartRealtimeMs = nowMs, prevTickElapsedMs = tick.phaseElapsedMs)
      else copy(prevTickElapsedMs = nowElapsed)
      return TimerStepResult(next, current.copy(snapshot = next.compute(next.prevTickElapsedMs, true)), tick.cue)
    }
    override fun togglePause(current: ActiveTimerUiState, nowMs: Long): TimerStepResult? {
      if (current !is ActiveTimerUiState.Failure || current.isCompleted) return null
      if (!current.isRunning) return TimerStepResult(copy(lastStartRealtimeMs = nowMs, prevTickElapsedMs = accumulatedMs), current.copy(snapshot = current.snapshot.copy(isRunning = true)))
      val acc = accumulatedMs + elapsedSince(lastStartRealtimeMs, nowMs)
      return TimerStepResult(copy(accumulatedMs = acc, prevTickElapsedMs = acc), current.copy(snapshot = compute(acc, false)))
    }
    fun advancePhase(current: ActiveTimerUiState.Failure, nowMs: Long): TimerStepResult? {
      if (current.isCompleted) return null
      val (nextPhase, cue) = FailureSetBarSnapshot.advanceManualPhase(phaseIndex, totalSets)
      val next = copy(phaseIndex = nextPhase, accumulatedMs = 0L, lastStartRealtimeMs = nowMs, prevTickElapsedMs = 0L)
      return TimerStepResult(next, current.copy(snapshot = next.compute(0L, nextPhase < FailureSetBarSnapshot.finalPhaseIndex(totalSets))), cue)
    }
    fun reset(nowMs: Long) = start(exerciseName, totalSets, restDurationSec, prepCountdownSec, nowMs, linkedOrigin)
    companion object {
      fun start(
        exerciseName: String, totalSets: Int, restDurationSec: Int, prepCountdownSec: Int, nowMs: Long,
        origin: LinkedTimerOrigin? = null
      ): TimerStepResult {
        val safePrep = prepCountdownSec.coerceAtLeast(0)
        val s = Failure(exerciseName, totalSets.coerceAtLeast(1), restDurationSec.coerceAtLeast(5), safePrep, if (safePrep > 0) -1 else 0, 0L, nowMs, 0L, origin)
        return TimerStepResult(s, ActiveTimerUiState.Failure(s.compute(0L, true), true, origin), initialCueForPrep(safePrep))
      }
    }
  }

  data class NormalRest(
    val exerciseName: String, val initialDurationSec: Int, val totalMs: Long, val anchorRemainingMs: Long,
    val lastStartRealtimeMs: Long, val prevTickRemainingMs: Long, val cueState: RestBarSnapshot.Companion.RestCueState,
    val linkedOrigin: LinkedTimerOrigin? = null
  ) : RuntimeTimerSession {
    private fun currentRemMs(running: Boolean, nowMs: Long) =
      if (running) (anchorRemainingMs - elapsedSince(lastStartRealtimeMs, nowMs)).coerceAtLeast(0L) else anchorRemainingMs.coerceAtLeast(0L)
    override fun tick(current: ActiveTimerUiState, nowMs: Long): TimerStepResult? {
      if (current !is ActiveTimerUiState.NormalRest || current.isCompleted) return null
      val nowRem = (anchorRemainingMs - elapsedSince(lastStartRealtimeMs, nowMs)).coerceAtLeast(0L)
      val (cue, nextCue) = RestBarSnapshot.evaluateCue(prevTickRemainingMs, nowRem, cueState)
      val snap = RestBarSnapshot.compute(exerciseName, totalMs, nowRem, true)
      return TimerStepResult(copy(anchorRemainingMs = if (snap.isCompleted) 0L else anchorRemainingMs, prevTickRemainingMs = nowRem, cueState = nextCue), current.copy(snapshot = snap), cue)
    }
    override fun togglePause(current: ActiveTimerUiState, nowMs: Long): TimerStepResult? {
      if (current !is ActiveTimerUiState.NormalRest || current.isCompleted) return null
      if (!current.isRunning) return TimerStepResult(copy(lastStartRealtimeMs = nowMs), current.copy(snapshot = current.snapshot.copy(isRunning = true)))
      val rem = currentRemMs(true, nowMs)
      return TimerStepResult(copy(anchorRemainingMs = rem, prevTickRemainingMs = rem), current.copy(snapshot = RestBarSnapshot.compute(exerciseName, totalMs, rem, false)))
    }
    fun adjustBy(current: ActiveTimerUiState.NormalRest, deltaSec: Int, nowMs: Long): TimerStepResult? {
      if (deltaSec == 0 || (current.isCompleted && deltaSec < 0)) return null
      val adj = RestBarSnapshot.adjustRemainingMs(currentRemMs(current.isRunning, nowMs), deltaSec, current.isCompleted)
      val nextTotal = maxOf(totalMs, adj)
      val nextTargetSec = (initialDurationSec + deltaSec).coerceIn(LiveTimerAdjuster.STRENGTH_MIN_REST_SEC, LiveTimerAdjuster.STRENGTH_MAX_REST_SEC)
      val snap = RestBarSnapshot.compute(exerciseName, nextTotal, adj, current.isRunning || (current.isCompleted && deltaSec > 0))
      return TimerStepResult(
        copy(initialDurationSec = nextTargetSec, totalMs = nextTotal, anchorRemainingMs = adj, prevTickRemainingMs = adj, lastStartRealtimeMs = nowMs, cueState = cueState.resetForRemainingMs(adj)),
        current.copy(snapshot = snap, targetDurationSec = nextTargetSec)
      )
    }
    fun reset(current: ActiveTimerUiState.NormalRest, nowMs: Long) = start(exerciseName, initialDurationSec, nowMs, current.isFullScreenOpen, linkedOrigin)
    companion object {
      fun start(
        exerciseName: String, durationSec: Int, nowMs: Long, isFullScreenOpen: Boolean = false,
        origin: LinkedTimerOrigin? = null
      ): TimerStepResult {
        val safeSec = durationSec.coerceAtLeast(1)
        val total = safeSec * 1000L
        val s = NormalRest(exerciseName, safeSec, total, total, nowMs, total, RestBarSnapshot.Companion.RestCueState(), origin)
        return TimerStepResult(s, ActiveTimerUiState.NormalRest(RestBarSnapshot.compute(exerciseName, total, total, true), isFullScreenOpen, origin, safeSec))
      }
    }
  }

  data class Wod(
    val preset: TimerPreset, val accumulatedMs: Long, val lastStartRealtimeMs: Long,
    val manualCounter: Int, val earlyFinishedSec: Map<Int, Int>
  ) : RuntimeTimerSession {
    private fun evaluate(elapsedMs: Long, running: Boolean) = TimerEngine.evaluate(preset, elapsedMs, running, manualCounter, earlyFinishedSec)
    override fun tick(current: ActiveTimerUiState, nowMs: Long): TimerStepResult? {
      if (current !is ActiveTimerUiState.Wod || current.isCompleted) return null
      val snap = evaluate(accumulatedMs + elapsedSince(lastStartRealtimeMs, nowMs), true)
      return TimerStepResult(this, current.copy(snapshot = snap), TimerEngine.detectCueBetween(current.snapshot, snap))
    }
    override fun togglePause(current: ActiveTimerUiState, nowMs: Long): TimerStepResult? {
      if (current !is ActiveTimerUiState.Wod || current.isCompleted) return null
      if (!current.isRunning) return TimerStepResult(copy(lastStartRealtimeMs = nowMs), current.copy(snapshot = current.snapshot.copy(isRunning = true)))
      val acc = accumulatedMs + elapsedSince(lastStartRealtimeMs, nowMs)
      return TimerStepResult(copy(accumulatedMs = acc), current.copy(snapshot = evaluate(acc, false)))
    }
    /** Ignored (null) during prep, while paused, or once completed so splits measure post-prep work only. */
    fun incrementManualRound(current: ActiveTimerUiState.Wod, nowMs: Long, takeRoundHrBpm: () -> Int = { 0 }): TimerStepResult? {
      if (!current.isRunning) return null
      val elapsed = accumulatedMs + elapsedSince(lastStartRealtimeMs, nowMs)
      val prepMs = preset.prepCountdownSec.coerceAtLeast(0) * 1000L
      if (elapsed < prepMs) return null
      val next = copy(manualCounter = manualCounter + 1)
      val cumSec = maxOf(((elapsed - prepMs) / 1000L).toInt(), (current.roundCumSec.lastOrNull() ?: 0) + 1)
      return TimerStepResult(next, current.copy(
        snapshot = next.evaluate(elapsed, true),
        roundCumSec = current.roundCumSec + cumSec, roundAvgHrBpm = current.roundAvgHrBpm + takeRoundHrBpm()
      ))
    }
    fun finishCurrentStageEarly(
      current: ActiveTimerUiState.Wod,
      nowMs: Long,
      takeRoundHrBpm: () -> Int = { 0 }
    ): TimerStepResult? {
      if (current.isCompleted) return null
      val nowElapsed = if (current.isRunning) accumulatedMs + elapsedSince(lastStartRealtimeMs, nowMs) else accumulatedMs
      val prepMs = preset.prepCountdownSec.coerceAtLeast(0) * 1000L
      val stage = preset.stages.getOrNull(current.snapshot.stageIndex)
      val targetRounds = stage?.wodConfig?.rounds ?: stage?.rounds ?: 0
      val autoFinalSplit = nowElapsed >= prepMs &&
        stage?.type == TimerStageType.FOR_TIME &&
        targetRounds >= 2 &&
        current.roundCumSec.isNotEmpty() &&
        current.roundCumSec.size == targetRounds - 1
      val (nextAcc, nextEarly) = if (nowElapsed < prepMs) prepMs to earlyFinishedSec else {
        var stageStartMs = prepMs
        for (i in 0 until current.snapshot.stageIndex.coerceIn(0, preset.stages.size)) {
          stageStartMs += TimerEngine.stagePlannedDurationMs(preset.stages[i], earlyFinishedSec[i])
        }
        val inStageSec = ((nowElapsed - stageStartMs).coerceAtLeast(0L) / 1000L).toInt()
        (stageStartMs + inStageSec * 1000L) to (earlyFinishedSec + (current.snapshot.stageIndex to inStageSec))
      }
      val nextCounter = if (autoFinalSplit) manualCounter + 1 else manualCounter
      val nextCum = if (autoFinalSplit) {
        current.roundCumSec + maxOf(((nowElapsed - prepMs) / 1000L).toInt(), current.roundCumSec.last() + 1)
      } else current.roundCumSec
      val nextHr = if (autoFinalSplit) current.roundAvgHrBpm + takeRoundHrBpm() else current.roundAvgHrBpm
      val next = copy(
        accumulatedMs = nextAcc,
        lastStartRealtimeMs = nowMs,
        manualCounter = nextCounter,
        earlyFinishedSec = nextEarly
      )
      val updated = next.evaluate(nextAcc, current.isRunning)
      return TimerStepResult(
        next,
        current.copy(snapshot = updated, roundCumSec = nextCum, roundAvgHrBpm = nextHr),
        TimerEngine.detectCueBetween(current.snapshot, updated)
      )
    }
    companion object {
      fun start(preset: TimerPreset, isStandalone: Boolean, origin: LinkedTimerOrigin?, nowMs: Long, ghostCumSec: List<Int> = emptyList()): TimerStepResult {
        val s = Wod(preset, 0L, nowMs, 0, emptyMap())
        val ui = ActiveTimerUiState.Wod(preset, TimerEngine.evaluate(preset, 0L, true), isStandalone, origin, true, ghostCumSec = ghostCumSec)
        return TimerStepResult(s, ui, initialCueForPrep(preset.prepCountdownSec))
      }
    }
  }
}
