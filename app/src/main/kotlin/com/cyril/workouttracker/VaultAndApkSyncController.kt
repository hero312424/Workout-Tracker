package com.cyril.workouttracker

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.cyril.workouttracker.data.ApkUpdateStatus
import com.cyril.workouttracker.data.DriveSyncStatus
import com.cyril.workouttracker.data.DriveVaultConfig
import com.cyril.workouttracker.data.GitHubReleaseEvaluator
import com.cyril.workouttracker.data.GitHubReleaseUpdater
import com.cyril.workouttracker.data.ImportBackupResult
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.WorkoutRepository
import com.cyril.workouttracker.timer.WorkoutTimerCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class BackupImportUiState(
  val pendingUri: String? = null,
  val wrongKey: Boolean = false,
  val triedBoundKey: Boolean = false,
  val isImporting: Boolean = false
)

internal interface VaultSyncBackend {
  val syncStatus: StateFlow<DriveSyncStatus>
  val vaultConfig: StateFlow<DriveVaultConfig>
  fun readCurrentUnsealedKey(): String?
  suspend fun setEncryptionKey(rawKey: String): Result<Unit>
  suspend fun bindNewDriveVaultFile(uriString: String): Result<String>
  suspend fun openAndMergeExistingDriveVaultFile(uriString: String): Result<String>
  suspend fun pullMergeAndPushVault(): Result<Unit>
  fun unlinkDriveVault()
  suspend fun importOneShotBackupUri(uriString: String, explicitKey: String?): ImportBackupResult
}

internal interface ApkUpdateBackend {
  val installedVersionName: String
  val repoSlug: String
  val isConfigured: Boolean
  val lastCheckedEpochMs: StateFlow<Long>
  val status: StateFlow<ApkUpdateStatus>
  suspend fun checkForUpdate(force: Boolean): Result<ApkUpdateStatus>
  suspend fun downloadAndBuildInstallIntent(context: Context): Result<Intent>
}

