package com.cyril.workouttracker.ui.timer

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cyril.workouttracker.AppViewModel
import com.cyril.workouttracker.data.DraftEntryInput
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.ActivePhaseKind
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.DenseBarSnapshot
import com.cyril.workouttracker.timer.FailureSetBarSnapshot
import com.cyril.workouttracker.timer.LinkedTimerOrigin
import com.cyril.workouttracker.timer.RestBarSnapshot
import com.cyril.workouttracker.timer.RoundSplits
import com.cyril.workouttracker.timer.TimerEngine
import com.cyril.workouttracker.timer.TimerRuntimeSnapshot
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import com.cyril.workouttracker.ui.hr.FullScreenHeartRateBadge
import com.cyril.workouttracker.ui.train.LiveTimerAdjustChipRow
import com.cyril.workouttracker.ui.train.buildWodLiveAdjustButtons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullScreenTimerOverlay(viewModel: AppViewModel) {
  val context = LocalContext.current
  val cs = MaterialTheme.colorScheme
  val activeTimer by viewModel.activeTimerState.collectAsState()
  var logDraftSheet by remember { mutableStateOf<Pair<String, DraftEntryInput>?>(null) }

  val activeTone = TimerVisualTheme.resolveActiveTone(activeTimer)
  val palette = rememberAnimatedTimerPalette(activeTone)

  BackHandler { WorkoutTimerCoordinator.minimizeFullScreenTimer() }
  KeepScreenImmersiveEffect()

  Surface(
    color = palette.canvasColor,
    contentColor = palette.onCanvasColor,
    modifier = Modifier
      .fillMaxSize()
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
  ) {
    Box(modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
      ActiveTimerOverlayBody(
        timer = activeTimer,
        tone = activeTone,
        palette = palette,
        onAdjustTimer = viewModel::adjustActiveTimerAndSync,
        onOpenLogSheet = { title, prefill -> logDraftSheet = title to prefill }
      )
    }
  }

  logDraftSheet?.let { (initialTitle, initialDraft) ->
    val linkedOrigin = (activeTimer as? ActiveTimerUiState.Wod)?.linkedOrigin
    ModalBottomSheet(onDismissRequest = { logDraftSheet = null }, containerColor = cs.surfaceContainerLow) {
      LogTimerSessionSheetContent(
        initialTitle = initialTitle,
        initialDraft = initialDraft,
        isLinkedToTrain = linkedOrigin != null,
        onSave = { title, finalDraft, sessionRpe ->
          if (linkedOrigin != null) viewModel.applyLinkedTimerResult(linkedOrigin, finalDraft.copy(exerciseName = title))
          else viewModel.logStandaloneTimerDraft(title, finalDraft, sessionRpe)
          logDraftSheet = null
          WorkoutTimerCoordinator.stopAndClearWod(context)
        },
        onCancel = { logDraftSheet = null }
      )
    }
  }
}

@Composable
private fun KeepScreenImmersiveEffect() {
  val context = LocalContext.current
  val view = LocalView.current
  DisposableEffect(Unit) {
    val window = (context as? Activity)?.window
    window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val controller = window?.let { WindowCompat.getInsetsController(it, view) }
    controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    controller?.hide(WindowInsetsCompat.Type.systemBars())
    onDispose {
      window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      controller?.show(WindowInsetsCompat.Type.systemBars())
    }
  }
}

