package com.cyril.workouttracker.timer

import android.content.Context
import android.os.SystemClock
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.hr.HeartRateMonitorCoordinator
import com.cyril.workouttracker.i18n.AppLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Singleton monotonic-clock timer coordinator backed by [WorkoutTimerService]
 * driving one sealed [ActiveTimerUiState] and one `50 ms` ticker coroutine so
 * `5D` Dense, `3×Max`, Normal Rest, and SmartWOD timers are mutually exclusive.
 */
object WorkoutTimerCoordinator {

  private val defaultScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
  private val _timerState = MutableStateFlow<ActiveTimerUiState>(ActiveTimerUiState.Idle)
  val timerState: StateFlow<ActiveTimerUiState> = _timerState.asStateFlow()

  private var runtimeSession: RuntimeTimerSession? = null
  private var tickJob: Job? = null
  private var appContext: Context? = null
  private var soundPlayer: SoundCuePlayer? = null
  @Volatile private var _currentLanguage: AppLanguage = AppLanguage.EN

  val currentLanguage: AppLanguage get() = _currentLanguage

  fun updateLanguage(lang: AppLanguage) {
    if (_currentLanguage == lang) return
    _currentLanguage = lang
    if (hasAnyActiveUncompletedTimer) syncService(appContext)
  }

  private var realtimeClock: () -> Long = { SystemClock.elapsedRealtime() }
  private var playCue: (Context?, SoundCueType) -> Unit = ::playAndroidCue
  private var syncService: (Context?) -> Unit = ::syncAndroidService
  private var tickJobFactory: (() -> Job)? = null

  val hasAnyRunningTimer: Boolean
    get() = _timerState.value.isRunning

  val hasAnyActiveUncompletedTimer: Boolean
    get() = _timerState.value.isActiveUncompleted

  private fun ensureSound(context: Context): SoundCuePlayer =
    soundPlayer ?: SoundCuePlayer(context.applicationContext).also { soundPlayer = it }

  private fun playAndroidCue(context: Context?, cue: SoundCueType) {
    if (context != null && cue != SoundCueType.NONE) ensureSound(context).play(cue)
  }

  private fun syncAndroidService(context: Context?) {
    if (context != null) WorkoutTimerService.syncServiceState(context)
  }

  private fun rememberContext(context: Context?) {
    context?.applicationContext?.let { appContext = it }
  }

  private fun startSession(context: Context?, step: TimerStepResult) {
    rememberContext(context)
    tickJob?.cancel()
    tickJob = null
    runtimeSession = step.session
    _timerState.value = step.uiState
    if (step.cue != SoundCueType.NONE) playCue(context ?: appContext, step.cue)
    syncService(context ?: appContext)
    syncTickJob()
  }

  private fun clearRoundHrOnPrepExit(prev: ActiveTimerUiState, next: ActiveTimerUiState) {
    if ((prev as? ActiveTimerUiState.Wod)?.snapshot?.phaseKind == ActivePhaseKind.PREP &&
      (next as? ActiveTimerUiState.Wod)?.snapshot?.phaseKind != ActivePhaseKind.PREP
    ) {
      HeartRateMonitorCoordinator.takeRoundAvgHr()
    }
  }

  private fun applyMutation(context: Context?, step: TimerStepResult, syncServiceNow: Boolean = true) {
    rememberContext(context)
    clearRoundHrOnPrepExit(_timerState.value, step.uiState)
    runtimeSession = step.session
    _timerState.value = step.uiState
    if (step.cue != SoundCueType.NONE) playCue(context ?: appContext, step.cue)
    if (syncServiceNow) syncService(context ?: appContext)
    syncTickJob()
  }

  private fun dismissActiveTimer(context: Context?) {
    rememberContext(context)
    val wasStandaloneWod = (_timerState.value as? ActiveTimerUiState.Wod)?.isStandalone == true
    tickJob?.cancel()
    tickJob = null
    runtimeSession = null
    _timerState.value = ActiveTimerUiState.Idle
    if (wasStandaloneWod) HeartRateMonitorCoordinator.resetSessionHr()
    syncService(context ?: appContext)
  }