class VaultAndApkSyncController internal constructor(
  private val vault: VaultSyncBackend,
  private val apk: ApkUpdateBackend,
  private val scope: CoroutineScope,
  private val showNotice: (String) -> Unit,
  private val onVaultStateChanged: () -> Unit = {},
  private val flushActiveDrafts: suspend () -> Unit = {},
  private val isTimerRunning: () -> Boolean = { WorkoutTimerCoordinator.hasAnyRunningTimer },
  private val nowEpochMs: () -> Long = { System.currentTimeMillis() }
) {
  constructor(
    application: Application, repository: WorkoutRepository, scope: CoroutineScope,
    showNotice: (String) -> Unit, onVaultStateChanged: () -> Unit = {}, flushActiveDrafts: suspend () -> Unit = {}
  ) : this(
    vault = repository.asVaultBackend(), apk = GitHubReleaseUpdater(application.applicationContext).asApkBackend(),
    scope = scope, showNotice = showNotice, onVaultStateChanged = onVaultStateChanged, flushActiveDrafts = flushActiveDrafts
  )

  val syncStatus: StateFlow<DriveSyncStatus> = vault.syncStatus
  val vaultConfig: StateFlow<DriveVaultConfig> = vault.vaultConfig
  val installedVersionName: String get() = apk.installedVersionName
  val apkUpdateRepoSlug: String get() = apk.repoSlug
  val isApkUpdateConfigured: Boolean get() = apk.isConfigured
  val apkUpdateStatus: StateFlow<ApkUpdateStatus> = apk.status

  private val _dismissedUpdateVersionCode = MutableStateFlow(0L)
  val dismissedUpdateVersionCode: StateFlow<Long> = _dismissedUpdateVersionCode.asStateFlow()

  private val _backupImportState = MutableStateFlow(BackupImportUiState())
  val backupImportState: StateFlow<BackupImportUiState> = _backupImportState.asStateFlow()
  private var backupImportJob: Job? = null

  fun readStoredEncryptionKey(): String? = vault.readCurrentUnsealedKey()
  fun generateRandomKey(): String = VaultCrypto.generateStrongKey()
  fun notifyEncryptionKeyCopied() = showNotice("Encryption key copied to clipboard.")
  fun dismissUpdateBanner(versionCode: Long) { _dismissedUpdateVersionCode.value = versionCode }

  private fun <T> launchResultMessage(action: suspend () -> Result<T>, onSuccess: (T) -> String, fallbackError: String) {
    scope.launch { action().onSuccess { showNotice(onSuccess(it)) }.onFailure { showNotice(it.message ?: fallbackError) } }
  }

  fun saveEncryptionKey(rawKey: String) =
    launchResultMessage({ vault.setEncryptionKey(rawKey) }, { "Encryption key sealed in Android Keystore." }, "Invalid encryption key.")

  fun onCreatedDriveVaultUri(uri: Uri) = bindNewDriveVaultUri(uri.toString())
  internal fun bindNewDriveVaultUri(uriString: String) =
    launchResultMessage({ vault.bindNewDriveVaultFile(uriString) }, { "Encrypted vault saved to $it" }, "Failed to create Drive vault.")

  fun onOpenedExistingDriveVaultUri(uri: Uri) = openExistingDriveVaultUri(uri.toString())
  internal fun openExistingDriveVaultUri(uriString: String) = launchResultMessage(
    { vault.openAndMergeExistingDriveVaultFile(uriString) },
    { onVaultStateChanged(); "Decrypted & synced with $it!" },
    "Could not decrypt vault (check your encryption key)."
  )

  fun triggerDriveVaultSync() = launchResultMessage(
    { vault.pullMergeAndPushVault() },
    { onVaultStateChanged(); "Encrypted Google Drive vault synced." },
    "Sync failed."
  )

  fun unlinkDriveVault() {
    vault.unlinkDriveVault()
    showNotice("Unlinked Google Drive file (local workouts preserved).")
  }

  fun checkForApkUpdateIfDue() {
    if (isTimerRunning() || apk.status.value is ApkUpdateStatus.Downloading) return
    if (!GitHubReleaseEvaluator.isAutoCheckDue(apk.repoSlug, apk.lastCheckedEpochMs.value, nowEpochMs())) return
    scope.launch { apk.checkForUpdate(force = false) }
  }

  private fun formatApkNotice(status: ApkUpdateStatus): String = when (status) {
    is ApkUpdateStatus.UpdateAvailable -> "Update ${status.remoteVersionName} available!"
    is ApkUpdateStatus.UpToDate -> "App is up to date (${status.installedVersionName})."
    else -> "Checked GitHub Releases."
  }

  fun triggerManualApkUpdateCheck() {
    _dismissedUpdateVersionCode.value = 0L
    launchResultMessage({ apk.checkForUpdate(force = true) }, ::formatApkNotice, "Failed to check GitHub Releases.")
  }

  fun launchApkUpdate(context: Context) {
    if (apk.status.value is ApkUpdateStatus.Downloading) return
    scope.launch {
      flushActiveDrafts()
      apk.downloadAndBuildInstallIntent(context)
        .onSuccess { intent -> runCatching { context.startActivity(intent) }.onFailure { showNotice(it.message ?: "Failed to launch installer.") } }
        .onFailure { showNotice(it.message ?: "Update download failed — tap Check Now.") }
    }
  }

  fun importBackupFromUri(uri: Uri, explicitKey: String? = null) = importBackupFromUriString(uri.toString(), explicitKey)

  internal fun importBackupFromUriString(uriString: String, explicitKey: String? = null) {
    val cleanUri = uriString.trim()
    if (cleanUri.isEmpty()) {
      dismissBackupImportDialog()
      showNotice("Backup file could not be opened for reading.")
      return
    }
    backupImportJob?.cancel()
    _backupImportState.value = if (explicitKey == null) BackupImportUiState(isImporting = true) else _backupImportState.value.copy(isImporting = true)
    backupImportJob = scope.launch {
      try {
        when (val result = vault.importOneShotBackupUri(cleanUri, explicitKey)) {
          is ImportBackupResult.Success -> {
            _backupImportState.value = BackupImportUiState()
            onVaultStateChanged()
            showNotice("Imported ${result.fileName} (${result.importedSessionsCount} sessions, ${result.populatedTemplatesCount} workouts).")
          }
          is ImportBackupResult.NeedsPassphrase ->
            _backupImportState.value = BackupImportUiState(cleanUri, result.wrongKey, result.triedBoundKey, isImporting = false)
          is ImportBackupResult.Failure -> {
            _backupImportState.value = BackupImportUiState()
            showNotice(result.message)
          }
        }
      } catch (err: CancellationException) {
        throw err
      } catch (err: Exception) {
        _backupImportState.value = BackupImportUiState()
        showNotice(err.message ?: "Failed to read backup file.")
      } finally {
        if (backupImportJob === coroutineContext[Job]) _backupImportState.value = _backupImportState.value.copy(isImporting = false)
      }
    }
  }

  fun submitBackupImportPassphrase(passphrase: String) {
    val uriString = _backupImportState.value.pendingUri ?: return
    importBackupFromUriString(uriString, explicitKey = passphrase)
  }

  fun dismissBackupImportDialog() {
    backupImportJob?.cancel()
    backupImportJob = null
    _backupImportState.value = BackupImportUiState()
  }
}

private fun WorkoutRepository.asVaultBackend() = object : VaultSyncBackend {
  override val syncStatus get() = this@asVaultBackend.syncStatus
  override val vaultConfig get() = this@asVaultBackend.vaultConfig
  override fun readCurrentUnsealedKey() = this@asVaultBackend.readCurrentUnsealedKey()
  override suspend fun setEncryptionKey(rawKey: String) = this@asVaultBackend.setEncryptionKey(rawKey)
  override suspend fun bindNewDriveVaultFile(uriString: String) = this@asVaultBackend.bindNewDriveVaultFile(uriString.toUri())
  override suspend fun openAndMergeExistingDriveVaultFile(uriString: String) = this@asVaultBackend.openAndMergeExistingDriveVaultFile(uriString.toUri())
  override suspend fun pullMergeAndPushVault() = this@asVaultBackend.pullMergeAndPushVault()
  override fun unlinkDriveVault() = this@asVaultBackend.unlinkDriveVault()
  override suspend fun importOneShotBackupUri(uriString: String, explicitKey: String?) = this@asVaultBackend.importOneShotBackupUri(uriString.toUri(), explicitKey)
}

private fun GitHubReleaseUpdater.asApkBackend() = object : ApkUpdateBackend {
  override val installedVersionName get() = this@asApkBackend.installedVersionName
  override val repoSlug get() = this@asApkBackend.repoSlug
  override val isConfigured get() = this@asApkBackend.isConfigured
  override val lastCheckedEpochMs get() = this@asApkBackend.lastCheckedEpochMs
  override val status get() = this@asApkBackend.status
  override suspend fun checkForUpdate(force: Boolean) = this@asApkBackend.checkForUpdate(force)
  override suspend fun downloadAndBuildInstallIntent(context: Context) = this@asApkBackend.downloadAndBuildInstallIntent(context)
}