@Composable
private fun ActiveTimerOverlayBody(
  timer: ActiveTimerUiState,
  tone: TimerVisualTone,
  palette: TimerTonePalette,
  onAdjustTimer: (() -> ActiveTimerUiState?) -> Unit,
  onOpenLogSheet: (String, DraftEntryInput) -> Unit
) {
  val context = LocalContext.current
  when (timer) {
    ActiveTimerUiState.Idle -> Unit
    is ActiveTimerUiState.Wod -> WodFullScreenContent(
      wod = timer, preset = timer.preset, snap = timer.snapshot, isStandalone = timer.isStandalone, linkedOrigin = timer.linkedOrigin,
      tone = tone, palette = palette,
      onMinimize = { WorkoutTimerCoordinator.minimizeFullScreenTimer() },
      onExit = { WorkoutTimerCoordinator.stopAndClearWod(context) },
      onIncrementRound = { WorkoutTimerCoordinator.incrementManualRound() },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseWod(context) },
      onFinishStageEarly = { WorkoutTimerCoordinator.finishCurrentStageEarly(context) },
      onTransformStage = { tx -> onAdjustTimer { WorkoutTimerCoordinator.updateWodActiveStage(context, tx) } },
      onOpenLogSheet = onOpenLogSheet
    )
    is ActiveTimerUiState.Dense -> DenseFullScreenContent(
      denseBar = timer.snapshot, tone = tone, palette = palette,
      onMinimize = { WorkoutTimerCoordinator.minimizeFullScreenTimer() },
      onAdjustLive = { dr, di -> onAdjustTimer { WorkoutTimerCoordinator.adjustDenseLive(context, dr, di) } },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseDense(context) },
      onReset = { WorkoutTimerCoordinator.resetDense(context) },
      onDismiss = { WorkoutTimerCoordinator.dismissDense(context) }
    )
    is ActiveTimerUiState.Failure -> FailureFullScreenContent(
      failureBar = timer.snapshot, tone = tone, palette = palette,
      onMinimize = { WorkoutTimerCoordinator.minimizeFullScreenTimer() },
      onAdjustLive = { ds, dr -> onAdjustTimer { WorkoutTimerCoordinator.adjustFailureLive(context, ds, dr) } },
      onAdvancePhase = { WorkoutTimerCoordinator.advanceFailurePhase(context) },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseFailure(context) },
      onReset = { WorkoutTimerCoordinator.resetFailure(context) },
      onDismiss = { WorkoutTimerCoordinator.dismissFailure(context) }
    )
    is ActiveTimerUiState.NormalRest -> NormalRestFullScreenContent(
      restBar = timer.snapshot, tone = tone, palette = palette,
      onMinimize = { WorkoutTimerCoordinator.minimizeFullScreenTimer() },
      onAdjustSeconds = { delta -> onAdjustTimer { WorkoutTimerCoordinator.adjustNormalRestBy(delta) } },
      onTogglePause = { WorkoutTimerCoordinator.toggleNormalRestPause(context) },
      onReset = { WorkoutTimerCoordinator.resetNormalRestBar(context) },
      onDismiss = { WorkoutTimerCoordinator.dismissNormalRestBar(context) }
    )
  }
}

@Composable
private fun FullScreenTimerScaffold(
  header: @Composable () -> Unit,
  clockCard: @Composable () -> Unit,
  actions: @Composable () -> Unit
) {
  Column(
    modifier = Modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    header()
    FullScreenHeartRateBadge()
    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { clockCard() }
    actions()
  }
}

private fun buildPrefillWithOrigin(wod: ActiveTimerUiState.Wod, origin: LinkedTimerOrigin?): DraftEntryInput {
  val base = TimerEngine.buildLogDraftFromRun(wod.preset, wod.snapshot).copy(
    roundSplitsSec = RoundSplits.splitsFromCumulative(wod.roundCumSec),
    roundAvgHrBpm = wod.roundAvgHrBpm.takeIf { hr -> hr.any { it > 0 } }.orEmpty()
  )
  if (origin == null) return base
  return base.copy(
    exerciseName = origin.exerciseName,
    avgPowerText = origin.initialAvgPowerText.ifBlank { base.avgPowerText },
    difficultyNote = origin.initialDifficultyNote.ifBlank { base.difficultyNote },
    progressionSignal = origin.initialSignal
  )
}

