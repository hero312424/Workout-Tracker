package com.cyril.workouttracker

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cyril.workouttracker.data.ApkUpdateStatus
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.ui.history.HistoryScreen
import com.cyril.workouttracker.ui.settings.SettingsScreen
import com.cyril.workouttracker.ui.theme.AppIcons
import com.cyril.workouttracker.ui.theme.WorkoutTrackerTheme
import com.cyril.workouttracker.ui.timer.FullScreenTimerOverlay
import com.cyril.workouttracker.ui.timer.TimerScreen
import com.cyril.workouttracker.ui.train.TrainScreen

class MainActivity : ComponentActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    volumeControlStream = AudioManager.STREAM_MUSIC
    requestNotificationPermissionIfNeeded()

    setContent {
      WorkoutTrackerTheme {
        WorkoutTrackerApp()
      }
    }
  }

  override fun onStart() {
    super.onStart()
    ViewModelProvider(this)[AppViewModel::class.java].syncController.checkForApkUpdateIfDue()
  }

  override fun onResume() {
    super.onResume()
    ViewModelProvider(this)[AppViewModel::class.java].syncVaultOnResumeIfNeeded()
  }

  override fun onStop() {
    super.onStop()
    ViewModelProvider(this)[AppViewModel::class.java].flushActiveDraftsNow()
  }

  private fun requestNotificationPermissionIfNeeded() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val granted = ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.POST_NOTIFICATIONS
      ) == PackageManager.PERMISSION_GRANTED
      if (!granted) {
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
      }
    }
  }
}

@Composable
fun WorkoutTrackerApp(viewModel: AppViewModel = viewModel()) {
  val cs = MaterialTheme.colorScheme
  val appState by viewModel.appState.collectAsState()
  val selectedTab by viewModel.selectedTab.collectAsState()
  val snackbarNotice by viewModel.snackbarNotice.collectAsState()
  val activeTimer by viewModel.activeTimerState.collectAsState()
  val apkUpdateStatus by viewModel.syncController.apkUpdateStatus.collectAsState()
  val dismissedUpdateVersionCode by viewModel.syncController.dismissedUpdateVersionCode.collectAsState()
  val showFullScreenTimer = activeTimer !is ActiveTimerUiState.Idle && activeTimer.isFullScreenOpen
  val snackbarHostState = remember { SnackbarHostState() }

  LaunchedEffect(snackbarNotice) {
    val notice = snackbarNotice ?: return@LaunchedEffect
    val result = snackbarHostState.showSnackbar(
      message = notice.message,
      actionLabel = notice.actionLabel,
      duration = if (notice.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short
    )
    if (result == SnackbarResult.ActionPerformed) {
      notice.onAction?.invoke()
    }
    viewModel.clearSnackbar()
  }

  CompositionLocalProvider(LocalAppLanguage provides appState.settings.appLanguage) {
    val onInstallApkUpdate = rememberApkInstallAction(viewModel)
    Box(modifier = Modifier.fillMaxSize()) {
      Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = cs.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
          WorkoutBottomNavBar(
            selectedTab = selectedTab,
            isTimerRunning = (activeTimer as? ActiveTimerUiState.Wod)?.isRunning == true,
            hasUpdateAvailable = apkUpdateStatus is ApkUpdateStatus.UpdateAvailable ||
              apkUpdateStatus is ApkUpdateStatus.Downloading,
            onSelectTab = viewModel::selectTab
          )
        }
      ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
          val showBanner = selectedTab != BottomTab.SETTINGS && when (val st = apkUpdateStatus) {
            is ApkUpdateStatus.UpdateAvailable -> st.remoteVersionCode != dismissedUpdateVersionCode
            is ApkUpdateStatus.Downloading -> true
            else -> false
          }
          if (showBanner) {
            ApkUpdateBanner(
              status = apkUpdateStatus,
              onInstall = onInstallApkUpdate,
              onDismiss = {
                (apkUpdateStatus as? ApkUpdateStatus.UpdateAvailable)?.let {
                  viewModel.syncController.dismissUpdateBanner(it.remoteVersionCode)
                }
              }
            )
          }
          Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (selectedTab) {
              BottomTab.TRAIN -> TrainScreen(viewModel)
              BottomTab.TIMER -> TimerScreen(viewModel)
              BottomTab.HISTORY -> HistoryScreen(viewModel)
              BottomTab.SETTINGS -> SettingsScreen(viewModel, onInstallApkUpdate = onInstallApkUpdate)
            }
          }
        }
      }
      if (showFullScreenTimer) {
        FullScreenTimerOverlay(viewModel = viewModel)
      }
    }
  }
}