  private fun syncTickJob() {
    val state = _timerState.value
    if (!state.isRunning || state.isCompleted) {
      tickJob?.cancel()
      tickJob = null
      return
    }
    if (tickJob?.isActive == true) return
    tickJob = tickJobFactory?.invoke() ?: defaultScope.launch {
      while (isActive) {
        delay(50L)
        if (!stepTick()) break
      }
    }
  }

  internal fun stepTick(): Boolean {
    val current = _timerState.value
    val session = runtimeSession ?: return false
    if (!current.isRunning || current.isCompleted) return false
    val step = session.tick(current, realtimeClock()) ?: return false
    clearRoundHrOnPrepExit(current, step.uiState)
    runtimeSession = step.session
    _timerState.value = step.uiState
    if (step.cue != SoundCueType.NONE) playCue(appContext, step.cue)
    if (step.uiState.isCompleted) {
      tickJob?.cancel()
      tickJob = null
      syncService(appContext)
      return false
    }
    return true
  }

  internal fun resetForTest(
    clock: () -> Long = { SystemClock.elapsedRealtime() },
    cueSink: (Context?, SoundCueType) -> Unit = ::playAndroidCue,
    serviceSync: (Context?) -> Unit = ::syncAndroidService,
    jobFactory: (() -> Job)? = null
  ) {
    tickJob?.cancel()
    tickJob = null
    runtimeSession = null
    appContext = null
    _currentLanguage = AppLanguage.EN
    _timerState.value = ActiveTimerUiState.Idle
    realtimeClock = clock
    playCue = cueSink
    syncService = serviceSync
    tickJobFactory = jobFactory
  }

  fun handleNotificationAction(context: Context?, intentAction: String): Boolean {
    val action = TimerNotificationAction.fromIntentAction(intentAction) ?: return false
    val state = _timerState.value
    if (action == TimerNotificationAction.STOP) {
      if (state is ActiveTimerUiState.Idle) return false
      dismissActiveTimer(context)
      return true
    }
    if (!state.isActiveUncompleted) return false
    return when (action) {
      TimerNotificationAction.TOGGLE_PAUSE -> {
        val step = runtimeSession?.togglePause(state, realtimeClock()) ?: return false
        applyMutation(context, step)
        true
      }
      TimerNotificationAction.ADVANCE_FAILURE ->
        if (state is ActiveTimerUiState.Failure) { advanceFailurePhase(context); true } else false
      TimerNotificationAction.ADD_REST_15S ->
        if (state is ActiveTimerUiState.NormalRest) { rememberContext(context); adjustNormalRestBy(15); true } else false
      TimerNotificationAction.WOD_INCREMENT_ROUND ->
        if (state is ActiveTimerUiState.Wod) { rememberContext(context); incrementManualRound(); true } else false
      TimerNotificationAction.WOD_NEXT_STAGE ->
        if (state is ActiveTimerUiState.Wod) { finishCurrentStageEarly(context); true } else false
      TimerNotificationAction.STOP -> false
    }
  }

  fun minimizeFullScreenTimer() {
    _timerState.value = _timerState.value.withFullScreenOpen(false)
  }

  fun expandFullScreenTimer() {
    _timerState.value = _timerState.value.withFullScreenOpen(true)
  }

  private inline fun <reified T : ActiveTimerUiState> togglePauseIf(context: Context?) {
    val state = _timerState.value as? T ?: return
    val step = runtimeSession?.togglePause(state, realtimeClock()) ?: return
    applyMutation(context, step)
  }

  // ---- Dense 5D Bar Controls ----

  fun startDense5D(
    context: Context?,
    exerciseName: String,
    totalMinutes: Int = 5,
    prepCountdownSec: Int = 10,
    intervalSec: Int = 60,
    origin: LinkedTimerOrigin? = null
  ) = startSession(context, RuntimeTimerSession.Dense.start(exerciseName, totalMinutes, prepCountdownSec, realtimeClock(), intervalSec, origin))