@Composable
private fun WodFullScreenContent(
  wod: ActiveTimerUiState.Wod,
  preset: TimerPreset,
  snap: TimerRuntimeSnapshot,
  isStandalone: Boolean,
  linkedOrigin: LinkedTimerOrigin?,
  tone: TimerVisualTone,
  palette: TimerTonePalette,
  onMinimize: () -> Unit,
  onExit: () -> Unit,
  onIncrementRound: () -> Unit,
  onTogglePause: () -> Unit,
  onFinishStageEarly: () -> Unit,
  onTransformStage: ((TimerStageConfig) -> TimerStageConfig) -> Unit,
  onOpenLogSheet: (String, DraftEntryInput) -> Unit
) {
  val badgeText = when (snap.phaseKind) {
    ActivePhaseKind.PREP -> tr("GET READY", "BEREIT MACHEN")
    ActivePhaseKind.WORK -> snap.stageType.name.replace('_', ' ')
    ActivePhaseKind.REST -> tr("REST", "PAUSE")
    ActivePhaseKind.TRANSITION -> tr("TRANSITION", "WECHSEL")
    ActivePhaseKind.COMPLETE -> tr("COMPLETE", "FERTIG")
  }
  val isManualRoundStage = snap.stageType == TimerStageType.FOR_TIME || snap.stageType == TimerStageType.AMRAP
  FullScreenTimerScaffold(
    header = {
      FullScreenHeaderRow(
        title = preset.name,
        subtitle = tr("Stage ${snap.stageIndex + 1}/${snap.totalStages} • Elapsed ${formatSecondsShort(snap.totalWorkoutElapsedSec)}", "Abschnitt ${snap.stageIndex + 1}/${snap.totalStages} • Vergangen ${formatSecondsShort(snap.totalWorkoutElapsedSec)}"),
        palette = palette, onMinimize = onMinimize, onExit = onExit
      )
    },
    clockCard = {
      FullScreenClockCard(
        tone = tone, palette = palette, badgeText = badgeText, stageTitle = snap.stageLabel,
        displaySeconds = snap.displaySeconds, progress = snap.phaseProgress,
        countdownBannerSeconds = snap.countdownBannerSeconds,
        counter = TimerVisualTheme.resolveCounter(snap),
        rightFooter = snap.nextStageLabel?.let { "${tr("Next", "Nächster")}: $it" },
        activeMovementLines = snap.activeMovementLines,
        nextMovementLines = snap.nextMovementLines
      )
    },
    actions = {
      WodFullScreenActions(
        wod, preset, snap, isManualRoundStage, isStandalone, linkedOrigin, palette,
        onExit, onIncrementRound, onTogglePause, onFinishStageEarly, onTransformStage, onOpenLogSheet
      )
    }
  )
}

