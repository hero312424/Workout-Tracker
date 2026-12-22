package com.cyril.workouttracker.timer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.cyril.workouttracker.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class WorkoutTimerService : Service() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var tickerJob: Job? = null
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onCreate() {
    super.onCreate()
    ensureChannel()
    val lang = WorkoutTimerCoordinator.currentLanguage
    val initial = currentNotificationModel()
      ?: TimerNotificationModel("Workout Timer", lang.pick("Starting...", "Startet…"), emptyList())
    startForegroundCompat(buildNotification(initial))
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    intent?.action?.let { action ->
      if (TimerNotificationAction.fromIntentAction(action) != null) {
        WorkoutTimerCoordinator.handleNotificationAction(this, action)
      }
    }
    val model = currentNotificationModel()
    if (model == null) {
      val finishedText = WorkoutTimerCoordinator.currentLanguage.pick("Finished", "Beendet")
      startForegroundCompat(buildNotification(TimerNotificationModel("Workout Timer", finishedText, emptyList())))
      tickerJob?.cancel()
      syncPartialWakeLock(false)
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf(startId)
      return START_NOT_STICKY
    }
    startForegroundCompat(buildNotification(model))
    syncPartialWakeLock(WorkoutTimerCoordinator.hasAnyRunningTimer)
    startTickerLoop()
    return START_STICKY
  }

  private fun startTickerLoop() {
    if (!WorkoutTimerCoordinator.hasAnyRunningTimer) {
      tickerJob?.cancel()
      syncPartialWakeLock(false)
      return
    }
    if (tickerJob?.isActive == true) return
    tickerJob = serviceScope.launch {
      while (isActive) {
        delay(1000L)
        if (!WorkoutTimerCoordinator.hasAnyActiveUncompletedTimer) {
          syncPartialWakeLock(false)
          stopSelf()
          return@launch
        }
        val model = currentNotificationModel()
        if (model == null) {
          syncPartialWakeLock(false)
          stopSelf()
          return@launch
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(model)) }
        if (!WorkoutTimerCoordinator.hasAnyRunningTimer) {
          syncPartialWakeLock(false)
          return@launch
        }
      }
    }
  }

  private fun currentNotificationModel(): TimerNotificationModel? =
    buildTimerNotificationModel(WorkoutTimerCoordinator.timerState.value, WorkoutTimerCoordinator.currentLanguage)

  override fun onDestroy() {
    tickerJob?.cancel()
    serviceScope.cancel()
    syncPartialWakeLock(false)
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun syncPartialWakeLock(shouldHold: Boolean) {
    runCatching {
      if (shouldHold) {
        val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
          .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WorkoutTracker::TimerWakeLock")
          .apply { setReferenceCounted(false) }
          .also { wakeLock = it }
        if (!lock.isHeld) lock.acquire(2 * 60 * 60 * 1000L) // 2h safety cap
      } else if (wakeLock?.isHeld == true) {
        wakeLock?.release()
      }
    }
  }

  private fun startForegroundCompat(notification: Notification) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun ensureChannel() {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val lang = WorkoutTimerCoordinator.currentLanguage
    val channel = NotificationChannel(
      CHANNEL_ID,
      lang.pick("Active Workout Timers", "Aktive Workout-Timer"),
      NotificationManager.IMPORTANCE_LOW
    ).apply {
      description = lang.pick(
        "Shows live countdowns for Dense sets and SmartWOD timers",
        "Zeigt Live-Countdowns für 5D-Sätze und SmartWOD-Timer"
      )
      setShowBadge(false)
      lockscreenVisibility = Notification.VISIBILITY_PUBLIC
    }
    nm.createNotificationChannel(channel)
  }

  private fun buildNotification(model: TimerNotificationModel): Notification {
    val openIntent = Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pi = PendingIntent.getActivity(
      this,
      0,
      openIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val builder = NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
      .setContentTitle(model.title)
      .setContentText(model.content)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setContentIntent(pi)
    model.actions.forEach { button ->
      val actionIntent = Intent(this, WorkoutTimerService::class.java).apply {
        action = button.action.intentAction
      }
      val actionPi = PendingIntent.getService(
        this,
        button.action.ordinal + 100,
        actionIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
      builder.addAction(0, button.label, actionPi)
    }
    return builder.build()
  }

  companion object {
    private const val CHANNEL_ID = "workout_timer_channel"
    private const val NOTIFICATION_ID = 4101

    fun syncServiceState(context: Context) {
      val appCtx = context.applicationContext
      val intent = Intent(appCtx, WorkoutTimerService::class.java)
      runCatching {
        if (WorkoutTimerCoordinator.hasAnyActiveUncompletedTimer) {
          appCtx.startForegroundService(intent)
        } else {
          appCtx.stopService(intent)
        }
      }
    }
  }
}
