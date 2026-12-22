package com.cyril.workouttracker.timer

import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.i18n.AppLanguage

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

private fun stopButton(lang: AppLanguage): TimerNotificationButton =
  TimerNotificationButton(TimerNotificationAction.STOP, lang.pick("Stop", "Stopp"))

private fun pauseButton(isRunning: Boolean, lang: AppLanguage): TimerNotificationButton =
  TimerNotificationButton(
    action = TimerNotificationAction.TOGGLE_PAUSE,
    label = if (isRunning) "Pause" else lang.pick("Resume", "Weiter")
  )

private fun formatContent(detail: String, isRunning: Boolean, lang: AppLanguage): String =
  if (isRunning) detail else "${lang.pick("Paused", "Pausiert")} • $detail"

private fun buildWodNotification(wod: TimerRuntimeSnapshot, lang: AppLanguage): TimerNotificationModel {
  val title = wod.stageLabel.ifBlank { wod.presetName.ifBlank { "Workout Timer" } }
  val detail = when {
    wod.phaseKind == ActivePhaseKind.PREP -> "${lang.pick("Prep", "Vorbereitung")} • ${formatSecondsShort(wod.displaySeconds)}"
    wod.stageType == TimerStageType.AMRAP -> "${formatSecondsShort(wod.displaySeconds)} • ${wod.manualCounter.coerceAtLeast(0)} ${lang.pick("rds", "Rd")}"
    wod.stageType == TimerStageType.FOR_TIME -> "${formatSecondsShort(wod.displaySeconds)} • For Time"
    wod.stageType == TimerStageType.TRANSITION_REST -> "${formatSecondsShort(wod.displaySeconds)} • ${lang.pick("Rest", "Pause")}"
    else -> "${formatSecondsShort(wod.displaySeconds)} • Rd ${wod.currentRound.coerceAtLeast(1)}/${wod.totalRounds.coerceAtLeast(1)}"
  }
  val primaryStep = if (wod.stageType == TimerStageType.AMRAP && wod.phaseKind != ActivePhaseKind.PREP) {
    TimerNotificationButton(TimerNotificationAction.WOD_INCREMENT_ROUND, "+1 Rd")
  } else {
    TimerNotificationButton(TimerNotificationAction.WOD_NEXT_STAGE, lang.pick("Next", "Weiter"))
  }
  return TimerNotificationModel(
    title = title,
    content = formatContent(detail, wod.isRunning, lang),
    actions = listOf(pauseButton(wod.isRunning, lang), primaryStep, stopButton(lang))
  )
}

private fun buildFailureNotification(failure: FailureSetBarSnapshot, lang: AppLanguage): TimerNotificationModel {
  val (title, detail, stepLabel) = when {
    failure.isPrepPhase -> Triple(
      "3×Max • ${failure.exerciseName}",
      "${lang.pick("Get Ready", "Bereit machen")} • ${formatSecondsShort(failure.displaySeconds)}",
      lang.pick("Skip Prep", "Vorbereitung überspringen")
    )
    failure.isRestPhase -> Triple(
      "3×Max ${lang.pick("Rest", "Pause")} • ${failure.exerciseName}",
      lang.pick(
        "${formatSecondsShort(failure.displaySeconds)} left • Next: Set ${failure.currentSetNumber + 1}/${failure.totalSets}",
        "Noch ${formatSecondsShort(failure.displaySeconds)} • Nächster: Satz ${failure.currentSetNumber + 1}/${failure.totalSets}"
      ),
      lang.pick("Skip Rest", "Pause überspringen")
    )
    else -> Triple(
      "3×Max • ${failure.exerciseName}",
      lang.pick(
        "Set ${failure.currentSetNumber}/${failure.totalSets} to failure • ${formatSecondsShort(failure.displaySeconds)}",
        "Satz ${failure.currentSetNumber}/${failure.totalSets} bis Muskelversagen • ${formatSecondsShort(failure.displaySeconds)}"
      ),
      lang.pick("Failure -> Rest", "Versagen -> Pause")
    )
  }
  return TimerNotificationModel(
    title = title,
    content = formatContent(detail, failure.isRunning, lang),
    actions = listOf(
      pauseButton(failure.isRunning, lang),
      TimerNotificationButton(TimerNotificationAction.ADVANCE_FAILURE, stepLabel),
      stopButton(lang)
    )
  )
}

private fun buildDenseNotification(dense: DenseBarSnapshot, lang: AppLanguage): TimerNotificationModel {
  val detail = if (dense.isPrepPhase) {
    "${lang.pick("Get Ready", "Bereit machen")} • ${formatSecondsShort(dense.secondsRemainingInMinute)}"
  } else {
    lang.pick(
      "Min ${dense.currentMinuteNumber}/${dense.totalMinutes} • ${formatSecondsShort(dense.secondsRemainingInMinute)} left",
      "Min ${dense.currentMinuteNumber}/${dense.totalMinutes} • noch ${formatSecondsShort(dense.secondsRemainingInMinute)}"
    )
  }
  return TimerNotificationModel(
    title = "5D Dense • ${dense.exerciseName}",
    content = formatContent(detail, dense.isRunning, lang),
    actions = listOf(pauseButton(dense.isRunning, lang), stopButton(lang))
  )
}

private fun buildRestNotification(rest: RestBarSnapshot, lang: AppLanguage): TimerNotificationModel =
  TimerNotificationModel(
    title = "${lang.pick("Rest", "Pause")} • ${rest.exerciseName}",
    content = formatContent(
      lang.pick("${formatSecondsShort(rest.remainingSeconds)} left", "Noch ${formatSecondsShort(rest.remainingSeconds)}"),
      rest.isRunning,
      lang
    ),
    actions = listOf(
      pauseButton(rest.isRunning, lang),
      TimerNotificationButton(TimerNotificationAction.ADD_REST_15S, "+15s"),
      stopButton(lang)
    )
  )

fun buildTimerNotificationModel(
  state: ActiveTimerUiState,
  lang: AppLanguage = AppLanguage.EN
): TimerNotificationModel? {
  if (!state.isActiveUncompleted) return null
  return when (state) {
    ActiveTimerUiState.Idle -> null
    is ActiveTimerUiState.Wod -> buildWodNotification(state.snapshot, lang)
    is ActiveTimerUiState.Failure -> buildFailureNotification(state.snapshot, lang)
    is ActiveTimerUiState.Dense -> buildDenseNotification(state.snapshot, lang)
    is ActiveTimerUiState.NormalRest -> buildRestNotification(state.snapshot, lang)
  }
}