@Composable
private fun WodFullScreenActions(
  wod: ActiveTimerUiState.Wod,
  preset: TimerPreset,
  snap: TimerRuntimeSnapshot,
  isManualRoundStage: Boolean,
  isStandalone: Boolean,
  linkedOrigin: LinkedTimerOrigin?,
  palette: TimerTonePalette,
  onExit: () -> Unit,
  onIncrementRound: () -> Unit,
  onTogglePause: () -> Unit,
  onFinishStageEarly: () -> Unit,
  onTransformStage: ((TimerStageConfig) -> TimerStageConfig) -> Unit,
  onOpenLogSheet: (String, DraftEntryInput) -> Unit
) {
  val lang = LocalAppLanguage.current
  Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    if (!snap.isCompleted) {
      preset.stages.getOrNull(snap.stageIndex)?.let { activeStage ->
        LiveTimerAdjustChipRow(
          buttons = buildWodLiveAdjustButtons(activeStage, lang, onTransformStage),
          containerColor = palette.onCanvasColor.copy(alpha = 0.16f),
          contentColor = palette.onCanvasColor
        )
      }
    }
    if (!snap.isCompleted) GhostPaceText(wod, palette, Modifier.align(Alignment.CenterHorizontally))
    if (!snap.isCompleted && snap.phaseKind != ActivePhaseKind.PREP && isManualRoundStage) {
      FilledTonalButton(
        onClick = onIncrementRound, colors = tonalTimerButtonColors(palette),
        modifier = Modifier.fillMaxWidth().height(50.dp), shape = CircleShape
      ) { Text("${tr("+1 Round", "+1 Runde")} (${snap.manualCounter})", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
    }
    when {
      !snap.isCompleted -> {
        val advanceLabel = when {
          snap.phaseKind == ActivePhaseKind.PREP -> tr("Skip Prep →", "Vorbereitung überspr. →")
          snap.stageIndex < snap.totalStages - 1 -> tr("Next Stage →", "Nächster Abschnitt →")
          else -> tr("Finish ✓", "Beenden ✓")
        }
        FullScreenDualActionRow(if (snap.isRunning) "Pause" else tr("Resume", "Weiter"), onTogglePause, advanceLabel, onFinishStageEarly, palette)
      }
      isStandalone -> FullScreenDoneButton(tr("Log Session (Power / Notes / + = −)", "Einheit speichern (Leistung / Notizen / + = −)"), palette) {
        onOpenLogSheet(preset.name, buildPrefillWithOrigin(wod, null))
      }
      linkedOrigin != null -> {
        FullScreenDoneButton(tr("Apply to Workout (Power / Notes / + = −)", "Ins Workout übernehmen (Leistung / Notizen / + = −)"), palette) {
          onOpenLogSheet(linkedOrigin.exerciseName, buildPrefillWithOrigin(wod, linkedOrigin))
        }
        TextButton(onClick = onExit, colors = textTimerButtonColors(palette), modifier = Modifier.align(Alignment.CenterHorizontally)) {
          Text(tr("Done — Return to Workout", "Fertig — Zurück zum Workout"))
        }
      }
      else -> FullScreenDoneButton(tr("Done — Return to Workout", "Fertig — Zurück zum Workout"), palette, onExit)
    }
    if ((isStandalone || linkedOrigin != null) && !snap.isCompleted && snap.totalWorkoutElapsedSec > 0) {
      TextButton(
        onClick = {
          if (snap.isRunning) onTogglePause()
          onOpenLogSheet(linkedOrigin?.exerciseName ?: preset.name, buildPrefillWithOrigin(wod, linkedOrigin))
        },
        colors = textTimerButtonColors(palette),
        modifier = Modifier.align(Alignment.CenterHorizontally)
      ) { Text(if (linkedOrigin != null) tr("Stop & Apply to Workout", "Stoppen & ins Workout übernehmen") else tr("Stop & Log Session Now", "Stoppen & Einheit jetzt speichern")) }
    }
  }
}

@Composable
private fun DenseFullScreenContent(
  denseBar: DenseBarSnapshot,
  tone: TimerVisualTone,
  palette: TimerTonePalette,
  onMinimize: () -> Unit,
  onAdjustLive: (deltaRounds: Int, deltaIntervalSec: Int) -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  val badgeText = when {
    denseBar.isCompleted -> tr("5D COMPLETE", "5D FERTIG")
    denseBar.isPrepPhase -> tr("GET READY", "BEREIT MACHEN")
    denseBar.totalMinutes == 5 && denseBar.intervalSec == 60 -> "5D DENSE"
    else -> "${denseBar.totalMinutes}×${formatSecondsShort(denseBar.intervalSec)} DENSE"
  }
  FullScreenTimerScaffold(
    header = {
      FullScreenHeaderRow(
        title = denseBar.exerciseName,
        subtitle = if (denseBar.isCompleted) tr("All ${denseBar.totalMinutes} rounds complete", "Alle ${denseBar.totalMinutes} Runden abgeschlossen")
        else tr("${denseBar.setsRemainingAfterCurrent} sets left • Total left ${formatSecondsShort(denseBar.totalSecondsRemaining)}", "Noch ${denseBar.setsRemainingAfterCurrent} Sätze • Gesamt noch ${formatSecondsShort(denseBar.totalSecondsRemaining)}"),
        palette = palette, onMinimize = onMinimize, onExit = onDismiss
      )
    },
    clockCard = {
      FullScreenClockCard(
        tone = tone, palette = palette, badgeText = badgeText,
        stageTitle = if (denseBar.isPrepPhase) tr("Prepare for Set 1", "Bereit für Satz 1")
        else if (denseBar.intervalSec == 60) tr("Minute ${denseBar.currentMinuteNumber} of ${denseBar.totalMinutes}", "Minute ${denseBar.currentMinuteNumber} von ${denseBar.totalMinutes}")
        else tr("Round ${denseBar.currentMinuteNumber} of ${denseBar.totalMinutes}", "Runde ${denseBar.currentMinuteNumber} von ${denseBar.totalMinutes}"),
        displaySeconds = if (denseBar.isCompleted) 0 else denseBar.secondsRemainingInMinute,
        progress = denseBar.minuteProgress, countdownBannerSeconds = denseBar.countdownBannerSeconds,
        counter = TimerVisualTheme.resolveCounter(denseBar),
        rightFooter = when {
          denseBar.isCompleted -> tr("Done", "Fertig")
          denseBar.isPrepPhase -> tr("Next: Round 1", "Nächster: Runde 1")
          denseBar.currentMinuteNumber < denseBar.totalMinutes -> tr("Next: Round ${denseBar.currentMinuteNumber + 1}", "Nächster: Runde ${denseBar.currentMinuteNumber + 1}")
          else -> tr("Next: Finish", "Nächster: Ziel")
        }
      )
    },
    actions = {
      if (!denseBar.isCompleted) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          LiveTimerAdjustChipRow(
            buttons = listOf("-15s" to { onAdjustLive(0, -15) }, "+15s" to { onAdjustLive(0, 15) }, "-1 Rd" to { onAdjustLive(-1, 0) }, "+1 Rd" to { onAdjustLive(1, 0) }),
            containerColor = palette.onCanvasColor.copy(alpha = 0.16f),
            contentColor = palette.onCanvasColor
          )
          FullScreenDualActionRow(if (denseBar.isRunning) "Pause" else tr("Resume", "Weiter"), onTogglePause, "Reset", onReset, palette)
        }
      } else {
        FullScreenDoneButton(tr("Done — Log Sets in Train", "Fertig — Sätze im Training eintragen"), palette, onDismiss)
      }
    }
  )
}