@Composable
private fun rememberApkInstallAction(viewModel: AppViewModel): () -> Unit {
  val context = LocalContext.current
  val unknownSourcesLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.StartActivityForResult()
  ) {
    if (context.packageManager.canRequestPackageInstalls()) {
      viewModel.syncController.launchApkUpdate(context)
    }
  }
  return {
    if (context.packageManager.canRequestPackageInstalls()) {
      viewModel.syncController.launchApkUpdate(context)
    } else {
      val settingsIntent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        "package:${context.packageName}".toUri()
      )
      val installPermMsg = viewModel.appState.value.settings.appLanguage.pick(
        "Allow installs from Workout Tracker once, then press Back.",
        "Installationen durch Workout Tracker einmalig erlauben, dann Zurück tippen."
      )
      if (runCatching { unknownSourcesLauncher.launch(settingsIntent) }.isSuccess) {
        viewModel.postMessage(installPermMsg)
      } else {
        viewModel.syncController.launchApkUpdate(context)
      }
    }
  }
}

@Composable
private fun WorkoutBottomNavBar(
  selectedTab: BottomTab,
  isTimerRunning: Boolean,
  hasUpdateAvailable: Boolean,
  onSelectTab: (BottomTab) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val tabs = listOf(
    Triple(BottomTab.TRAIN, tr("Train", "Training"), AppIcons.Train),
    Triple(BottomTab.TIMER, "Timer", AppIcons.Timer),
    Triple(BottomTab.HISTORY, tr("History", "Verlauf"), AppIcons.History),
    Triple(BottomTab.SETTINGS, tr("Settings", "Einstellungen"), AppIcons.Settings)
  )
  NavigationBar(containerColor = cs.surfaceContainer) {
    tabs.forEach { (tab, label, iconVec) ->
      val isSelected = selectedTab == tab
      val showDot = (tab == BottomTab.TIMER && isTimerRunning) ||
        (tab == BottomTab.SETTINGS && hasUpdateAvailable)
      NavigationBarItem(
        selected = isSelected,
        onClick = { onSelectTab(tab) },
        icon = {
          Box {
            Icon(imageVector = iconVec, contentDescription = label, modifier = Modifier.size(22.dp))
            if (showDot) {
              Box(
                modifier = Modifier
                  .align(Alignment.TopEnd)
                  .offset(x = 3.dp, y = (-2).dp)
                  .size(7.dp)
                  .clip(CircleShape)
                  .background(cs.primary)
              )
            }
          }
        },
        label = {
          Text(text = label, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium)
        }
      )
    }
  }
}

@Composable
private fun ApkUpdateBanner(
  status: ApkUpdateStatus,
  onInstall: () -> Unit,
  onDismiss: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val downloading = status as? ApkUpdateStatus.Downloading
  val available = status as? ApkUpdateStatus.UpdateAvailable
  val title = when {
    downloading != null -> {
      val pct = downloading.progressPercent?.let { " $it%" }.orEmpty()
      tr("Downloading ${downloading.remoteVersionName}…$pct", "Lade ${downloading.remoteVersionName} herunter…$pct")
    }
    available != null -> tr("Update available • ${available.remoteVersionName}", "Update verfügbar • ${available.remoteVersionName}")
    else -> return
  }
  val subtitle = when {
    downloading != null -> tr("Verifying GitHub Release package", "Prüfe GitHub-Release-Paket")
    available != null -> tr("Installed ${available.installedVersionName} • GitHub Releases", "Installiert ${available.installedVersionName} • GitHub Releases")
    else -> ""
  }
  Surface(
    color = cs.primaryContainer,
    contentColor = cs.onPrimaryContainer,
    shape = RoundedCornerShape(18.dp),
    tonalElevation = 2.dp,
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 12.dp, vertical = 6.dp)
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = title,
          style = MaterialTheme.typography.labelLarge,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Button(
          onClick = onInstall,
          enabled = downloading == null,
          shape = CircleShape,
          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
          modifier = Modifier.height(32.dp)
        ) {
          Text(if (downloading != null) tr("Downloading…", "Lädt…") else tr("Update", "Aktualisieren"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        if (downloading == null) {
          TextButton(
            onClick = onDismiss,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
            modifier = Modifier.height(32.dp)
          ) {
            Text("✕", fontSize = 12.sp)
          }
        }
      }
    }
  }
}
