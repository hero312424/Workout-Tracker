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
import com.cyril.workouttracker.i18n.AppLanguage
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
  private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
  private val languageProvider: () -> AppLanguage = { AppLanguage.EN }
) {
  constructor(
    application: Application, repository: WorkoutRepository, scope: CoroutineScope,
    showNotice: (String) -> Unit, onVaultStateChanged: () -> Unit = {}, flushActiveDrafts: suspend () -> Unit = {},
    languageProvider: () -> AppLanguage = { AppLanguage.EN }
  ) : this(
    vault = repository.asVaultBackend(), apk = GitHubReleaseUpdater(application.applicationContext).asApkBackend(),
    scope = scope, showNotice = showNotice, onVaultStateChanged = onVaultStateChanged,
    flushActiveDrafts = flushActiveDrafts, languageProvider = languageProvider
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

  private fun l(en: String, de: String): String = languageProvider().pick(en, de)

  fun readStoredEncryptionKey(): String? = vault.readCurrentUnsealedKey()
  fun generateRandomKey(): String = VaultCrypto.generateStrongKey()
  fun notifyEncryptionKeyCopied() = showNotice(l("Encryption key copied to clipboard.", "Schlüssel in die Zwischenablage kopiert."))
  fun dismissUpdateBanner(versionCode: Long) { _dismissedUpdateVersionCode.value = versionCode }

  private fun <T> launchResultMessage(action: suspend () -> Result<T>, onSuccess: (T) -> String, fallbackError: () -> String) {
    scope.launch {
      action()
        .onSuccess { showNotice(onSuccess(it)) }
        .onFailure { if (it is CancellationException) throw it; showNotice(it.message ?: fallbackError()) }
    }
  }

  fun saveEncryptionKey(rawKey: String) = launchResultMessage(
    { vault.setEncryptionKey(rawKey) },
    { l("Encryption key sealed in Android Keystore.", "Schlüssel im Android Keystore gespeichert.") },
    { l("Invalid encryption key.", "Ungültiger Schlüssel.") }
  )

  fun onCreatedDriveVaultUri(uri: Uri) = bindNewDriveVaultUri(uri.toString())
  internal fun bindNewDriveVaultUri(uriString: String) = launchResultMessage(
    { vault.bindNewDriveVaultFile(uriString) },
    { l("Encrypted vault saved to $it", "Verschlüsselter Tresor gespeichert unter $it") },
    { l("Failed to create Drive vault.", "Drive-Tresor konnte nicht erstellt werden.") }
  )

  fun onOpenedExistingDriveVaultUri(uri: Uri) = openExistingDriveVaultUri(uri.toString())
  internal fun openExistingDriveVaultUri(uriString: String) = launchResultMessage(
    { vault.openAndMergeExistingDriveVaultFile(uriString) },
    { onVaultStateChanged(); l("Decrypted & synced with $it!", "Entschlüsselt & synchronisiert mit $it!") },
    { l("Could not decrypt vault (check your encryption key).", "Tresor konnte nicht entschlüsselt werden (Schlüssel prüfen).") }
  )

  fun triggerDriveVaultSync() = launchResultMessage(
    { vault.pullMergeAndPushVault() },
    { onVaultStateChanged(); l("Encrypted Google Drive vault synced.", "Verschlüsselter Google-Drive-Tresor synchronisiert.") },
    { l("Sync failed.", "Synchronisierung fehlgeschlagen.") }
  )

  fun unlinkDriveVault() {
    vault.unlinkDriveVault()
    showNotice(l("Unlinked Google Drive file (local workouts preserved).", "Google-Drive-Datei getrennt (lokale Workouts bleiben erhalten)."))
  }

  fun checkForApkUpdateIfDue() {
    if (isTimerRunning() || apk.status.value is ApkUpdateStatus.Downloading) return
    if (!GitHubReleaseEvaluator.isAutoCheckDue(apk.repoSlug, apk.lastCheckedEpochMs.value, nowEpochMs())) return
    scope.launch { apk.checkForUpdate(force = false) }
  }

  private fun formatApkNotice(status: ApkUpdateStatus): String = when (status) {
    is ApkUpdateStatus.UpdateAvailable -> l("Update ${status.remoteVersionName} available!", "Update ${status.remoteVersionName} verfügbar!")
    is ApkUpdateStatus.UpToDate -> l("App is up to date (${status.installedVersionName}).", "App ist aktuell (${status.installedVersionName}).")
    else -> l("Checked GitHub Releases.", "GitHub-Releases geprüft.")
  }

  fun triggerManualApkUpdateCheck() {
    _dismissedUpdateVersionCode.value = 0L
    launchResultMessage({ apk.checkForUpdate(force = true) }, ::formatApkNotice) { l("Failed to check GitHub Releases.", "GitHub-Releases konnten nicht geprüft werden.") }
  }

  fun launchApkUpdate(context: Context) {
    if (apk.status.value is ApkUpdateStatus.Downloading) return
    scope.launch {
      flushActiveDrafts()
      apk.downloadAndBuildInstallIntent(context)
        .onSuccess { intent -> runCatching { context.startActivity(intent) }.onFailure { showNotice(it.message ?: l("Failed to launch installer.", "Installer konnte nicht gestartet werden.")) } }
        .onFailure { if (it is CancellationException) throw it; showNotice(it.message ?: l("Update download failed — tap Check Now.", "Update-Download fehlgeschlagen — tippe auf Jetzt prüfen.")) }
    }
  }

  fun importBackupFromUri(uri: Uri, explicitKey: String? = null) = importBackupFromUriString(uri.toString(), explicitKey)

  internal fun importBackupFromUriString(uriString: String, explicitKey: String? = null) {
    val cleanUri = uriString.trim()
    if (cleanUri.isEmpty()) {
      dismissBackupImportDialog()
      showNotice(l("Backup file could not be opened for reading.", "Backup-Datei konnte nicht zum Lesen geöffnet werden."))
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
            showNotice(
              l(
                "Imported ${result.fileName} (${result.importedSessionsCount} sessions, ${result.populatedTemplatesCount} workouts).",
                "${result.fileName} importiert (${result.importedSessionsCount} Einheiten, ${result.populatedTemplatesCount} Workouts)."
              )
            )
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
        showNotice(err.message ?: l("Failed to read backup file.", "Backup-Datei konnte nicht gelesen werden."))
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
