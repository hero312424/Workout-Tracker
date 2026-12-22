package com.cyril.workouttracker.timer

internal fun ceilSeconds(ms: Long): Int = ((ms.coerceAtLeast(0L) + 999L) / 1000L).toInt()

internal fun countdownCueForRemainingSec(
  prevRemSec: Int,
  newRemSec: Int,
  perMinute: Boolean = false
): SoundCueType {
  if (newRemSec == prevRemSec) return SoundCueType.NONE
  val sec = if (perMinute) newRemSec % 60 else newRemSec
  return when {
    perMinute && newRemSec > 0 && sec == 0 -> SoundCueType.HIGH_BEEP
    sec == 10 -> SoundCueType.TEN_SEC_WARNING
    sec in 1..3 -> SoundCueType.LOW_BEEP
    else -> SoundCueType.NONE
  }
}

data class DenseBarSnapshot(
  val isVisible: Boolean = false,
  val exerciseName: String = "",
  val totalMinutes: Int = 5,
  val intervalSec: Int = 60,
  val isPrepPhase: Boolean = false,
  val currentMinuteNumber: Int = 1, // 1..totalMinutes
  val setsRemainingAfterCurrent: Int = 4,
  val elapsedInMinuteMs: Long = 0L,
  val minuteProgress: Float = 0f, // 0f..1f sweeping each prep/interval
  val secondsRemainingInMinute: Int = 60,
  val totalSecondsRemaining: Int = 300,
  val countdownBannerSeconds: Int? = null,
  val isRunning: Boolean = false,
  val isCompleted: Boolean = false
) {
  companion object {
    fun compute(
      exerciseName: String,
      elapsedMs: Long,
      totalMinutes: Int = 5,
      isRunning: Boolean,
      prepCountdownSec: Int = 0,
      intervalSec: Int = 60
    ): DenseBarSnapshot {
      val safeTotalMin = totalMinutes.coerceAtLeast(1)
      val safeIntervalSec = intervalSec.coerceAtLeast(5)
      val intervalMs = safeIntervalSec * 1000L
      val prepMs = prepCountdownSec.coerceAtLeast(0) * 1000L
      val totalWorkMs = safeTotalMin * intervalMs
      val totalMs = prepMs + totalWorkMs
      val clamped = elapsedMs.coerceIn(0L, totalMs)
      val base = DenseBarSnapshot(
        isVisible = true,
        exerciseName = exerciseName,
        totalMinutes = safeTotalMin,
        intervalSec = safeIntervalSec,
        isRunning = isRunning
      )

      if (prepMs > 0L && clamped < prepMs) {
        val remPrepSec = ceilSeconds(prepMs - clamped).coerceIn(1, prepCountdownSec)
        return base.copy(
          isPrepPhase = true,
          currentMinuteNumber = 1,
          setsRemainingAfterCurrent = safeTotalMin,
          elapsedInMinuteMs = clamped,
          minuteProgress = (clamped.toFloat() / prepMs.toFloat()).coerceIn(0f, 1f),
          secondsRemainingInMinute = remPrepSec,
          totalSecondsRemaining = safeTotalMin * safeIntervalSec,
          countdownBannerSeconds = remPrepSec.takeIf { it in 1..10 }
        )
      }

      if (clamped >= totalMs) {
        return base.copy(
          currentMinuteNumber = safeTotalMin,
          setsRemainingAfterCurrent = 0,
          elapsedInMinuteMs = intervalMs,
          minuteProgress = 1f,
          secondsRemainingInMinute = 0,
          totalSecondsRemaining = 0,
          isRunning = false,
          isCompleted = true
        )
      }

      val workElapsed = clamped - prepMs
      val minuteIdx = (workElapsed / intervalMs).toInt().coerceIn(0, safeTotalMin - 1)
      val inMinMs = workElapsed % intervalMs
      val secRemInMin = ceilSeconds(intervalMs - inMinMs).coerceIn(1, safeIntervalSec)
      return base.copy(
        currentMinuteNumber = minuteIdx + 1,
        setsRemainingAfterCurrent = (safeTotalMin - (minuteIdx + 1)).coerceAtLeast(0),
        elapsedInMinuteMs = inMinMs,
        minuteProgress = (inMinMs.toFloat() / intervalMs.toFloat()).coerceIn(0f, 1f),
        secondsRemainingInMinute = secRemInMin,
        totalSecondsRemaining = ceilSeconds(totalWorkMs - workElapsed),
        countdownBannerSeconds = secRemInMin.takeIf { it in 1..10 }
      )
    }

    fun cueForSecondTransition(
      prevElapsedMs: Long,
      newElapsedMs: Long,
      totalMinutes: Int = 5,
      prepCountdownSec: Int = 0,
      intervalSec: Int = 60
    ): SoundCueType {
      if (newElapsedMs <= prevElapsedMs) return SoundCueType.NONE
      val safeIntervalSec = intervalSec.coerceAtLeast(5)
      val intervalMs = safeIntervalSec * 1000L
      val prepMs = prepCountdownSec.coerceAtLeast(0) * 1000L
      val totalMs = prepMs + totalMinutes.coerceAtLeast(1) * intervalMs
      if (prevElapsedMs < totalMs && newElapsedMs >= totalMs) return SoundCueType.FINISH_BEEP

      if (prepMs > 0L) {
        if (prevElapsedMs < prepMs && newElapsedMs >= prepMs) return SoundCueType.HIGH_BEEP
        if (newElapsedMs < prepMs) {
          return countdownCueForRemainingSec(
            prevRemSec = ceilSeconds(prepMs - prevElapsedMs),
            newRemSec = ceilSeconds(prepMs - newElapsedMs)
          )
        }
      }

      val prevWholeSec = ((prevElapsedMs - prepMs).coerceAtLeast(0L) / 1000L).toInt()
      val newWholeSec = ((newElapsedMs - prepMs).coerceAtLeast(0L) / 1000L).toInt()
      if (newWholeSec == prevWholeSec) return SoundCueType.NONE

      val secInInterval = newWholeSec % safeIntervalSec
      val remInInterval = safeIntervalSec - secInInterval
      return when {
        secInInterval == 0 -> SoundCueType.HIGH_BEEP
        remInInterval == 10 -> SoundCueType.TEN_SEC_WARNING
        remInInterval in 1..3 -> SoundCueType.LOW_BEEP
        else -> SoundCueType.NONE
      }
    }
  }
}