@Composable
private fun FailureFullScreenContent(
  failureBar: FailureSetBarSnapshot,
  tone: TimerVisualTone,
  palette: TimerTonePalette,
  onMinimize: () -> Unit,
  onAdjustLive: (deltaSets: Int, deltaRestSec: Int) -> Unit,
  onAdvancePhase: () -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  val restLabel = formatSecondsShort(failureBar.restDurationSec)
  val badgeText = when {
    failureBar.isCompleted -> "${failureBar.totalSets}×MAX ${tr("COMPLETE", "FERTIG")}"
    failureBar.isPrepPhase -> tr("GET READY", "BEREIT MACHEN")
    failureBar.isRestPhase -> "$restLabel ${tr("REST", "PAUSE")}"
    else -> tr("TO FAILURE", "BIS MUSKELVERSAGEN")
  }
  FullScreenTimerScaffold(
    header = {
      FullScreenHeaderRow(
        title = failureBar.exerciseName,
        subtitle = when {
          failureBar.isCompleted -> tr("All ${failureBar.totalSets} sets complete", "Alle ${failureBar.totalSets} Sätze abgeschlossen")
          failureBar.isPrepPhase -> tr("Starting Set 1/${failureBar.totalSets}", "Start Satz 1/${failureBar.totalSets}")
          failureBar.isRestPhase -> tr("Next: Set ${failureBar.currentSetNumber + 1}/${failureBar.totalSets}", "Nächster: Satz ${failureBar.currentSetNumber + 1}/${failureBar.totalSets}")
          else -> tr("Go till failure, then tap below", "Bis Muskelversagen, dann unten tippen")
        },
        palette = palette, onMinimize = onMinimize, onExit = onDismiss
      )
    },
    clockCard = {
      FullScreenClockCard(
        tone = tone, palette = palette, badgeText = badgeText,
        stageTitle = when {
          failureBar.isPrepPhase -> tr("Prepare for Set 1", "Bereit für Satz 1")
          failureBar.isRestPhase -> tr("Rest Break", "Satzpause")
          failureBar.isCompleted -> tr("Finished", "Beendet")
          else -> tr("Set ${failureBar.currentSetNumber} of ${failureBar.totalSets}", "Satz ${failureBar.currentSetNumber} von ${failureBar.totalSets}")
        },
        displaySeconds = failureBar.displaySeconds, progress = failureBar.restProgress,
        countdownBannerSeconds = failureBar.countdownBannerSeconds,
        counter = TimerVisualTheme.resolveCounter(failureBar),
        rightFooter = when {
          failureBar.isRestPhase -> tr("Next: Set ${failureBar.currentSetNumber + 1}", "Nächster: Satz ${failureBar.currentSetNumber + 1}")
          !failureBar.isPrepPhase && !failureBar.isCompleted -> tr("Counting up", "Zählt hoch")
          else -> null
        }
      )
    },
    actions = { FailureFullScreenActions(failureBar, palette, onAdjustLive, onAdvancePhase, onTogglePause, onReset, onDismiss) }
  )
}

