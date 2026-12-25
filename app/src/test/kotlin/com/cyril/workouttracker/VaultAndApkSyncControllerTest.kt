package com.cyril.workouttracker

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import com.cyril.workouttracker.data.ApkUpdateStatus
import com.cyril.workouttracker.data.DriveSyncStatus
import com.cyril.workouttracker.data.DriveVaultConfig
import com.cyril.workouttracker.data.GitHubReleaseEvaluator
import com.cyril.workouttracker.data.ImportBackupResult
import com.cyril.workouttracker.data.persistAtomicallyOrNotify
import com.cyril.workouttracker.data.runSuspendCatching
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe

class VaultAndApkSyncControllerTest {

  private class FakeVaultBackend : VaultSyncBackend {
    override val syncStatus = MutableStateFlow<DriveSyncStatus>(DriveSyncStatus.Unconfigured)
    override val vaultConfig = MutableStateFlow(DriveVaultConfig())
    var storedKey: String? = null
    var setKeyResult: Result<Unit> = Result.success(Unit)
    var bindResult: Result<String> = Result.success("workout_tracker.wtenc")
    var openResult: Result<String> = Result.success("workout_tracker.wtenc")
    var syncResult: Result<Unit> = Result.success(Unit)
    var importHandler: suspend (String, String?) -> ImportBackupResult = { _, _ ->
      ImportBackupResult.Failure("Unexpected import call")
    }
    var importCalls = 0

    override fun readCurrentUnsealedKey(): String? = storedKey
    override suspend fun setEncryptionKey(rawKey: String): Result<Unit> = setKeyResult
    override suspend fun bindNewDriveVaultFile(uriString: String): Result<String> = bindResult
    override suspend fun openAndMergeExistingDriveVaultFile(uriString: String): Result<String> = openResult
    override suspend fun pullMergeAndPushVault(): Result<Unit> = syncResult
    override fun unlinkDriveVault() {
      vaultConfig.value = vaultConfig.value.copy(uriString = "", displayName = "", lastSyncedEpochMs = 0L)
      syncStatus.value = DriveSyncStatus.Unconfigured
    }

    override suspend fun importOneShotBackupUri(uriString: String, explicitKey: String?): ImportBackupResult {
      importCalls++
      return importHandler(uriString, explicitKey)
    }
  }

  private class FakeApkBackend : ApkUpdateBackend {
    override var installedVersionName: String = "1.2"
    override var repoSlug: String = "cyril/workout-tracker"
    override val isConfigured: Boolean get() = GitHubReleaseEvaluator.isValidRepoSlug(repoSlug)
    override val lastCheckedEpochMs = MutableStateFlow(0L)
    override val status = MutableStateFlow<ApkUpdateStatus>(ApkUpdateStatus.Unconfigured)
    val checkCalls = mutableListOf<Boolean>()
    var nextCheckResult: Result<ApkUpdateStatus> = Result.success(
      ApkUpdateStatus.UpToDate("1.2", 1_000L)
    )

    override suspend fun checkForUpdate(force: Boolean): Result<ApkUpdateStatus> {
      checkCalls += force
      nextCheckResult.onSuccess { status.value = it }
      return nextCheckResult
    }

    var downloadIntentHandler: suspend (Context) -> Result<Intent> = {
      Result.failure(IllegalStateException("Download failed"))
    }

    override suspend fun downloadAndBuildInstallIntent(context: Context): Result<Intent> =
      downloadIntentHandler(context)
  }

  private class RecordingContext : ContextWrapper(null) {
    var onStartActivity: ((Intent?) -> Unit)? = null
    override fun startActivity(intent: Intent?) {
      onStartActivity?.invoke(intent)
    }
  }

  private inline fun <reified T> allocateStub(): T {
    val f = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    return (f.get(null) as Unsafe).allocateInstance(T::class.java) as T
  }

