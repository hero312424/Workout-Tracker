package com.cyril.workouttracker.timer

/**
 * Immutable UI snapshot and pure state transitions for the Normal Strength hands-free rest
 * countdown (`SetMode.NORMAL`), starting immediately with zero prep delay.
 */
data class RestBarSnapshot(
  val isVisible: Boolean = false,
  val exerciseName: String = "",
  val totalDurationSec: Int = 120,
  val remainingSeconds: Int = 0,
  val progress: Float = 0f,
  val countdownBannerSeconds: Int? = null,
  val isRunning: Boolean = false,
  val isCompleted: Boolean = false
) {
  companion object {
    const val MIN_ADJUSTED_REMAINING_MS = 1_000L
    const val MAX_REST_DURATION_MS = 3_600_000L

    data class RestCueState(
      val firedTenSecWarning: Boolean = false,
      val lastLowBeepSec: Int? = null,
      val firedFinishBeep: Boolean = false
    ) {
      fun resetForRemainingMs(remainingMs: Long): RestCueState {
        val remSec = remainingSecondsFor(remainingMs)
        return RestCueState(
          firedTenSecWarning = if (remSec > 10) false else firedTenSecWarning,
          lastLowBeepSec = if (remSec > 3) null else lastLowBeepSec?.takeIf { it >= remSec },
          firedFinishBeep = if (remainingMs > 0L) false else firedFinishBeep
        )
      }
    }

    fun remainingSecondsFor(remainingMs: Long): Int {
      val safeMs = remainingMs.coerceAtLeast(0L)
      return if (safeMs == 0L) 0 else ((safeMs + 999L) / 1000L).toInt()
    }

    fun adjustRemainingMs(
      currentRemainingMs: Long,
      deltaSec: Int,
      isCompleted: Boolean = false
    ): Long {
      if (isCompleted && deltaSec <= 0) return 0L
      val base = if (isCompleted) 0L else currentRemainingMs.coerceAtLeast(0L)
      return (base + deltaSec * 1000L).coerceIn(MIN_ADJUSTED_REMAINING_MS, MAX_REST_DURATION_MS)
    }

    fun compute(
      exerciseName: String,
      totalDurationMs: Long,
      remainingMs: Long,
      isRunning: Boolean
    ): RestBarSnapshot {
      val clampedRemMs = remainingMs.coerceAtLeast(0L)
      val safeTotalMs = maxOf(totalDurationMs, clampedRemMs).coerceAtLeast(1_000L)
      val totalSec = ((safeTotalMs + 999L) / 1000L).toInt().coerceAtLeast(1)

      if (clampedRemMs <= 0L) {
        return RestBarSnapshot(
          isVisible = true,
          exerciseName = exerciseName,
          totalDurationSec = totalSec,
          remainingSeconds = 0,
          progress = 1f,
          countdownBannerSeconds = null,
          isRunning = false,
          isCompleted = true
        )
      }

      val remSec = remainingSecondsFor(clampedRemMs)
      val elapsedMs = (safeTotalMs - clampedRemMs).coerceAtLeast(0L)
      val progress = (elapsedMs.toFloat() / safeTotalMs.toFloat()).coerceIn(0f, 1f)
      return RestBarSnapshot(
        isVisible = true,
        exerciseName = exerciseName,
        totalDurationSec = totalSec,
        remainingSeconds = remSec,
        progress = progress,
        countdownBannerSeconds = remSec.takeIf { it in 1..10 },
        isRunning = isRunning,
        isCompleted = false
      )
    }

    fun evaluateCue(
      prevRemainingMs: Long,
      newRemainingMs: Long,
      cueState: RestCueState
    ): Pair<SoundCueType, RestCueState> {
      val safePrev = prevRemainingMs.coerceAtLeast(0L)
      val safeNew = newRemainingMs.coerceAtLeast(0L)
      if (safeNew >= safePrev) return SoundCueType.NONE to cueState

      if (safeNew == 0L && !cueState.firedFinishBeep) {
        return SoundCueType.FINISH_BEEP to cueState.copy(firedFinishBeep = true)
      }

      val prevSec = remainingSecondsFor(safePrev)
      val newSec = remainingSecondsFor(safeNew)
      if (newSec == prevSec) return SoundCueType.NONE to cueState

      if (newSec <= 10 && prevSec > 10 && !cueState.firedTenSecWarning) {
        return SoundCueType.TEN_SEC_WARNING to cueState.copy(firedTenSecWarning = true)
      }

      if (newSec in 1..3 && cueState.lastLowBeepSec != newSec) {
        return SoundCueType.LOW_BEEP to cueState.copy(lastLowBeepSec = newSec)
      }

      return SoundCueType.NONE to cueState
    }
  }
}
