package com.cyril.workouttracker.timer

import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.formatSecondsShort

enum class TimerNotificationAction(val intentAction: String) {
  TOGGLE_PAUSE("com.cyril.workouttracker.timer.ACTION_TOGGLE_PAUSE"),
  ADVANCE_FAILURE("com.cyril.workouttracker.timer.ACTION_ADVANCE_FAILURE"),
  ADD_REST_15S("com.cyril.workouttracker.timer.ACTION_ADD_REST_15S"),
  WOD_INCREMENT_ROUND("com.cyril.workouttracker.timer.ACTION_WOD_INCREMENT_ROUND"),
  WOD_NEXT_STAGE("com.cyril.workouttracker.timer.ACTION_WOD_NEXT_STAGE"),
  STOP("com.cyril.workouttracker.timer.ACTION_STOP");

  companion object {
    fun fromIntentAction(intentAction: String?): TimerNotificationAction? =
      intentAction?.let { raw -> entries.firstOrNull { it.intentAction == raw } }
  }
}

data class TimerNotificationButton(
  val action: TimerNotificationAction,
  val label: String
)

data class TimerNotificationModel(
  val title: String,
  val content: String,
  val actions: List<TimerNotificationButton>
)

private val STOP_BUTTON = TimerNotificationButton(TimerNotificationAction.STOP, "Stop")

private fun pauseButton(isRunning: Boolean): TimerNotificationButton =
  TimerNotificationButton(
    action = TimerNotificationAction.TOGGLE_PAUSE,
    label = if (isRunning) "Pause" else "Resume"
  )

private fun formatContent(detail: String, isRunning: Boolean): String =
  if (isRunning) detail else "Paused • $detail"

private fun buildWodNotification(wod: TimerRuntimeSnapshot): TimerNotificationModel {
  val title = wod.stageLabel.ifBlank { wod.presetName.ifBlank { "Workout Timer" } }
  val detail = when {
    wod.phaseKind == ActivePhaseKind.PREP -> "Prep • ${formatSecondsShort(wod.displaySeconds)}"
    wod.stageType == TimerStageType.AMRAP -> "${formatSecondsShort(wod.displaySeconds)} • ${wod.manualCounter.coerceAtLeast(0)} rds"
    wod.stageType == TimerStageType.FOR_TIME -> "${formatSecondsShort(wod.displaySeconds)} • For Time"
    wod.stageType == TimerStageType.TRANSITION_REST -> "${formatSecondsShort(wod.displaySeconds)} • Rest"
    else -> "${formatSecondsShort(wod.displaySeconds)} • Rd ${wod.currentRound.coerceAtLeast(1)}/${wod.totalRounds.coerceAtLeast(1)}"
  }
  val primaryStep = if (wod.stageType == TimerStageType.AMRAP && wod.phaseKind != ActivePhaseKind.PREP) {
    TimerNotificationButton(TimerNotificationAction.WOD_INCREMENT_ROUND, "+1 Rd")
  } else {
    TimerNotificationButton(TimerNotificationAction.WOD_NEXT_STAGE, "Next")
  }
  return TimerNotificationModel(
    title = title,
    content = formatContent(detail, wod.isRunning),
    actions = listOf(pauseButton(wod.isRunning), primaryStep, STOP_BUTTON)
  )
}

private fun buildFailureNotification(failure: FailureSetBarSnapshot): TimerNotificationModel {
  val (title, detail, stepLabel) = when {
    failure.isPrepPhase -> Triple(
      "3×Max • ${failure.exerciseName}",
      "Get Ready • ${formatSecondsShort(failure.displaySeconds)}",
      "Skip Prep"
    )
    failure.isRestPhase -> Triple(
      "3×Max Rest • ${failure.exerciseName}",
      "${formatSecondsShort(failure.displaySeconds)} left • Next: Set ${failure.currentSetNumber + 1}/${failure.totalSets}",
      "Skip Rest"
    )
    else -> Triple(
      "3×Max • ${failure.exerciseName}",
      "Set ${failure.currentSetNumber}/${failure.totalSets} to failure • ${formatSecondsShort(failure.displaySeconds)}",
      "Failure -> Rest"
    )
  }
  return TimerNotificationModel(
    title = title,
    content = formatContent(detail, failure.isRunning),
    actions = listOf(
      pauseButton(failure.isRunning),
      TimerNotificationButton(TimerNotificationAction.ADVANCE_FAILURE, stepLabel),
      STOP_BUTTON
    )
  )
}

private fun buildDenseNotification(dense: DenseBarSnapshot): TimerNotificationModel {
  val detail = if (dense.isPrepPhase) {
    "Get Ready • ${formatSecondsShort(dense.secondsRemainingInMinute)}"
  } else {
    "Min ${dense.currentMinuteNumber}/${dense.totalMinutes} • ${formatSecondsShort(dense.secondsRemainingInMinute)} left"
  }
  return TimerNotificationModel(
    title = "5D Dense • ${dense.exerciseName}",
    content = formatContent(detail, dense.isRunning),
    actions = listOf(pauseButton(dense.isRunning), STOP_BUTTON)
  )
}

private fun buildRestNotification(rest: RestBarSnapshot): TimerNotificationModel =
  TimerNotificationModel(
    title = "Rest • ${rest.exerciseName}",
    content = formatContent("${formatSecondsShort(rest.remainingSeconds)} left", rest.isRunning),
    actions = listOf(
      pauseButton(rest.isRunning),
      TimerNotificationButton(TimerNotificationAction.ADD_REST_15S, "+15s"),
      STOP_BUTTON
    )
  )

fun buildTimerNotificationModel(state: ActiveTimerUiState): TimerNotificationModel? {
  if (!state.isActiveUncompleted) return null
  return when (state) {
    ActiveTimerUiState.Idle -> null
    is ActiveTimerUiState.Wod -> buildWodNotification(state.snapshot)
    is ActiveTimerUiState.Failure -> buildFailureNotification(state.snapshot)
    is ActiveTimerUiState.Dense -> buildDenseNotification(state.snapshot)
    is ActiveTimerUiState.NormalRest -> buildRestNotification(state.snapshot)
  }
}