@Composable
private fun FailureFullScreenActions(
  failureBar: FailureSetBarSnapshot,
  palette: TimerTonePalette,
  onAdjustLive: (deltaSets: Int, deltaRestSec: Int) -> Unit,
  onAdvancePhase: () -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  val restLabel = formatSecondsShort(failureBar.restDurationSec)
  Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    if (!failureBar.isCompleted) {
      LiveTimerAdjustChipRow(
        buttons = listOf("-15s" to { onAdjustLive(0, -15) }, "+15s" to { onAdjustLive(0, 15) }, "-1 Set" to { onAdjustLive(-1, 0) }, "+1 Set" to { onAdjustLive(1, 0) }),
        containerColor = palette.onCanvasColor.copy(alpha = 0.16f),
        contentColor = palette.onCanvasColor
      )
      val primaryLabel = when {
        failureBar.isPrepPhase -> tr("Skip Prep → Set 1", "Vorbereitung überspr. → Satz 1")
        failureBar.isRestPhase -> tr("Skip Rest → Set ${failureBar.currentSetNumber + 1}", "Pause überspr. → Satz ${failureBar.currentSetNumber + 1}")
        failureBar.currentSetNumber < failureBar.totalSets -> tr("Failure (Start $restLabel Rest)", "Versagen ($restLabel Pause)")
        else -> tr("Done", "Fertig")
      }
      Button(
        onClick = onAdvancePhase, colors = primaryTimerButtonColors(palette),
        modifier = Modifier.fillMaxWidth().height(54.dp), shape = CircleShape
      ) { Text(primaryLabel, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
      FullScreenDualActionRow(if (failureBar.isRunning) "Pause" else tr("Resume", "Weiter"), onTogglePause, "Reset", onReset, palette, bothTonal = true)
    } else {
      FullScreenDoneButton(tr("Done — Log Reps & Weights", "Fertig — Wdh. & Gewichte eintragen"), palette, onDismiss)
    }
  }
}

@Composable
private fun NormalRestFullScreenContent(
  restBar: RestBarSnapshot,
  tone: TimerVisualTone,
  palette: TimerTonePalette,
  onMinimize: () -> Unit,
  onAdjustSeconds: (Int) -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  FullScreenTimerScaffold(
    header = {
      FullScreenHeaderRow(
        title = restBar.exerciseName,
        subtitle = if (restBar.isCompleted) tr("Ready for your next set", "Bereit für den nächsten Satz") else "${tr("Target", "Ziel")} ${formatSecondsShort(restBar.totalDurationSec)}",
        palette = palette, onMinimize = onMinimize, onExit = onDismiss
      )
    },
    clockCard = {
      FullScreenClockCard(
        tone = tone, palette = palette,
        badgeText = if (restBar.isCompleted) tr("REST COMPLETE", "PAUSE BEENDET") else tr("STRENGTH REST", "SATZPAUSE"),
        stageTitle = if (restBar.isCompleted) tr("Rest Complete", "Pause beendet") else tr("Rest Countdown", "Pausen-Countdown"),
        displaySeconds = restBar.remainingSeconds, progress = restBar.progress,
        countdownBannerSeconds = restBar.countdownBannerSeconds,
        counter = TimerVisualTheme.resolveCounter(restBar),
        rightFooter = when {
          restBar.isCompleted -> tr("Next set!", "Nächster Satz!")
          restBar.isRunning -> tr("Counting down", "Läuft")
          else -> tr("Paused", "Pausiert")
        }
      )
    },
    actions = {
      Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          if (!restBar.isCompleted) {
            FilledTonalButton(
              onClick = { onAdjustSeconds(-15) }, colors = tonalTimerButtonColors(palette),
              modifier = Modifier.weight(1f).height(48.dp), shape = CircleShape
            ) { Text("-15s", fontWeight = FontWeight.Bold, fontSize = 15.sp) }
          }
          FilledTonalButton(
            onClick = { onAdjustSeconds(15) }, colors = tonalTimerButtonColors(palette),
            modifier = Modifier.weight(1f).height(48.dp), shape = CircleShape
          ) { Text("+15s", fontWeight = FontWeight.Bold, fontSize = 15.sp) }
        }
        if (!restBar.isCompleted) {
          FullScreenDualActionRow(if (restBar.isRunning) "Pause" else tr("Resume", "Weiter"), onTogglePause, "Reset", onReset, palette)
        } else {
          FullScreenDoneButton(tr("Done — Back to Workout", "Fertig — Zurück zum Workout"), palette, onDismiss)
        }
      }
    }
  )
}

