package com.cyril.workouttracker

import android.content.Context
import android.content.Intent
import com.cyril.workouttracker.data.ApkUpdateStatus
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DriveSyncStatus
import com.cyril.workouttracker.data.DriveVaultConfig
import com.cyril.workouttracker.data.EmomMode
import com.cyril.workouttracker.data.ImportBackupResult
import com.cyril.workouttracker.data.LoggedEntry
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.SeedTemplates
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.WeekScheduleCalculator
import com.cyril.workouttracker.data.WodFormat
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.i18n.AppLanguage
import com.cyril.workouttracker.i18n.chipLabel
import com.cyril.workouttracker.i18n.localizeTemplateDisplayTitle
import com.cyril.workouttracker.timer.ActiveTimerUiState
import com.cyril.workouttracker.timer.FailureSetBarSnapshot
import com.cyril.workouttracker.timer.TimerNotificationAction
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import com.cyril.workouttracker.timer.buildTimerNotificationModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLanguageAndLocalizationTest {

  @Test
  fun `AppLanguage normalization and AppSettings sanitization handle valid, regional, and malformed codes`() {
    val defaultSettings = AppSettings()
    assertEquals("en", defaultSettings.languageCode)
    assertEquals(AppLanguage.EN, defaultSettings.appLanguage)

    assertEquals("en", AppSettings(languageCode = "fr").sanitized().languageCode)
    assertEquals(AppLanguage.EN, AppLanguage.fromCode(null))
    assertEquals(AppLanguage.EN, AppLanguage.fromCode(""))
    assertEquals(AppLanguage.EN, AppLanguage.fromCode("   "))
    assertEquals(AppLanguage.EN, AppLanguage.fromCode("en-GB"))

    assertEquals("de", AppSettings(languageCode = "DE").sanitized().languageCode)
    assertEquals("de", AppSettings(languageCode = "de-CH").sanitized().languageCode)
    assertEquals(AppLanguage.DE, AppLanguage.fromCode("  De_AT "))
    assertEquals(AppLanguage.DE, AppSettings(languageCode = "de-DE").appLanguage)
  }

  @Test
  fun `WTV1 wtenc round-trip, mergeStates propagation, and legacy JSON import default`() {
    val passphrase = "strong-test-passphrase"
    val remoteState = PersistedAppState(
      settings = AppSettings(languageCode = "de", updatedAtEpochMs = 500L)
    )
    val encoded = SessionStateReducer.exportJson(remoteState).toByteArray(Charsets.UTF_8)
    val encrypted = VaultCrypto.encryptBytes(encoded, passphrase)
    val decryptedJson = VaultCrypto.decryptBytes(encrypted, passphrase).toString(Charsets.UTF_8)
    val decodedRemote = SessionStateReducer.parseImportJson(decryptedJson)

    assertEquals("de", decodedRemote.settings.languageCode)
    assertEquals(AppLanguage.DE, decodedRemote.settings.appLanguage)

    val olderLocal = PersistedAppState(
      settings = AppSettings(languageCode = "en", updatedAtEpochMs = 100L)
    )
    val merged = SessionStateReducer.mergeStates(olderLocal, decodedRemote)
    assertEquals("de", merged.settings.languageCode)

    val legacyJsonMissingLanguage = """
      {
        "seededVersion": 1,
        "settings": {
          "anchorMondayIso": "2026-11-16",
          "weightStepKg": 2.5,
          "repStep": 1,
          "normalRestSec": 120,
          "updatedAtEpochMs": 200
        },
        "templates": {},
        "sessions": []
      }
    """.trimIndent()
    val importedLegacy = SessionStateReducer.parseImportJson(legacyJsonMissingLanguage)
    assertEquals("en", importedLegacy.settings.languageCode)
    assertEquals(AppLanguage.EN, importedLegacy.settings.appLanguage)
  }

  @Test
  fun `weekday, mode, and default template titles localize without mutating custom titles or CSV schema`() {
    assertEquals("Mon", WeekScheduleCalculator.weekdayShortLabel(1, AppLanguage.EN))
    assertEquals("Mo", WeekScheduleCalculator.weekdayShortLabel(1, AppLanguage.DE))
    assertEquals("Sun", WeekScheduleCalculator.weekdayShortLabel(7, AppLanguage.EN))
    assertEquals("So", WeekScheduleCalculator.weekdayShortLabel(7, AppLanguage.DE))
    assertEquals("Montag", WeekScheduleCalculator.weekdayFullLabel(1, AppLanguage.DE))
    assertEquals("Sonntag", WeekScheduleCalculator.weekdayFullLabel(7, AppLanguage.DE))

    assertEquals("Monday A", localizeTemplateDisplayTitle("Monday A", AppLanguage.EN))
    assertEquals("Montag A", localizeTemplateDisplayTitle("Monday A", AppLanguage.DE))
    assertEquals("Sonntag B", localizeTemplateDisplayTitle("Sunday B", AppLanguage.DE))
    assertEquals("Ruhetag / Offen", localizeTemplateDisplayTitle("Rest / Open", AppLanguage.DE))
    assertEquals("Freies Training", localizeTemplateDisplayTitle("Custom Session", AppLanguage.DE))
    assertEquals("Offenes Training", localizeTemplateDisplayTitle("Open Session", AppLanguage.DE))
    assertEquals("Montag A • ½ Sätze", localizeTemplateDisplayTitle("Monday A • ½ Sets", AppLanguage.DE))
    assertEquals("Monday A • ½ Sets", localizeTemplateDisplayTitle("Monday A • ½ Sets", AppLanguage.EN))
    assertEquals("Montag A • Quick KB", localizeTemplateDisplayTitle("Monday A • Quick KB", AppLanguage.DE))
    assertEquals("Montag A • Plyo + 5D", localizeTemplateDisplayTitle("Monday A • Plyo + 5D", AppLanguage.DE))
    assertEquals("Montag A • Express", localizeTemplateDisplayTitle("Monday A • Express", AppLanguage.DE))
    assertEquals("Monday A • Express", localizeTemplateDisplayTitle("Monday A • Express", AppLanguage.EN))
    assertEquals("Lower Body Hypertrophy • Express", localizeTemplateDisplayTitle("Lower Body Hypertrophy • Express", AppLanguage.DE))
    assertEquals("Lower Body Hypertrophy • ½ Sätze", localizeTemplateDisplayTitle("Lower Body Hypertrophy • ½ Sets", AppLanguage.DE))

    // Custom titles and stored clean seed remain untouched
    assertEquals("Lower Body Hypertrophy", localizeTemplateDisplayTitle("Lower Body Hypertrophy", AppLanguage.DE))
    assertEquals("Monday A", SeedTemplates.buildCleanSeed().templates["A_1"]?.title)

    // Universal gym/CrossFit codes stay unchanged while general labels translate
    assertEquals("Full", WorkoutTimeMode.FULL.chipLabel(AppLanguage.EN))
    assertEquals("Voll", WorkoutTimeMode.FULL.chipLabel(AppLanguage.DE))
    assertEquals("½ Sätze", WorkoutTimeMode.HALF_SETS.chipLabel(AppLanguage.DE))
    assertEquals("Plyo + 5D", WorkoutTimeMode.PLYO_AND_5D.chipLabel(AppLanguage.DE))
    assertEquals("Quick KB", WorkoutTimeMode.QUICK_KB.chipLabel(AppLanguage.DE))

    assertEquals("EMOM", WodFormat.EMOM.chipLabel(AppLanguage.DE))
    assertEquals("For Time", WodFormat.FOR_TIME.chipLabel(AppLanguage.DE))
    assertEquals("AMRAP", WodFormat.AMRAP.chipLabel(AppLanguage.DE))
    assertEquals("Runden", WodFormat.ROUNDS.chipLabel(AppLanguage.DE))
    assertEquals("Alle / Min", EmomMode.ALL_PER_INTERVAL.chipLabel(AppLanguage.DE))
    assertEquals("Wechselnd A/B/C", EmomMode.ALTERNATING.chipLabel(AppLanguage.DE))
    assertEquals("WOD", BlockKind.WOD.chipLabel(AppLanguage.DE))
    assertEquals("Kraft", BlockKind.STRENGTH.chipLabel(AppLanguage.DE))

    val stateEn = PersistedAppState(
      settings = AppSettings(languageCode = "en"),
      sessions = listOf(
        WorkoutSession(
          id = "s1",
          dateIso = "2026-12-20",
          completedAtEpochMs = 1_000L,
          title = "Lower Body Hypertrophy",
          entries = listOf(LoggedEntry(itemId = "i1", exerciseName = "Back Squat", setsCompleted = 3, repsCompleted = "5", weightKg = "100"))
        )
      )
    )
    val stateDe = stateEn.copy(settings = stateEn.settings.copy(languageCode = "de"))
    val csvEn = SessionStateReducer.exportCsv(stateEn)
    val csvDe = SessionStateReducer.exportCsv(stateDe)
    assertTrue(csvEn.startsWith("date,session_title,"))
    assertEquals(csvEn, csvDe)
  }

  @Test
  fun `live timer notification localizes EN and DE and coordinator resyncs active timer on language change`() {
    val runningFailure = ActiveTimerUiState.Failure(
      snapshot = FailureSetBarSnapshot(
        exerciseName = "Pull-Ups",
        currentSetNumber = 2,
        totalSets = 3,
        isPrepPhase = false,
        isRestPhase = false,
        displaySeconds = 25,
        isRunning = true,
        isCompleted = false,
        isVisible = true
      ),
      isFullScreenOpen = false
    )
    val enModel = buildTimerNotificationModel(runningFailure, AppLanguage.EN)
    val deModel = buildTimerNotificationModel(runningFailure, AppLanguage.DE)
    assertNotNull(enModel)
    assertNotNull(deModel)
    assertEquals("3×Max • Pull-Ups", enModel!!.title)
    assertEquals("3×Max • Pull-Ups", deModel!!.title)
    assertEquals("Set 2/3 to failure • 0:25", enModel.content)
    assertEquals("Satz 2/3 bis Muskelversagen • 0:25", deModel.content)
    assertEquals(listOf("Pause", "Failure -> Rest", "Stop"), enModel.actions.map { it.label })
    assertEquals(listOf("Pause", "Versagen -> Pause", "Stopp"), deModel.actions.map { it.label })

    val pausedFailure = runningFailure.copy(snapshot = runningFailure.snapshot.copy(isRunning = false))
    val dePaused = buildTimerNotificationModel(pausedFailure, AppLanguage.DE)!!
    assertTrue(dePaused.content.startsWith("Pausiert • "))
    assertEquals("Weiter", dePaused.actions.first { it.action == TimerNotificationAction.TOGGLE_PAUSE }.label)

    // Coordinator re-syncs service immediately when language changes mid-timer, but not when idle
    var syncCalls = 0
    WorkoutTimerCoordinator.resetForTest(
      clock = { 1_000L },
      cueSink = { _, _ -> },
      serviceSync = { syncCalls++ },
      jobFactory = { Job() }
    )
    try {
      WorkoutTimerCoordinator.updateLanguage(AppLanguage.DE)
      assertEquals(0, syncCalls) // idle -> no sync needed

      WorkoutTimerCoordinator.startNormalRestBar(null, "Back Squat", 90)
      val callsAfterStart = syncCalls
      WorkoutTimerCoordinator.updateLanguage(AppLanguage.DE) // unchanged -> no extra sync
      assertEquals(callsAfterStart, syncCalls)

      WorkoutTimerCoordinator.updateLanguage(AppLanguage.EN) // changed while active -> immediate sync
      assertEquals(callsAfterStart + 1, syncCalls)
    } finally {
      WorkoutTimerCoordinator.resetForTest()
    }
  }

  @Test
  fun `VaultAndApkSyncController emits EN vs DE sync notices dynamically via languageProvider`() = runBlocking {
    var currentLang = AppLanguage.EN
    val scope = CoroutineScope(coroutineContext + SupervisorJob())
    val notices = mutableListOf<String>()
    val fakeVault = object : VaultSyncBackend {
      override val syncStatus = MutableStateFlow<DriveSyncStatus>(DriveSyncStatus.Unconfigured)
      override val vaultConfig = MutableStateFlow(DriveVaultConfig())
      override fun readCurrentUnsealedKey(): String? = null
      override suspend fun setEncryptionKey(rawKey: String) = Result.success(Unit)
      override suspend fun bindNewDriveVaultFile(uriString: String) = Result.success("vault.wtenc")
      override suspend fun openAndMergeExistingDriveVaultFile(uriString: String) = Result.success("vault.wtenc")
      override suspend fun pullMergeAndPushVault() = Result.success(Unit)
      override fun unlinkDriveVault() = Unit
      override suspend fun importOneShotBackupUri(uriString: String, explicitKey: String?) =
        ImportBackupResult.Failure("nope")
    }
    val fakeApk = object : ApkUpdateBackend {
      override val installedVersionName = "1.0"
      override val repoSlug = ""
      override val isConfigured = false
      override val lastCheckedEpochMs = MutableStateFlow(0L)
      override val status = MutableStateFlow<ApkUpdateStatus>(ApkUpdateStatus.Unconfigured)
      override suspend fun checkForUpdate(force: Boolean) = Result.success(ApkUpdateStatus.Unconfigured)
      override suspend fun downloadAndBuildInstallIntent(context: Context): Result<Intent> =
        Result.failure(IllegalStateException("unused"))
    }
    val controller = VaultAndApkSyncController(
      vault = fakeVault,
      apk = fakeApk,
      scope = scope,
      showNotice = { notices += it },
      languageProvider = { currentLang }
    )
    try {
      controller.triggerDriveVaultSync()
      yield()
      currentLang = AppLanguage.DE
      controller.triggerDriveVaultSync()
      yield()
      assertEquals(
        listOf(
          "Encrypted Google Drive vault synced.",
          "Verschlüsselter Google-Drive-Tresor synchronisiert."
        ),
        notices
      )
    } finally {
      scope.cancel()
    }
  }
}