/**
 * Snapshot for the `3×Max` Quick KB / Bodyweight timer bar:
 * 10s Prep -> Set 1 (count up to failure) -> 1:00 Rest -> Set 2 (to failure) -> 1:00 Rest -> Set 3 (to failure) -> Done.
 */
data class FailureSetBarSnapshot(
  val isVisible: Boolean = false,
  val exerciseName: String = "",
  val totalSets: Int = 3,
  val restDurationSec: Int = 60,
  val phaseIndex: Int = 0, // -1 = Prep, Even >= 0 = Work set (0, 2, 4), Odd = Rest break (1, 3), >= 5 = Completed
  val currentSetNumber: Int = 1,
  val isPrepPhase: Boolean = false,
  val isRestPhase: Boolean = false,
  val displaySeconds: Int = 0,
  val restProgress: Float = 0f,
  val countdownBannerSeconds: Int? = null,
  val isRunning: Boolean = false,
  val isCompleted: Boolean = false
) {
  companion object {
    data class TickAdvance(
      val phaseIndex: Int,
      val phaseElapsedMs: Long,
      val cue: SoundCueType
    )

    fun finalPhaseIndex(totalSets: Int = 3): Int = (totalSets.coerceAtLeast(1) * 2) - 1

    fun compute(
      exerciseName: String,
      phaseIndex: Int,
      phaseElapsedMs: Long,
      totalSets: Int = 3,
      restDurationSec: Int = 60,
      isRunning: Boolean,
      prepCountdownSec: Int = 10
    ): FailureSetBarSnapshot {
      val safeSets = totalSets.coerceAtLeast(1)
      val safeRestSec = restDurationSec.coerceAtLeast(5)
      val safePrepSec = prepCountdownSec.coerceAtLeast(1)
      val donePhase = finalPhaseIndex(safeSets)
      val safeElapsed = phaseElapsedMs.coerceAtLeast(0L)
      val base = FailureSetBarSnapshot(
        isVisible = true,
        exerciseName = exerciseName,
        totalSets = safeSets,
        restDurationSec = safeRestSec,
        phaseIndex = phaseIndex,
        isRunning = isRunning
      )

      if (phaseIndex < 0) {
        val prepMs = safePrepSec * 1000L
        val clamped = safeElapsed.coerceIn(0L, prepMs)
        val remSec = ceilSeconds(prepMs - clamped).coerceIn(0, safePrepSec)
        return base.copy(
          phaseIndex = -1,
          currentSetNumber = 1,
          isPrepPhase = true,
          displaySeconds = remSec,
          restProgress = (clamped.toFloat() / prepMs.toFloat()).coerceIn(0f, 1f),
          countdownBannerSeconds = remSec.takeIf { it in 1..10 }
        )
      }

      if (phaseIndex >= donePhase) {
        return base.copy(
          phaseIndex = donePhase,
          currentSetNumber = safeSets,
          displaySeconds = 0,
          restProgress = 1f,
          isRunning = false,
          isCompleted = true
        )
      }

      val isRest = phaseIndex % 2 == 1
      val setNum = (phaseIndex / 2) + 1
      return if (!isRest) {
        val elapsedSec = (safeElapsed / 1000L).toInt()
        base.copy(
          currentSetNumber = setNum,
          displaySeconds = elapsedSec,
          restProgress = ((setNum - 1).toFloat() / safeSets.toFloat()).coerceIn(0f, 1f),
          countdownBannerSeconds = (60 - (elapsedSec % 60)).takeIf { it in 1..10 }
        )
      } else {
        val restMs = safeRestSec * 1000L
        val clamped = safeElapsed.coerceIn(0L, restMs)
        val remSec = ceilSeconds(restMs - clamped).coerceIn(0, safeRestSec)
        val remInMinute = remSec % 60
        base.copy(
          currentSetNumber = setNum,
          isRestPhase = true,
          displaySeconds = remSec,
          restProgress = (clamped.toFloat() / restMs.toFloat()).coerceIn(0f, 1f),
          countdownBannerSeconds = if (remSec > 0 && remInMinute in 1..10) remInMinute else null
        )
      }
    }

    fun evaluateTick(
      phaseIndex: Int,
      prevPhaseElapsedMs: Long,
      newPhaseElapsedMs: Long,
      totalSets: Int = 3,
      restDurationSec: Int = 60,
      prepCountdownSec: Int = 10
    ): TickAdvance {
      val donePhase = finalPhaseIndex(totalSets)
      if (phaseIndex >= donePhase) return TickAdvance(donePhase, 0L, SoundCueType.NONE)
      val safePrev = prevPhaseElapsedMs.coerceAtLeast(0L)
      val safeNew = newPhaseElapsedMs.coerceAtLeast(0L)

      if (phaseIndex < 0) {
        val prepMs = prepCountdownSec.coerceAtLeast(1) * 1000L
        if (safeNew >= prepMs) return TickAdvance(0, safeNew - prepMs, SoundCueType.HIGH_BEEP)
        val cue = countdownCueForRemainingSec(ceilSeconds(prepMs - safePrev), ceilSeconds(prepMs - safeNew))
        return TickAdvance(-1, safeNew, cue)
      }

      if (phaseIndex % 2 == 0) {
        val prevSec = (safePrev / 1000L).toInt()
        val newSec = (safeNew / 1000L).toInt()
        val cue = if (newSec > prevSec) {
          val secInMin = newSec % 60
          when {
            newSec > 0 && secInMin == 0 -> SoundCueType.HIGH_BEEP
            secInMin == 50 -> SoundCueType.TEN_SEC_WARNING
            secInMin in 57..59 -> SoundCueType.LOW_BEEP
            else -> SoundCueType.NONE
          }
        } else SoundCueType.NONE
        return TickAdvance(phaseIndex, safeNew, cue)
      }

      val restMs = restDurationSec.coerceAtLeast(5) * 1000L
      if (safeNew >= restMs) return TickAdvance(phaseIndex + 1, safeNew - restMs, SoundCueType.HIGH_BEEP)
      val cue = countdownCueForRemainingSec(
        prevRemSec = ceilSeconds(restMs - safePrev),
        newRemSec = ceilSeconds(restMs - safeNew),
        perMinute = true
      )
      return TickAdvance(phaseIndex, safeNew, cue)
    }

    fun advanceManualPhase(phaseIndex: Int, totalSets: Int = 3): Pair<Int, SoundCueType> {
      if (phaseIndex < 0) return 0 to SoundCueType.HIGH_BEEP
      val donePhase = finalPhaseIndex(totalSets)
      if (phaseIndex >= donePhase) return donePhase to SoundCueType.NONE
      val nextPhase = phaseIndex + 1
      val cue = when {
        nextPhase >= donePhase -> SoundCueType.FINISH_BEEP
        nextPhase % 2 == 1 -> SoundCueType.LOW_BEEP
        else -> SoundCueType.HIGH_BEEP
      }
      return nextPhase to cue
    }
  }
}