@Composable
private fun FullScreenDualActionRow(
  leftLabel: String,
  onLeftClick: () -> Unit,
  rightLabel: String,
  onRightClick: () -> Unit,
  palette: TimerTonePalette,
  bothTonal: Boolean = false
) {
  val btnHeight = if (bothTonal) 48.dp else 54.dp
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    if (bothTonal) {
      FilledTonalButton(onClick = onLeftClick, colors = tonalTimerButtonColors(palette), modifier = Modifier.weight(1f).height(btnHeight), shape = CircleShape) {
        Text(leftLabel, fontWeight = FontWeight.Bold)
      }
    } else {
      Button(onClick = onLeftClick, colors = primaryTimerButtonColors(palette), modifier = Modifier.weight(1f).height(btnHeight), shape = CircleShape) {
        Text(leftLabel, fontWeight = FontWeight.Bold, fontSize = 16.sp)
      }
    }
    FilledTonalButton(onClick = onRightClick, colors = tonalTimerButtonColors(palette), modifier = Modifier.weight(1f).height(btnHeight), shape = CircleShape) {
      Text(rightLabel, fontWeight = FontWeight.Bold)
    }
  }
}

@Composable
private fun FullScreenDoneButton(label: String, palette: TimerTonePalette, onClick: () -> Unit) {
  Button(onClick = onClick, colors = primaryTimerButtonColors(palette), modifier = Modifier.fillMaxWidth().height(56.dp), shape = CircleShape) {
    Text(label, fontWeight = FontWeight.Bold)
  }
}

@Composable
private fun FullScreenHeaderRow(
  title: String,
  subtitle: String,
  palette: TimerTonePalette,
  onMinimize: () -> Unit,
  onExit: () -> Unit
) {
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
    Column(modifier = Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.onCanvasColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.onCanvasColor.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
      FilledTonalButton(onClick = onMinimize, colors = tonalTimerButtonColors(palette), shape = CircleShape) { Text(tr("Minimize", "Minimieren")) }
      TextButton(onClick = onExit, colors = textTimerButtonColors(palette)) { Text(tr("Exit", "Beenden")) }
    }
  }
}
