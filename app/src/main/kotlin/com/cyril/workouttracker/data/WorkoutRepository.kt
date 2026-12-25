package com.cyril.workouttracker.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.cyril.workouttracker.hr.HeartRateSessionSummary
import com.cyril.workouttracker.i18n.AppLanguage
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val RESUME_SYNC_DEBOUNCE_MS = 30_000L

internal fun shouldSyncVaultOnResume(
  cfg: DriveVaultConfig,
  status: DriveSyncStatus,
  lastAttemptEpochMs: Long,
  nowEpochMs: Long,
  debounceMs: Long = RESUME_SYNC_DEBOUNCE_MS
): Boolean {
  if (!cfg.hasUri || !cfg.hasKey || status is DriveSyncStatus.Syncing) return false
  if (lastAttemptEpochMs > 0L && (nowEpochMs - lastAttemptEpochMs) in 0L until debounceMs) return false
  return status is DriveSyncStatus.Error ||
    cfg.lastSyncedEpochMs <= 0L ||
    (nowEpochMs - cfg.lastSyncedEpochMs) !in 0L until debounceMs
}

internal suspend fun pullMergeAndWriteVault(
  readRemote: suspend () -> ByteArray?,
  decrypt: (ByteArray) -> PersistedAppState,
  mergeAndPersistLocal: suspend (PersistedAppState?) -> PersistedAppState,
  encrypt: (PersistedAppState) -> ByteArray,
  writeRemote: suspend (ByteArray) -> Unit,
  requireNonNullRead: Boolean = false,
  forbidEmptyRemote: Boolean = false,
  swallowReadError: Boolean = false,
  forceWriteRemote: Boolean = false,
  beforeWrite: (suspend () -> Unit)? = null
): PersistedAppState {
  val existingBytes = when {
    requireNonNullRead -> {
      val bytes = readRemote()
        ?: throw IllegalStateException("Google Drive sync file could not be opened for reading.")
      if (forbidEmptyRemote && bytes.isEmpty()) {
        throw IllegalStateException("Google Drive sync file is empty; refusing to overwrite.")
      }
      bytes
    }
    swallowReadError -> runSuspendCatching { readRemote() }.getOrNull()
    else -> readRemote()
  }
  val remoteState = if (existingBytes != null && existingBytes.isNotEmpty()) decrypt(existingBytes) else null
  val toWrite = mergeAndPersistLocal(remoteState)
  if (!forceWriteRemote && remoteState != null && toWrite == remoteState) {
    beforeWrite?.invoke()
    return toWrite
  }
  val encrypted = encrypt(toWrite)
  beforeWrite?.invoke()
  writeRemote(encrypted)
  return toWrite
}

internal fun hydrateLoadedOrSeedState(loaded: PersistedAppState?): PersistedAppState {
  if (loaded != null) {
    return loaded.copy(
      settings = loaded.settings.sanitized(),
      templates = loaded.templates.ifEmpty { SeedTemplates.buildCleanSeed().templates },
      customWorkoutModes = loaded.customWorkoutModes.map { it.sanitized() }
    )
  }
  val seed = SeedTemplates.buildCleanSeed()
  return PersistedAppState(
    seededVersion = SeedTemplates.CURRENT_SEED_VERSION,
    settings = AppSettings(anchorMondayIso = "2026-11-16", updatedAtEpochMs = 0L),
    templates = seed.templates,
    sessions = emptyList(),
    seedBaselines = seed.baselines,
    latestByItem = seed.baselines,
    timerPresets = seed.timerPresets
  )
}

internal fun decryptVaultForKeyChange(
  existingBytes: ByteArray,
  newKey: String,
  prevKey: String?
): PersistedAppState = try {
  VaultCrypto.decryptState(existingBytes, newKey)
} catch (err: VaultDecryptionException) {
  if (prevKey != null && prevKey != newKey) {
    VaultCrypto.decryptState(existingBytes, prevKey)
  } else {
    throw err
  }
}

internal fun persistAtomicallyOrNotify(
  file: File,
  content: String,
  onWriteError: ((String) -> Unit)? = null,
  writer: (File, String) -> Unit = ::writeTextAtomic
): Boolean = runCatching { writer(file, content) }
  .onFailure { err -> onWriteError?.invoke(err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName) }
  .isSuccess