  fun updateDenseConfig(context: Context?, totalMinutes: Int, intervalSec: Int): ActiveTimerUiState.Dense? {
    val state = _timerState.value as? ActiveTimerUiState.Dense ?: return null
    val session = runtimeSession as? RuntimeTimerSession.Dense ?: return null
    val step = LiveTimerAdjuster.reanchorDense(session, state, totalMinutes, intervalSec, realtimeClock()) ?: return null
    applyMutation(context, step)
    return step.uiState as? ActiveTimerUiState.Dense
  }

  fun adjustDenseLive(context: Context?, deltaRounds: Int = 0, deltaIntervalSec: Int = 0): ActiveTimerUiState.Dense? {
    val state = _timerState.value as? ActiveTimerUiState.Dense ?: return null
    return updateDenseConfig(context, state.snapshot.totalMinutes + deltaRounds, state.snapshot.intervalSec + deltaIntervalSec)
  }

  fun togglePauseDense(context: Context?) = togglePauseIf<ActiveTimerUiState.Dense>(context)

  fun resetDense(context: Context?) {
    if (_timerState.value !is ActiveTimerUiState.Dense) return
    val session = runtimeSession as? RuntimeTimerSession.Dense ?: return
    startSession(context, session.reset(realtimeClock()))
  }

  fun dismissDense(context: Context?) {
    if (_timerState.value is ActiveTimerUiState.Dense) dismissActiveTimer(context)
  }

  // ---- 3×Max Failure + Rest Bar Controls ----

  fun startFailure3xMax(
    context: Context?,
    exerciseName: String,
    totalSets: Int = 3,
    restDurationSec: Int = 60,
    prepCountdownSec: Int = 10,
    origin: LinkedTimerOrigin? = null
  ) = startSession(
    context,
    RuntimeTimerSession.Failure.start(exerciseName, totalSets, restDurationSec, prepCountdownSec, realtimeClock(), origin)
  )

  fun updateFailureConfig(context: Context?, totalSets: Int, restDurationSec: Int): ActiveTimerUiState.Failure? {
    val state = _timerState.value as? ActiveTimerUiState.Failure ?: return null
    val session = runtimeSession as? RuntimeTimerSession.Failure ?: return null
    val step = LiveTimerAdjuster.reanchorFailure(session, state, totalSets, restDurationSec, realtimeClock()) ?: return null
    applyMutation(context, step)
    return step.uiState as? ActiveTimerUiState.Failure
  }

  fun adjustFailureLive(context: Context?, deltaSets: Int = 0, deltaRestSec: Int = 0): ActiveTimerUiState.Failure? {
    val state = _timerState.value as? ActiveTimerUiState.Failure ?: return null
    return updateFailureConfig(context, state.snapshot.totalSets + deltaSets, state.snapshot.restDurationSec + deltaRestSec)
  }

  fun advanceFailurePhase(context: Context?) {
    val state = _timerState.value as? ActiveTimerUiState.Failure ?: return
    val session = runtimeSession as? RuntimeTimerSession.Failure ?: return
    val step = session.advancePhase(state, realtimeClock()) ?: return
    applyMutation(context, step)
  }

  fun togglePauseFailure(context: Context?) = togglePauseIf<ActiveTimerUiState.Failure>(context)

  fun resetFailure(context: Context?) {
    if (_timerState.value !is ActiveTimerUiState.Failure) return
    val session = runtimeSession as? RuntimeTimerSession.Failure ?: return
    startSession(context, session.reset(realtimeClock()))
  }

  fun dismissFailure(context: Context?) {
    if (_timerState.value is ActiveTimerUiState.Failure) dismissActiveTimer(context)
  }

  // ---- Normal Strength Rest Bar Controls ----

  fun startNormalRestBar(context: Context?, exerciseName: String, durationSec: Int, origin: LinkedTimerOrigin? = null) =
    startSession(context, RuntimeTimerSession.NormalRest.start(exerciseName, durationSec, realtimeClock(), origin = origin))