  private fun runControllerTest(
    timerRunning: () -> Boolean = { false },
    clock: () -> Long = { 10_000_000L },
    flushActiveDrafts: suspend () -> Unit = {},
    block: suspend (
      controller: VaultAndApkSyncController,
      vault: FakeVaultBackend,
      apk: FakeApkBackend,
      notices: MutableList<String>,
      evictions: () -> Int
    ) -> Unit
  ) = runBlocking {
    val scope = CoroutineScope(coroutineContext + SupervisorJob())
    val vault = FakeVaultBackend()
    val apk = FakeApkBackend()
    val notices = mutableListOf<String>()
    var evictionCount = 0
    val controller = VaultAndApkSyncController(
      vault = vault,
      apk = apk,
      scope = scope,
      showNotice = { notices += it },
      onVaultStateChanged = { evictionCount++ },
      flushActiveDrafts = flushActiveDrafts,
      isTimerRunning = timerRunning,
      nowEpochMs = clock
    )
    try {
      block(controller, vault, apk, notices) { evictionCount }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `apk auto-check respects timer 6h interval and silent errors while manual check resets banner and reports notices`() {
    var timerActive = true
    var nowMs = 1_000_000L
    runControllerTest(timerRunning = { timerActive }, clock = { nowMs }) { controller, _, apk, notices, _ ->
      apk.lastCheckedEpochMs.value = 1_000_000L

      // Timer running -> auto-check skipped even if 6h interval elapsed
      nowMs = 1_000_000L + 7L * 60L * 60_000L
      controller.checkForApkUpdateIfDue()
      yield()
      assertTrue(apk.checkCalls.isEmpty())

      // Timer idle, 6h interval NOT elapsed -> auto-check skipped
      timerActive = false
      nowMs = 1_000_000L + 5L * 60L * 60_000L
      controller.checkForApkUpdateIfDue()
      yield()
      assertTrue(apk.checkCalls.isEmpty())

      // Timer idle, 6h interval elapsed -> background check runs silently even on failure
      nowMs = 1_000_000L + 6L * 60L * 60_000L
      apk.nextCheckResult = Result.failure(IllegalStateException("Offline"))
      controller.checkForApkUpdateIfDue()
      yield()
      assertEquals(listOf(false), apk.checkCalls)
      assertTrue(notices.isEmpty())

      // Manual check clears dismissed banner and surfaces UpdateAvailable, UpToDate, and error notices
      controller.dismissUpdateBanner(200L)
      assertEquals(200L, controller.dismissedUpdateVersionCode.value)
      apk.nextCheckResult = Result.success(
        ApkUpdateStatus.UpdateAvailable("1.2", "2026.12.20-1230", 200L, "workout-tracker.apk", "a".repeat(64))
      )
      controller.triggerManualApkUpdateCheck()
      yield()
      assertEquals(0L, controller.dismissedUpdateVersionCode.value)
      assertEquals(listOf(false, true), apk.checkCalls)
      assertEquals("Update 2026.12.20-1230 available!", notices.last())

      apk.nextCheckResult = Result.success(ApkUpdateStatus.UpToDate("1.2", nowMs))
      controller.triggerManualApkUpdateCheck()
      yield()
      assertEquals("App is up to date (1.2).", notices.last())

      apk.nextCheckResult = Result.failure(IllegalStateException("GitHub offline"))
      controller.triggerManualApkUpdateCheck()
      yield()
      assertEquals("GitHub offline", notices.last())
    }
  }

  @Test
  fun `one-shot backup import handles passphrase retry success eviction and adversarial blank or failing URIs`() {
    runControllerTest { controller, vault, _, notices, evictions ->
      // Blank / whitespace URI fails safely without calling backend
      for (badUri in listOf("", "   ", "\t\n")) {
        controller.importBackupFromUriString(badUri)
        assertEquals(0, vault.importCalls)
        assertEquals(BackupImportUiState(), controller.backupImportState.value)
        assertEquals("Backup file could not be opened for reading.", notices.last())
      }

      // Missing/corrupt URI returning Failure surfaces notice cleanly
      vault.importHandler = { _, _ -> ImportBackupResult.Failure("Invalid backup archive.") }
      controller.importBackupFromUriString("content://drive/missing/1")
      yield()
      assertEquals(BackupImportUiState(), controller.backupImportState.value)
      assertEquals("Invalid backup archive.", notices.last())
      assertEquals(0, evictions())

      // Unexpected exception from backend is caught safely without crashing
      vault.importHandler = { _, _ -> throw IllegalStateException("Provider crashed") }
      controller.importBackupFromUriString("content://drive/broken/2")
      yield()
      assertEquals(BackupImportUiState(), controller.backupImportState.value)
      assertEquals("Provider crashed", notices.last())

      // Encrypted backup -> NeedsPassphrase -> wrong key retry -> right key succeeds & evicts previews
      vault.importHandler = { _, key ->
        when (key) {
          null -> ImportBackupResult.NeedsPassphrase(wrongKey = false, triedBoundKey = true)
          "correct-pass" -> ImportBackupResult.Success("friend.wtenc", importedSessionsCount = 3, populatedTemplatesCount = 6)
          else -> ImportBackupResult.NeedsPassphrase(wrongKey = true, triedBoundKey = false)
        }
      }
      controller.importBackupFromUriString("content://drive/friend/3")
      yield()
      assertEquals(
        BackupImportUiState("content://drive/friend/3", wrongKey = false, triedBoundKey = true, isImporting = false),
        controller.backupImportState.value
      )

      controller.submitBackupImportPassphrase("wrong-pass")
      yield()
      assertEquals(
        BackupImportUiState("content://drive/friend/3", wrongKey = true, triedBoundKey = false, isImporting = false),
        controller.backupImportState.value
      )

      controller.submitBackupImportPassphrase("correct-pass")
      yield()
      assertEquals(BackupImportUiState(), controller.backupImportState.value)
      assertEquals(1, evictions())
      assertEquals("Imported friend.wtenc (3 sessions, 6 workouts).", notices.last())

      // Dismissing pending dialog clears state and makes submit a no-op
      controller.importBackupFromUriString("content://drive/friend/4")
      yield()
      assertEquals("content://drive/friend/4", controller.backupImportState.value.pendingUri)
      val callsBeforeDismiss = vault.importCalls
      controller.dismissBackupImportDialog()
      assertNull(controller.backupImportState.value.pendingUri)
      controller.submitBackupImportPassphrase("correct-pass")
      yield()
      assertEquals(callsBeforeDismiss, vault.importCalls)
    }
  }

  @Test
  fun `vault key save sync and unlink emit notices and trigger draft eviction only on successful merge`() {
    runControllerTest { controller, vault, _, notices, evictions ->
      vault.vaultConfig.value = DriveVaultConfig(uriString = "content://drive/vault/1", displayName = "gym.wtenc")
      vault.setKeyResult = Result.failure(IllegalArgumentException("Encryption key must be at least 4 characters."))
      controller.saveEncryptionKey("123")
      yield()
      assertEquals("Encryption key must be at least 4 characters.", notices.last())

      vault.syncResult = Result.failure(IllegalStateException("Network unavailable"))
      controller.triggerDriveVaultSync()
      yield()
      assertEquals(0, evictions())
      assertEquals("Network unavailable", notices.last())

      vault.syncResult = Result.success(Unit)
      controller.triggerDriveVaultSync()
      yield()
      assertEquals(1, evictions())
      assertEquals("Encrypted Google Drive vault synced.", notices.last())

      vault.openResult = Result.success("gym.wtenc")
      controller.openExistingDriveVaultUri("content://drive/vault/2")
      yield()
      assertEquals(2, evictions())
      assertEquals("Decrypted & synced with gym.wtenc!", notices.last())

      controller.unlinkDriveVault()
      assertFalse(controller.vaultConfig.value.hasUri)
      assertEquals(DriveSyncStatus.Unconfigured, controller.syncStatus.value)
      assertEquals("Unlinked Google Drive file (local workouts preserved).", notices.last())
    }
  }

  @Test
  fun `launchApkUpdate flushes drafts before downloading install intent and handles bindNewDriveVaultUri`() {
    val events = mutableListOf<String>()
    runControllerTest(flushActiveDrafts = { events += "flush" }) { controller, vault, apk, notices, _ ->
      val context = allocateStub<RecordingContext>()
      val stagedIntent = allocateStub<Intent>()
      var launchedIntent: Intent? = null
      context.onStartActivity = { intent ->
        events += "startActivity"
        launchedIntent = intent
      }
      apk.downloadIntentHandler = {
        events += "downloadAndBuildIntent"
        Result.success(stagedIntent)
      }

      controller.launchApkUpdate(context)
      yield()
      assertEquals(listOf("flush", "downloadAndBuildIntent", "startActivity"), events)
      assertSame(stagedIntent, launchedIntent)

      // Duplicate launch ignored while Downloading
      events.clear()
      apk.status.value = ApkUpdateStatus.Downloading("2026.12.20-1230", 40)
      controller.launchApkUpdate(context)
      yield()
      assertTrue(events.isEmpty())
      apk.status.value = ApkUpdateStatus.Unconfigured

      // Failed startActivity and failed download both surface clean notices after flushing
      events.clear()
      context.onStartActivity = { throw IllegalStateException("No installer") }
      controller.launchApkUpdate(context)
      yield()
      assertEquals(listOf("flush", "downloadAndBuildIntent"), events)
      assertEquals("No installer", notices.last())

      events.clear()
      apk.downloadIntentHandler = {
        events += "downloadAndBuildIntent"
        Result.failure(IllegalStateException("SHA-256 mismatch"))
      }
      controller.launchApkUpdate(context)
      yield()
      assertEquals(listOf("flush", "downloadAndBuildIntent"), events)
      assertEquals("SHA-256 mismatch", notices.last())

      // bindNewDriveVaultUri reports saved vault name on success and error on failure
      vault.bindResult = Result.success("fresh.wtenc")
      controller.bindNewDriveVaultUri("content://drive/vault/new")
      yield()
      assertEquals("Encrypted vault saved to fresh.wtenc", notices.last())

      vault.bindResult = Result.failure(IllegalStateException("Permission denied"))
      controller.bindNewDriveVaultUri("content://drive/vault/denied")
      yield()
      assertEquals("Permission denied", notices.last())
    }
  }

  @Test
  fun `runSuspendCatching and APK actions surface real errors but rethrow CancellationException without bogus notices`() {
    assertEquals(42, runSuspendCatching { 42 }.getOrNull())
    assertTrue(runSuspendCatching<Int> { throw IOException("HTTP 503") }.exceptionOrNull() is IOException)
    assertThrows<CancellationException> {
      runSuspendCatching { throw CancellationException("Scope cancelled") }
    }

    runControllerTest { controller, _, apk, notices, _ ->
      // State 1: Real failure posts notice
      apk.nextCheckResult = Result.failure(IOException("GitHub returned HTTP 503."))
      controller.triggerManualApkUpdateCheck()
      yield()
      assertEquals(listOf("GitHub returned HTTP 503."), notices)

      // State 2: CancellationException is rethrown to scope and never flashes an error notice
      notices.clear()
      apk.nextCheckResult = Result.failure(CancellationException("Scope cancelled"))
      controller.triggerManualApkUpdateCheck()
      yield()
      assertTrue(notices.isEmpty())
    }
  }

  @Test
  fun `persistAtomicallyOrNotify writes cleanly on healthy storage and surfaces IOException message on full disk`() {
    val tmp = kotlin.io.path.createTempDirectory("wt_disk_test").toFile()
    try {
      val errors = mutableListOf<String>()
      val stateFile = File(tmp, "workout_tracker_state.json")
      assertTrue(persistAtomicallyOrNotify(stateFile, """{"ok":true}""", errors::add))
      assertEquals("""{"ok":true}""", stateFile.readText())
      assertTrue(errors.isEmpty())

      assertFalse(
        persistAtomicallyOrNotify(stateFile, """{"ok":false}""", errors::add) { _, _ ->
          throw IOException("No space left on device")
        }
      )
      assertEquals(listOf("No space left on device"), errors)
      assertEquals("""{"ok":true}""", stateFile.readText())
    } finally {
      tmp.deleteRecursively()
    }
  }
}