class WorkoutRepository(
  private val appContext: Context,
  private val onDiskWriteError: ((String) -> Unit)? = null
) {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val mutex = Mutex()
  private val syncMutex = Mutex()
  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

  private val stateFile = File(appContext.filesDir, "workout_tracker_state.json")
  private val vaultConfigFile = File(appContext.filesDir, "drive_vault_config.json")
  private val draftStore = ActiveDraftStore(File(appContext.filesDir, "active_workout_drafts.json"))
  private val draftWriteMutex = Mutex()
  private val draftVersion = AtomicLong(0L)
  private val lastSyncAttemptEpochMs = AtomicLong(0L)
  private var draftDebounceJob: Job? = null

  private val _state = MutableStateFlow(loadOrSeedInitialState())
  val state: StateFlow<PersistedAppState> = _state.asStateFlow()

  private val _vaultConfig = MutableStateFlow(loadVaultConfig())
  val vaultConfig: StateFlow<DriveVaultConfig> = _vaultConfig.asStateFlow()

  private val _syncStatus = MutableStateFlow(deriveInitialSyncStatus(_vaultConfig.value))
  val syncStatus: StateFlow<DriveSyncStatus> = _syncStatus.asStateFlow()

  init {
    val cfg = _vaultConfig.value
    if (cfg.hasUri && cfg.hasKey) {
      lastSyncAttemptEpochMs.set(System.currentTimeMillis())
      scope.launch { pullMergeAndPushVault() }
    }
  }

  private fun deriveInitialSyncStatus(cfg: DriveVaultConfig): DriveSyncStatus {
    val unsealedKey = unsealCurrentKey(cfg)
    val hasValidKey = unsealedKey != null
    return when {
      cfg.hasUri && hasValidKey -> if (cfg.lastSyncedEpochMs > 0L) DriveSyncStatus.Synced(cfg.displayName, cfg.lastSyncedEpochMs) else DriveSyncStatus.Syncing(cfg.displayName)
      hasValidKey && !cfg.hasUri -> DriveSyncStatus.KeySetAwaitingFile
      !hasValidKey && cfg.hasUri -> DriveSyncStatus.FileLinkedAwaitingKey(cfg.displayName)
      else -> DriveSyncStatus.Unconfigured
    }
  }

  private fun loadOrSeedInitialState(): PersistedAppState {
    val loaded = if (stateFile.exists()) {
      runCatching { json.decodeFromString<PersistedAppState>(stateFile.readText()) }.getOrNull()
    } else null
    val hydrated = hydrateLoadedOrSeedState(loaded)
    if (loaded == null || hydrated != loaded) persistDisk(hydrated)
    return hydrated
  }

  private fun loadVaultConfig(): DriveVaultConfig {
    if (!vaultConfigFile.exists()) return DriveVaultConfig()
    return runCatching { json.decodeFromString<DriveVaultConfig>(vaultConfigFile.readText()) }.getOrDefault(DriveVaultConfig())
  }

  private fun saveVaultConfig(next: DriveVaultConfig) {
    _vaultConfig.value = next
    persistAtomicallyOrNotify(vaultConfigFile, json.encodeToString(next), onDiskWriteError)
  }

  fun loadActiveWorkoutDrafts(): ActiveWorkoutDraftsSnapshot? = draftStore.load()

  private fun writeOrClearDraftSnapshot(snapshot: ActiveWorkoutDraftsSnapshot?) {
    if (snapshot == null || (snapshot.draftsBySlot.isEmpty() && !snapshot.isCustomMode)) draftStore.clear()
    else draftStore.saveAtomic(snapshot)
  }

  fun scheduleActiveDraftsSave(snapshot: ActiveWorkoutDraftsSnapshot?) {
    val version = draftVersion.incrementAndGet()
    draftDebounceJob?.cancel()
    draftDebounceJob = scope.launch {
      delay(250L)
      draftWriteMutex.withLock {
        if (draftVersion.get() == version) writeOrClearDraftSnapshot(snapshot)
      }
    }
  }

  suspend fun persistOrClearActiveDraftsNow(snapshot: ActiveWorkoutDraftsSnapshot?) {
    draftVersion.incrementAndGet()
    draftDebounceJob?.cancel()
    draftDebounceJob = null
    withContext(Dispatchers.IO) {
      draftWriteMutex.withLock { writeOrClearDraftSnapshot(snapshot) }
    }
  }

  private fun persistDisk(next: PersistedAppState) {
    persistAtomicallyOrNotify(stateFile, json.encodeToString(next), onDiskWriteError)
  }

  fun readCurrentUnsealedKey(): String? = unsealCurrentKey(_vaultConfig.value)

  private fun unsealCurrentKey(cfg: DriveVaultConfig): String? =
    if (cfg.hasKey) KeystoreSecretStore.unsealSecret(cfg.sealedPassphraseBase64, cfg.sealedIvBase64) else null

  private suspend fun syncVaultUriLocked(
    uri: Uri,
    label: String,
    decryptKey: String,
    encryptKey: String = decryptKey,
    decrypt: (ByteArray) -> PersistedAppState = { VaultCrypto.decryptState(it, decryptKey) },
    requireNonNullRead: Boolean = false,
    forbidEmptyRemote: Boolean = false,
    swallowReadError: Boolean = false,
    forceWriteRemote: Boolean = false,
    bindUriOnConfig: Boolean = false,
    updateConfigAfterWrite: ((DriveVaultConfig, Long) -> DriveVaultConfig)? = null
  ) {
    val now = System.currentTimeMillis()
    pullMergeAndWriteVault(
      readRemote = { readVaultBytesBounded(uri) },
      decrypt = decrypt,
      mergeAndPersistLocal = { remoteState ->
        mutex.withLock {
          val current = _state.value
          if (remoteState != null) {
            val merged = SessionStateReducer.mergeStates(current, remoteState)
            if (merged != current) {
              _state.value = merged
              persistDisk(merged)
            }
            merged
          } else {
            current
          }
        }
      },
      encrypt = { VaultCrypto.encryptState(it, encryptKey) },
      writeRemote = { writeRawEncryptedBytes(uri, it) },
      requireNonNullRead = requireNonNullRead,
      forbidEmptyRemote = forbidEmptyRemote,
      swallowReadError = swallowReadError,
      forceWriteRemote = forceWriteRemote,
      beforeWrite = if (bindUriOnConfig) {
        { saveVaultConfig(_vaultConfig.value.copy(uriString = uri.toString(), displayName = label, lastSyncedEpochMs = now)) }
      } else null
    )
    if (bindUriOnConfig) {
      _syncStatus.value = DriveSyncStatus.Synced(label, now)
    } else if (_vaultConfig.value.uriString == uri.toString()) {
      val syncedAt = System.currentTimeMillis()
      val nextCfg = updateConfigAfterWrite?.invoke(_vaultConfig.value, syncedAt)
        ?: _vaultConfig.value.copy(lastSyncedEpochMs = syncedAt)
      saveVaultConfig(nextCfg)
      _syncStatus.value = DriveSyncStatus.Synced(label, syncedAt)
    }
  }

  suspend fun setEncryptionKey(rawKey: String): Result<Unit> = withContext(Dispatchers.IO) {
    val clean = rawKey.trim()
    if (clean.length < 4) {
      return@withContext Result.failure(IllegalArgumentException("Encryption key must be at least 4 characters."))
    }
    runSuspendCatching {
      syncMutex.withLock {
        val cfg = _vaultConfig.value
        if (!cfg.hasUri) {
          val sealed = KeystoreSecretStore.sealSecret(clean)
          saveVaultConfig(cfg.copy(sealedPassphraseBase64 = sealed.ciphertextBase64, sealedIvBase64 = sealed.ivBase64))
          _syncStatus.value = DriveSyncStatus.KeySetAwaitingFile
        } else {
          val prevKey = unsealCurrentKey(cfg)
          val uri = cfg.uriString.toUri()
          val label = cfg.displayName.ifBlank { "workout_tracker.wtenc" }
          val hadPriorSync = cfg.lastSyncedEpochMs > 0L
          _syncStatus.value = DriveSyncStatus.Syncing(label)
          syncVaultUriLocked(
            uri = uri,
            label = label,
            decryptKey = clean,
            encryptKey = clean,
            decrypt = { bytes -> decryptVaultForKeyChange(bytes, newKey = clean, prevKey = prevKey) },
            requireNonNullRead = hadPriorSync,
            forbidEmptyRemote = hadPriorSync,
            swallowReadError = !hadPriorSync,
            forceWriteRemote = true,
            updateConfigAfterWrite = { current, now ->
              val sealed = KeystoreSecretStore.sealSecret(clean)
              current.copy(
                sealedPassphraseBase64 = sealed.ciphertextBase64,
                sealedIvBase64 = sealed.ivBase64,
                lastSyncedEpochMs = now
              )
            }
          )
        }
      }
    }.onFailure { err ->
      val cfg = _vaultConfig.value
      if (cfg.hasUri) {
        _syncStatus.value = DriveSyncStatus.Error(cfg.displayName.ifBlank { "workout_tracker.wtenc" }, err.message ?: "Failed to sync vault")
      }
    }
  }

  suspend fun bindNewDriveVaultFile(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
    takePersistableReadWrite(uri)
    val label = resolveUriDisplayName(uri)
    val nextCfg = _vaultConfig.value.copy(uriString = uri.toString(), displayName = label, lastSyncedEpochMs = 0L)
    saveVaultConfig(nextCfg)
    if (!nextCfg.hasKey) {
      _syncStatus.value = DriveSyncStatus.FileLinkedAwaitingKey(label)
      return@withContext Result.success(label)
    }
    writeEncryptedSnapshotToBoundUri().map { label }
  }

  suspend fun openAndMergeExistingDriveVaultFile(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
    takePersistableReadWrite(uri)
    val label = resolveUriDisplayName(uri)
    val key = unsealCurrentKey(_vaultConfig.value) ?: run {
      saveVaultConfig(_vaultConfig.value.copy(uriString = uri.toString(), displayName = label))
      _syncStatus.value = DriveSyncStatus.FileLinkedAwaitingKey(label)
      return@withContext Result.failure(IllegalStateException("Set your encryption key first so the vault can be decrypted."))
    }

    _syncStatus.value = DriveSyncStatus.Syncing(label)
    runSuspendCatching {
      syncMutex.withLock {
        syncVaultUriLocked(uri = uri, label = label, decryptKey = key, bindUriOnConfig = true)
        label
      }
    }.onFailure { err ->
      _syncStatus.value = DriveSyncStatus.Error(label, err.message ?: "Failed to decrypt Drive vault")
    }
  }

  private suspend fun syncBoundVault(
    requireConfigured: Boolean,
    fallbackError: String
  ): Result<Unit> = withContext(Dispatchers.IO) {
    syncMutex.withLock {
      val cfg = _vaultConfig.value
      if (!cfg.hasUri) {
        return@withContext if (requireConfigured) {
          Result.failure(IllegalStateException("Choose a Google Drive sync file first."))
        } else {
          Result.success(Unit)
        }
      }
      if (!cfg.hasKey) {
        return@withContext if (requireConfigured) {
          Result.failure(IllegalStateException("Set your encryption key first."))
        } else {
          Result.success(Unit)
        }
      }
      val key = unsealCurrentKey(cfg) ?: return@withContext Result.failure(
        IllegalStateException(if (requireConfigured) "Set your encryption key first." else "Encryption key unavailable")
      )
      val uri = cfg.uriString.toUri()
      val label = cfg.displayName.ifBlank { "workout_tracker.wtenc" }
      val hadPriorSync = cfg.lastSyncedEpochMs > 0L
      lastSyncAttemptEpochMs.set(System.currentTimeMillis())
      _syncStatus.value = DriveSyncStatus.Syncing(label)

      runSuspendCatching {
        syncVaultUriLocked(
          uri = uri,
          label = label,
          decryptKey = key,
          requireNonNullRead = true,
          forbidEmptyRemote = hadPriorSync,
          swallowReadError = false
        )
      }.onFailure { err ->
        if (_vaultConfig.value.uriString == uri.toString()) {
          _syncStatus.value = DriveSyncStatus.Error(label, err.message ?: fallbackError)
        }
      }
    }
  }

  suspend fun pullMergeAndPushVault(): Result<Unit> =
    syncBoundVault(requireConfigured = true, fallbackError = "Sync failed")

  suspend fun syncOnResumeIfNeeded(nowEpochMs: Long = System.currentTimeMillis()): Boolean {
    val cfg = _vaultConfig.value
    val prevAttempt = lastSyncAttemptEpochMs.get()
    if (!shouldSyncVaultOnResume(cfg, _syncStatus.value, prevAttempt, nowEpochMs)) return false
    if (!lastSyncAttemptEpochMs.compareAndSet(prevAttempt, nowEpochMs)) return false
    return pullMergeAndPushVault().isSuccess
  }

  fun unlinkDriveVault() {
    val cfg = _vaultConfig.value
    if (cfg.hasUri) {
      runCatching {
        appContext.contentResolver.releasePersistableUriPermission(
          cfg.uriString.toUri(),
          Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
      }
    }
    lastSyncAttemptEpochMs.set(0L)
    val nextCfg = cfg.copy(uriString = "", displayName = "", lastSyncedEpochMs = 0L)
    saveVaultConfig(nextCfg)
    _syncStatus.value = deriveInitialSyncStatus(nextCfg)
  }

  private suspend fun writeEncryptedSnapshotToBoundUri(): Result<Unit> =
    syncBoundVault(requireConfigured = false, fallbackError = "Auto-sync write failed")

  suspend fun importOneShotBackupUri(uri: Uri, explicitKey: String? = null): ImportBackupResult =
    withContext(Dispatchers.IO) {
      val rawBytes = try {
        readVaultBytesBounded(uri)
          ?: return@withContext ImportBackupResult.Failure("Backup file could not be opened for reading.")
      } catch (err: CancellationException) {
        throw err
      } catch (err: Exception) {
        return@withContext ImportBackupResult.Failure(err.message ?: "Failed to read backup file.")
      }
      ensureActive()
      val candidateKey = if (explicitKey != null) explicitKey.trim().takeIf { it.isNotEmpty() } else readCurrentUnsealedKey()
      when (val decoded = SessionStateReducer.decodeBackupBytes(rawBytes, candidateKey)) {
        is BackupDecodeOutcome.NeedsPassphrase -> ImportBackupResult.NeedsPassphrase(
          wrongKey = explicitKey != null && decoded.wrongKey,
          triedBoundKey = explicitKey == null && decoded.wrongKey
        )
        is BackupDecodeOutcome.InvalidBackup -> ImportBackupResult.Failure(decoded.reason)
        is BackupDecodeOutcome.Success -> {
          mutex.withLock {
            ensureActive()
            val merged = SessionStateReducer.mergeStates(_state.value, decoded.state)
            _state.value = merged
            persistDisk(merged)
          }
          if (_vaultConfig.value.hasUri && _vaultConfig.value.hasKey) {
            scope.launch { writeEncryptedSnapshotToBoundUri() }
          }
          ImportBackupResult.Success(
            fileName = resolveUriDisplayName(uri),
            importedSessionsCount = decoded.state.sessions.size,
            populatedTemplatesCount = decoded.state.templates.values.count { it.items.isNotEmpty() }
          )
        }
      }
    }

  private fun readVaultBytesBounded(uri: Uri, maxBytes: Int = MAX_BACKUP_READ_BYTES): ByteArray? =
    readUriBytesBounded(appContext.contentResolver, uri, maxBytes)

  private fun writeRawEncryptedBytes(uri: Uri, encryptedBytes: ByteArray) =
    writeUriBytesTruncated(appContext.contentResolver, uri, encryptedBytes, "Google Drive provider did not open output stream for sync file.")

  private fun takePersistableReadWrite(uri: Uri) {
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    runCatching { appContext.contentResolver.takePersistableUriPermission(uri, flags) }
  }

  private fun resolveUriDisplayName(uri: Uri): String = resolveUriDisplayName(appContext.contentResolver, uri)

  // ---- Domain Mutations (Auto-Trigger Encrypted Drive Write) ----

  private suspend fun <T> mutateStateReturningAndSync(transform: (PersistedAppState) -> Pair<PersistedAppState, T>?): T? {
    val result = mutex.withLock {
      val (nextState, value) = transform(_state.value) ?: return null
      _state.value = nextState
      persistDisk(nextState)
      value
    }
    scope.launch { writeEncryptedSnapshotToBoundUri() }
    return result
  }

  private suspend fun mutateStateAndSync(transform: (PersistedAppState) -> PersistedAppState) {
    mutateStateReturningAndSync { state -> transform(state) to Unit }
  }

  suspend fun commitWorkoutSession(
    date: LocalDate,
    sourceSlotId: String?,
    title: String,
    drafts: List<DraftEntryInput>,
    hrSummary: HeartRateSessionSummary? = null,
    sessionRpe: Int? = null
  ): WorkoutSession? = mutateStateReturningAndSync { current ->
    val now = System.currentTimeMillis()
    SessionStateReducer.commitSession(
      current, "sess_${now}_${UUID.randomUUID().toString().take(6)}", date.toString(), now, sourceSlotId, title, drafts, hrSummary, sessionRpe
    )
  }

  suspend fun deleteSession(sessionId: String) = mutateStateAndSync {
    SessionStateReducer.deleteSession(it, sessionId, System.currentTimeMillis())
  }

  suspend fun updateLoggedSession(
    sessionId: String,
    title: String,
    editedEntries: List<LoggedEntry>,
    sessionRpe: Int? = null
  ): WorkoutSession? = mutateStateReturningAndSync { current ->
    SessionStateReducer.editSession(current, sessionId, title, editedEntries, System.currentTimeMillis(), sessionRpe)
  }

  suspend fun saveTemplate(template: DayTemplate) = mutateStateAndSync { current ->
    val stamped = template.copy(updatedAtEpochMs = System.currentTimeMillis())
    current.copy(templates = current.templates + (stamped.slotId to stamped))
  }

  suspend fun setDateSlotOverride(date: LocalDate, targetSlotId: String) = mutateStateAndSync { current ->
    val cutoffIso = date.minusDays(30).toString()
    val dateIso = date.toString()
    val updatedOverrides = current.dateSlotOverrides.filterKeys { it >= cutoffIso } +
      (dateIso to DateSlotOverride(dateIso, targetSlotId, System.currentTimeMillis()))
    current.copy(dateSlotOverrides = updatedOverrides)
  }

  suspend fun flipWeekParityForToday(today: LocalDate, desiredParity: WeekParity) {
    persistSettingsUpdate { settings ->
      settings.copy(anchorMondayIso = WeekScheduleCalculator.anchorForDesiredParity(today, settings.anchorMondayIso, desiredParity))
    }
  }

  suspend fun saveTimerPreset(preset: TimerPreset) = mutateStateAndSync { current ->
    SessionStateReducer.saveTimerPreset(current, preset, System.currentTimeMillis())
  }

  suspend fun deleteTimerPreset(presetId: String) = mutateStateAndSync { current ->
    SessionStateReducer.deleteTimerPreset(current, presetId, System.currentTimeMillis())
  }

  suspend fun saveCustomWorkoutMode(mode: CustomWorkoutMode) = mutateStateAndSync { current ->
    SessionStateReducer.saveCustomWorkoutMode(current, mode, System.currentTimeMillis())
  }

  suspend fun deleteCustomWorkoutMode(modeId: String) = mutateStateAndSync { current ->
    SessionStateReducer.deleteCustomWorkoutMode(current, modeId, System.currentTimeMillis())
  }

  private suspend fun persistSettingsUpdate(transform: (AppSettings) -> AppSettings) = mutateStateAndSync { current ->
    current.copy(settings = transform(current.settings).copy(updatedAtEpochMs = System.currentTimeMillis()))
  }

  suspend fun updateProgressionSteps(weightStepKg: Double, repStep: Int) {
    val snappedWeight = AppSettings.clampWeightStepKg(weightStepKg)
    val safeReps = AppSettings.clampRepStep(repStep)
    persistSettingsUpdate { it.copy(weightStepKg = snappedWeight, repStep = safeReps) }
  }

  suspend fun updateNormalRestSec(seconds: Int) {
    val safeSec = AppSettings.clampNormalRestSec(seconds)
    persistSettingsUpdate { it.copy(normalRestSec = safeSec) }
  }

  suspend fun updateMaxHrBpm(maxHrBpm: Int) {
    val safeBpm = AppSettings.clampMaxHrBpm(maxHrBpm)
    persistSettingsUpdate { it.copy(maxHrBpm = safeBpm) }
  }

  suspend fun updateLanguage(language: AppLanguage) {
    persistSettingsUpdate { it.copy(languageCode = language.code) }
  }

  suspend fun updateDefaultStrengthProgressionSignal(signal: ProgressionSignal) {
    val safeSignal = AppSettings.clampDefaultStrengthProgressionSignal(signal)
    persistSettingsUpdate { it.copy(defaultStrengthProgressionSignal = safeSignal) }
  }
}
