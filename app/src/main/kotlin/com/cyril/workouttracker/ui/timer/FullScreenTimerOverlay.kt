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
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.timer.ActivePhaseKind
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.DenseBarSnapshot
import com.cyril.workouttracker.timer.FailureSetBarSnapshot
import com.cyril.workouttracker.timer.LinkedTimerOrigin
import com.cyril.workouttracker.timer.RestBarSnapshot
import com.cyril.workouttracker.timer.TimerEngine
import com.cyril.workouttracker.timer.TimerRuntimeSnapshot
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import com.cyril.workouttracker.ui.hr.FullScreenHeartRateBadge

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
        onSave = { title, finalDraft ->
          if (linkedOrigin != null) viewModel.applyLinkedTimerResult(linkedOrigin, finalDraft.copy(exerciseName = title))
          else viewModel.logStandaloneTimerDraft(title, finalDraft)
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
  onOpenLogSheet: (String, DraftEntryInput) -> Unit
) {
  val context = LocalContext.current
  when (timer) {
    ActiveTimerUiState.Idle -> Unit
    is ActiveTimerUiState.Wod -> WodFullScreenContent(
      preset = timer.preset, snap = timer.snapshot, isStandalone = timer.isStandalone, linkedOrigin = timer.linkedOrigin,
      tone = tone, palette = palette,
      onMinimize = { WorkoutTimerCoordinator.minimizeFullScreenTimer() },
      onExit = { WorkoutTimerCoordinator.stopAndClearWod(context) },
      onIncrementRound = { WorkoutTimerCoordinator.incrementManualRound() },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseWod(context) },
      onFinishStageEarly = { WorkoutTimerCoordinator.finishCurrentStageEarly(context) },
      onOpenLogSheet = onOpenLogSheet
    )
    is ActiveTimerUiState.Dense -> DenseFullScreenContent(
      denseBar = timer.snapshot, tone = tone, palette = palette,
      onMinimize = { WorkoutTimerCoordinator.minimizeFullScreenTimer() },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseDense(context) },
      onReset = { WorkoutTimerCoordinator.resetDense(context) },
      onDismiss = { WorkoutTimerCoordinator.dismissDense(context) }
    )
    is ActiveTimerUiState.Failure -> FailureFullScreenContent(
      failureBar = timer.snapshot, tone = tone, palette = palette,
      onMinimize = { WorkoutTimerCoordinator.minimizeFullScreenTimer() },
      onAdvancePhase = { WorkoutTimerCoordinator.advanceFailurePhase(context) },
      onTogglePause = { WorkoutTimerCoordinator.togglePauseFailure(context) },
      onReset = { WorkoutTimerCoordinator.resetFailure(context) },
      onDismiss = { WorkoutTimerCoordinator.dismissFailure(context) }
    )
    is ActiveTimerUiState.NormalRest -> NormalRestFullScreenContent(
      restBar = timer.snapshot, tone = tone, palette = palette,
      onMinimize = { WorkoutTimerCoordinator.minimizeFullScreenTimer() },
      onAdjustSeconds = { WorkoutTimerCoordinator.adjustNormalRestBy(it) },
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

private fun buildPrefillWithOrigin(
  preset: TimerPreset,
  snap: TimerRuntimeSnapshot,
  origin: LinkedTimerOrigin?
): DraftEntryInput {
  val base = TimerEngine.buildLogDraftFromRun(preset, snap)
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
  onOpenLogSheet: (String, DraftEntryInput) -> Unit
) {
  val badgeText = when (snap.phaseKind) {
    ActivePhaseKind.PREP -> "GET READY"
    ActivePhaseKind.WORK -> snap.stageType.name.replace('_', ' ')
    ActivePhaseKind.REST -> "REST"
    ActivePhaseKind.TRANSITION -> "TRANSITION"
    ActivePhaseKind.COMPLETE -> "COMPLETE"
  }
  val isManualRoundStage = snap.stageType == TimerStageType.FOR_TIME || snap.stageType == TimerStageType.AMRAP
  FullScreenTimerScaffold(
    header = {
      FullScreenHeaderRow(
        title = preset.name,
        subtitle = "Stage ${snap.stageIndex + 1}/${snap.totalStages} • Elapsed ${formatSecondsShort(snap.totalWorkoutElapsedSec)}",
        palette = palette, onMinimize = onMinimize, onExit = onExit
      )
    },
    clockCard = {
      FullScreenClockCard(
        tone = tone, palette = palette, badgeText = badgeText, stageTitle = snap.stageLabel,
        displaySeconds = snap.displaySeconds, progress = snap.phaseProgress,
        countdownBannerSeconds = snap.countdownBannerSeconds,
        counter = TimerVisualTheme.resolveCounter(snap),
        rightFooter = snap.nextStageLabel?.let { "Next: $it" },
        activeMovementLines = snap.activeMovementLines,
        nextMovementLines = snap.nextMovementLines
      )
    },
    actions = {
      WodFullScreenActions(
        preset, snap, isManualRoundStage, isStandalone, linkedOrigin, palette,
        onExit, onIncrementRound, onTogglePause, onFinishStageEarly, onOpenLogSheet
      )
    }
  )
}

@Composable
private fun WodFullScreenActions(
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
  onOpenLogSheet: (String, DraftEntryInput) -> Unit
) {
  Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    if (!snap.isCompleted && isManualRoundStage) {
      FilledTonalButton(
        onClick = onIncrementRound, colors = tonalTimerButtonColors(palette),
        modifier = Modifier.fillMaxWidth().height(50.dp), shape = CircleShape
      ) { Text("+1 Round (${snap.manualCounter})", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
    }
    when {
      !snap.isCompleted -> {
        val advanceLabel = when {
          snap.phaseKind == ActivePhaseKind.PREP -> "Skip Prep →"
          snap.stageIndex < snap.totalStages - 1 -> "Next Stage →"
          else -> "Finish ✓"
        }
        FullScreenDualActionRow(if (snap.isRunning) "Pause" else "Resume", onTogglePause, advanceLabel, onFinishStageEarly, palette)
      }
      isStandalone -> FullScreenDoneButton("Log Session (Power / Notes / + = −)", palette) {
        onOpenLogSheet(preset.name, buildPrefillWithOrigin(preset, snap, null))
      }
      linkedOrigin != null -> {
        FullScreenDoneButton("Apply to Workout (Power / Notes / + = −)", palette) {
          onOpenLogSheet(linkedOrigin.exerciseName, buildPrefillWithOrigin(preset, snap, linkedOrigin))
        }
        TextButton(onClick = onExit, colors = textTimerButtonColors(palette), modifier = Modifier.align(Alignment.CenterHorizontally)) {
          Text("Done — Return to Workout")
        }
      }
      else -> FullScreenDoneButton("Done — Return to Workout", palette, onExit)
    }
    if ((isStandalone || linkedOrigin != null) && !snap.isCompleted && snap.totalWorkoutElapsedSec > 0) {
      TextButton(
        onClick = {
          if (snap.isRunning) onTogglePause()
          onOpenLogSheet(linkedOrigin?.exerciseName ?: preset.name, buildPrefillWithOrigin(preset, snap, linkedOrigin))
        },
        colors = textTimerButtonColors(palette),
        modifier = Modifier.align(Alignment.CenterHorizontally)
      ) { Text(if (linkedOrigin != null) "Stop & Apply to Workout" else "Stop & Log Session Now") }
    }
  }
}

@Composable
private fun DenseFullScreenContent(
  denseBar: DenseBarSnapshot,
  tone: TimerVisualTone,
  palette: TimerTonePalette,
  onMinimize: () -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  val badgeText = when {
    denseBar.isCompleted -> "5D COMPLETE"
    denseBar.isPrepPhase -> "GET READY"
    else -> "5D DENSE"
  }
  FullScreenTimerScaffold(
    header = {
      FullScreenHeaderRow(
        title = denseBar.exerciseName,
        subtitle = if (denseBar.isCompleted) "All ${denseBar.totalMinutes} minutes complete"
        else "${denseBar.setsRemainingAfterCurrent} sets left • Total left ${formatSecondsShort(denseBar.totalSecondsRemaining)}",
        palette = palette, onMinimize = onMinimize, onExit = onDismiss
      )
    },
    clockCard = {
      FullScreenClockCard(
        tone = tone, palette = palette, badgeText = badgeText,
        stageTitle = if (denseBar.isPrepPhase) "Prepare for Set 1" else "Minute ${denseBar.currentMinuteNumber} of ${denseBar.totalMinutes}",
        displaySeconds = if (denseBar.isCompleted) 0 else denseBar.secondsRemainingInMinute,
        progress = denseBar.minuteProgress, countdownBannerSeconds = denseBar.countdownBannerSeconds,
        counter = TimerVisualTheme.resolveCounter(denseBar),
        rightFooter = when {
          denseBar.isCompleted -> "Done"
          denseBar.isPrepPhase -> "Next: Min 1"
          denseBar.currentMinuteNumber < denseBar.totalMinutes -> "Next: Min ${denseBar.currentMinuteNumber + 1}"
          else -> "Next: Finish"
        }
      )
    },
    actions = {
      if (!denseBar.isCompleted) {
        FullScreenDualActionRow(if (denseBar.isRunning) "Pause" else "Resume", onTogglePause, "Reset", onReset, palette)
      } else {
        FullScreenDoneButton("Done — Log Sets in Train", palette, onDismiss)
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
  onAdvancePhase: () -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  val badgeText = when {
    failureBar.isCompleted -> "3×MAX COMPLETE"
    failureBar.isPrepPhase -> "GET READY"
    failureBar.isRestPhase -> "1:00 REST"
    else -> "TO FAILURE"
  }
  FullScreenTimerScaffold(
    header = {
      FullScreenHeaderRow(
        title = failureBar.exerciseName,
        subtitle = when {
          failureBar.isCompleted -> "All ${failureBar.totalSets} sets complete"
          failureBar.isPrepPhase -> "Starting Set 1/${failureBar.totalSets}"
          failureBar.isRestPhase -> "Next: Set ${failureBar.currentSetNumber + 1}/${failureBar.totalSets}"
          else -> "Go till failure, then tap below"
        },
        palette = palette, onMinimize = onMinimize, onExit = onDismiss
      )
    },
    clockCard = {
      FullScreenClockCard(
        tone = tone, palette = palette, badgeText = badgeText,
        stageTitle = when {
          failureBar.isPrepPhase -> "Prepare for Set 1"
          failureBar.isRestPhase -> "Rest Break"
          failureBar.isCompleted -> "Finished"
          else -> "Set ${failureBar.currentSetNumber} of ${failureBar.totalSets}"
        },
        displaySeconds = failureBar.displaySeconds, progress = failureBar.restProgress,
        countdownBannerSeconds = failureBar.countdownBannerSeconds,
        counter = TimerVisualTheme.resolveCounter(failureBar),
        rightFooter = when {
          failureBar.isRestPhase -> "Next: Set ${failureBar.currentSetNumber + 1}"
          !failureBar.isPrepPhase && !failureBar.isCompleted -> "Counting up"
          else -> null
        }
      )
    },
    actions = { FailureFullScreenActions(failureBar, palette, onAdvancePhase, onTogglePause, onReset, onDismiss) }
  )
}

@Composable
private fun FailureFullScreenActions(
  failureBar: FailureSetBarSnapshot,
  palette: TimerTonePalette,
  onAdvancePhase: () -> Unit,
  onTogglePause: () -> Unit,
  onReset: () -> Unit,
  onDismiss: () -> Unit
) {
  Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    if (!failureBar.isCompleted) {
      val primaryLabel = when {
        failureBar.isPrepPhase -> "Skip Prep → Set 1"
        failureBar.isRestPhase -> "Skip Rest → Set ${failureBar.currentSetNumber + 1}"
        failureBar.currentSetNumber < failureBar.totalSets -> "Failure (Start 1:00 Rest)"
        else -> "Done"
      }
      Button(
        onClick = onAdvancePhase, colors = primaryTimerButtonColors(palette),
        modifier = Modifier.fillMaxWidth().height(54.dp), shape = CircleShape
      ) { Text(primaryLabel, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
      FullScreenDualActionRow(if (failureBar.isRunning) "Pause" else "Resume", onTogglePause, "Reset", onReset, palette, bothTonal = true)
    } else {
      FullScreenDoneButton("Done — Log Reps & Weights", palette, onDismiss)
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
        subtitle = if (restBar.isCompleted) "Ready for your next set" else "Target ${formatSecondsShort(restBar.totalDurationSec)}",
        palette = palette, onMinimize = onMinimize, onExit = onDismiss
      )
    },
    clockCard = {
      FullScreenClockCard(
        tone = tone, palette = palette,
        badgeText = if (restBar.isCompleted) "REST COMPLETE" else "STRENGTH REST",
        stageTitle = if (restBar.isCompleted) "Rest Complete" else "Rest Countdown",
        displaySeconds = restBar.remainingSeconds, progress = restBar.progress,
        countdownBannerSeconds = restBar.countdownBannerSeconds,
        counter = TimerVisualTheme.resolveCounter(restBar),
        rightFooter = when {
          restBar.isCompleted -> "Next set!"
          restBar.isRunning -> "Counting down"
          else -> "Paused"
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
          FullScreenDualActionRow(if (restBar.isRunning) "Pause" else "Resume", onTogglePause, "Reset", onReset, palette)
        } else {
          FullScreenDoneButton("Done — Back to Workout", palette, onDismiss)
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
      FilledTonalButton(onClick = onMinimize, colors = tonalTimerButtonColors(palette), shape = CircleShape) { Text("Minimize") }
      TextButton(onClick = onExit, colors = textTimerButtonColors(palette)) { Text("Exit") }
    }
  }
}