  fun adjustNormalRestBy(deltaSec: Int): ActiveTimerUiState.NormalRest? {
    val state = _timerState.value as? ActiveTimerUiState.NormalRest ?: return null
    val session = runtimeSession as? RuntimeTimerSession.NormalRest ?: return null
    val step = session.adjustBy(state, deltaSec, realtimeClock()) ?: return null
    applyMutation(appContext, step)
    return step.uiState as? ActiveTimerUiState.NormalRest
  }

  fun updateNormalRestTarget(context: Context?, newDurationSec: Int): ActiveTimerUiState.NormalRest? {
    val state = _timerState.value as? ActiveTimerUiState.NormalRest ?: return null
    val session = runtimeSession as? RuntimeTimerSession.NormalRest ?: return null
    val step = LiveTimerAdjuster.reanchorNormalRest(session, state, newDurationSec, realtimeClock()) ?: return null
    applyMutation(context, step)
    return step.uiState as? ActiveTimerUiState.NormalRest
  }

  fun toggleNormalRestPause(context: Context?) = togglePauseIf<ActiveTimerUiState.NormalRest>(context)

  fun resetNormalRestBar(context: Context?) {
    val state = _timerState.value as? ActiveTimerUiState.NormalRest ?: return
    val session = runtimeSession as? RuntimeTimerSession.NormalRest ?: return
    startSession(context, session.reset(state, realtimeClock()))
  }

  fun dismissNormalRestBar(context: Context?) {
    if (_timerState.value is ActiveTimerUiState.NormalRest) dismissActiveTimer(context)
  }

  // ---- SmartWOD Parallel Timer Controls ----

  fun startWodPreset(
    context: Context?,
    preset: TimerPreset,
    isStandalone: Boolean = true,
    origin: LinkedTimerOrigin? = null,
    ghostCumSec: List<Int> = emptyList()
  ) {
    if (isStandalone) HeartRateMonitorCoordinator.resetSessionHr()
    HeartRateMonitorCoordinator.takeRoundAvgHr()
    startSession(context, RuntimeTimerSession.Wod.start(preset, isStandalone, origin, realtimeClock(), ghostCumSec))
  }

  fun updateWodActiveStage(
    context: Context?,
    transform: (TimerStageConfig) -> TimerStageConfig
  ): ActiveTimerUiState.Wod? {
    val state = _timerState.value as? ActiveTimerUiState.Wod ?: return null
    val session = runtimeSession as? RuntimeTimerSession.Wod ?: return null
    val step = LiveTimerAdjuster.reanchorWodStage(session, state, state.snapshot.stageIndex, transform, realtimeClock()) ?: return null
    applyMutation(context, step)
    return step.uiState as? ActiveTimerUiState.Wod
  }

  fun togglePauseWod(context: Context?) = togglePauseIf<ActiveTimerUiState.Wod>(context)

  fun incrementManualRound() {
    val state = _timerState.value as? ActiveTimerUiState.Wod ?: return
    val session = runtimeSession as? RuntimeTimerSession.Wod ?: return
    val step = session.incrementManualRound(state, realtimeClock(), HeartRateMonitorCoordinator::takeRoundAvgHr) ?: return
    applyMutation(appContext, step)
  }

  /**
   * Allows finishing a FOR_TIME stage early (or skipping current stage) and immediately advancing
   * into the next stage of a Combined Timer.
   */
  fun finishCurrentStageEarly(context: Context?) {
    val state = _timerState.value as? ActiveTimerUiState.Wod ?: return
    val session = runtimeSession as? RuntimeTimerSession.Wod ?: return
    val step = session.finishCurrentStageEarly(state, realtimeClock(), HeartRateMonitorCoordinator::takeRoundAvgHr) ?: return
    applyMutation(context, step)
  }

  fun stopAndClearWod(context: Context?) {
    if (_timerState.value is ActiveTimerUiState.Wod) dismissActiveTimer(context)
  }
}
