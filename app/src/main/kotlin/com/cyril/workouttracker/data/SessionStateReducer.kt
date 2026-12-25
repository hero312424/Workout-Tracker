package com.cyril.workouttracker.data

import com.cyril.workouttracker.hr.HeartRateSessionSummary
import javax.crypto.AEADBadTagException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

sealed interface BackupDecodeOutcome {
  data class Success(val state: PersistedAppState) : BackupDecodeOutcome
  data class NeedsPassphrase(val wrongKey: Boolean) : BackupDecodeOutcome
  data class InvalidBackup(val reason: String) : BackupDecodeOutcome
}

sealed interface ImportBackupResult {
  data class Success(
    val fileName: String,
    val importedSessionsCount: Int,
    val populatedTemplatesCount: Int
  ) : ImportBackupResult

  data class NeedsPassphrase(
    val wrongKey: Boolean,
    val triedBoundKey: Boolean = false
  ) : ImportBackupResult

  data class Failure(val message: String) : ImportBackupResult
}

/**
 * Pure reducer functions for committing partial/full sessions, reconciling history edits/deletes,
 * decoding/merging local backups, and exporting portable JSON/CSV backups.
 */
object SessionStateReducer {

  // shortcut: caps delete tombstones at 2_000 newest entries; upgrade if multi-year deletes exceed 2K
  internal const val MAX_TOMBSTONES = 2_000

  private val KNOWN_STATE_KEYS = setOf(
    "seededVersion",
    "settings",
    "templates",
    "dateSlotOverrides",
    "sessions",
    "seedBaselines",
    "latestByItem",
    "timerPresets",
    "customWorkoutModes",
    "deletedSessionIds",
    "deletedPresetIds",
    "deletedCustomModeIds"
  )

  private val prettyJson = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  /**
   * Commits a workout session containing ONLY entries where [DraftEntryInput.isCompleted] is true.
   * Untouched exercises in a partial workout are omitted so their previous weight, notes, and +/=/- signal remain intact.
   * Returns null if zero items were completed.
   */
  fun commitSession(
    current: PersistedAppState,
    sessionId: String,
    dateIso: String,
    completedAtEpochMs: Long,
    sourceSlotId: String?,
    title: String,
    drafts: List<DraftEntryInput>,
    hrSummary: HeartRateSessionSummary? = null,
    sessionRpe: Int? = null
  ): Pair<PersistedAppState, WorkoutSession>? {
    val completedEntries = drafts
      .filter { it.isCompleted && it.exerciseName.isNotBlank() }
      .map { it.toLoggedEntry(dateIso) }

    if (completedEntries.isEmpty()) return null

    val sanitizedHr = hrSummary?.sanitized()
    val session = WorkoutSession(
      id = sessionId,
      dateIso = dateIso,
      completedAtEpochMs = completedAtEpochMs,
      sourceSlotId = sourceSlotId,
      title = title.ifBlank { "Workout" },
      entries = completedEntries,
      avgHrBpm = sanitizedHr?.avgHrBpm,
      peakHrBpm = sanitizedHr?.peakHrBpm,
      hrZoneSec = sanitizedHr?.hrZoneSec ?: emptyList(),
      sessionRpe = WorkoutSession.sanitizeRpe(sessionRpe)
    )

    val updatedSessions = (listOf(session) + current.sessions.filterNot { it.id == sessionId })
      .sortedByDescending { it.completedAtEpochMs }

    val recomputedLatest = recomputeLatestByItem(current.seedBaselines, updatedSessions)

    val deletedAt = current.deletedSessionIds[sessionId]
    val nextTombstones = if (deletedAt != null && completedAtEpochMs > deletedAt) {
      current.deletedSessionIds - sessionId
    } else {
      current.deletedSessionIds
    }

    val nextState = current.copy(
      sessions = updatedSessions,
      latestByItem = recomputedLatest,
      deletedSessionIds = nextTombstones
    )
    return nextState to session
  }

  fun deleteSession(
    current: PersistedAppState,
    sessionId: String,
    nowEpochMs: Long = System.currentTimeMillis()
  ): PersistedAppState {
    val deletedItemTs = current.sessions.firstOrNull { it.id == sessionId }
      ?.let { maxOf(it.completedAtEpochMs, it.updatedAtEpochMs) }
      ?: Long.MIN_VALUE
    val remaining = current.sessions.filterNot { it.id == sessionId }
    val nextTombstones = recordTombstone(current.deletedSessionIds, sessionId, maxOf(nowEpochMs, deletedItemTs))
    return current.copy(
      sessions = remaining,
      latestByItem = recomputeLatestByItem(current.seedBaselines, remaining),
      deletedSessionIds = nextTombstones
    )
  }

  fun saveTimerPreset(
    current: PersistedAppState,
    preset: TimerPreset,
    nowEpochMs: Long = System.currentTimeMillis()
  ): PersistedAppState {
    val stamped = preset.copy(updatedAtEpochMs = nowEpochMs)
    val deletedAt = current.deletedPresetIds[stamped.id]
    val nextTombstones = if (deletedAt != null && stamped.updatedAtEpochMs > deletedAt) {
      current.deletedPresetIds - stamped.id
    } else {
      current.deletedPresetIds
    }
    return current.copy(
      timerPresets = current.timerPresets.filterNot { it.id == stamped.id } + stamped,
      deletedPresetIds = nextTombstones
    )
  }

  fun deleteTimerPreset(
    current: PersistedAppState,
    presetId: String,
    nowEpochMs: Long = System.currentTimeMillis()
  ): PersistedAppState {
    val deletedItemTs = current.timerPresets.firstOrNull { it.id == presetId }?.updatedAtEpochMs ?: Long.MIN_VALUE
    return current.copy(
      timerPresets = current.timerPresets.filterNot { it.id == presetId },
      deletedPresetIds = recordTombstone(current.deletedPresetIds, presetId, maxOf(nowEpochMs, deletedItemTs))
    )
  }

  fun saveCustomWorkoutMode(
    current: PersistedAppState,
    mode: CustomWorkoutMode,
    nowEpochMs: Long = System.currentTimeMillis()
  ): PersistedAppState {
    val stamped = mode.sanitized().copy(updatedAtEpochMs = nowEpochMs)
    val deletedAt = current.deletedCustomModeIds[stamped.id]
    val nextTombstones = if (deletedAt != null && stamped.updatedAtEpochMs > deletedAt) {
      current.deletedCustomModeIds - stamped.id
    } else current.deletedCustomModeIds
    return current.copy(
      customWorkoutModes = current.customWorkoutModes.filterNot { it.id == stamped.id } + stamped,
      deletedCustomModeIds = nextTombstones
    )
  }

  fun deleteCustomWorkoutMode(
    current: PersistedAppState,
    modeId: String,
    nowEpochMs: Long = System.currentTimeMillis()
  ): PersistedAppState {
    val deletedItemTs = current.customWorkoutModes.firstOrNull { it.id == modeId }?.updatedAtEpochMs ?: Long.MIN_VALUE
    return current.copy(
      customWorkoutModes = current.customWorkoutModes.filterNot { it.id == modeId },
      deletedCustomModeIds = recordTombstone(current.deletedCustomModeIds, modeId, maxOf(nowEpochMs, deletedItemTs))
    )
  }

  /**
   * Updates an existing [WorkoutSession] in place, preserving original `id`, `dateIso`, and
   * `completedAtEpochMs` while stamping [updatedAtEpochMs] so `.wtenc` merges propagate the edit.
   * Returns null if the session is missing or if zero valid entries remain.
   */
  fun editSession(
    current: PersistedAppState,
    sessionId: String,
    title: String,
    editedEntries: List<LoggedEntry>,
    updatedAtEpochMs: Long,
    sessionRpe: Int? = null
  ): Pair<PersistedAppState, WorkoutSession>? {
    val existing = current.sessions.firstOrNull { it.id == sessionId } ?: return null
    val cleanedEntries = editedEntries
      .filter { it.exerciseName.isNotBlank() }
      .map { entry ->
        entry.copy(
          exerciseName = entry.exerciseName.trim(),
          setMode = if (entry.kind == BlockKind.STRENGTH) (entry.setMode ?: SetMode.NORMAL) else null,
          repsCompleted = entry.repsCompleted?.trim()?.takeIf { it.isNotEmpty() },
          weightKg = entry.weightKg?.trim()?.takeIf { it.isNotEmpty() },
          difficultyNote = entry.difficultyNote.trim(),
          loggedDateIso = entry.loggedDateIso.ifBlank { existing.dateIso },
          wodConfig = if (entry.kind == BlockKind.WOD) (entry.wodConfig ?: WodConfig()).sanitized() else null,
          wodCompletedRounds = if (entry.kind == BlockKind.WOD) entry.wodCompletedRounds?.takeIf { it > 0 } else null
        )
      }
    if (cleanedEntries.isEmpty()) return null

    val updatedSession = existing.copy(
      title = title.trim().ifBlank { existing.title },
      entries = cleanedEntries,
      updatedAtEpochMs = updatedAtEpochMs,
      sessionRpe = sessionRpe?.let(WorkoutSession::sanitizeRpe) ?: existing.sessionRpe
    )

    val updatedSessions = current.sessions
      .map { if (it.id == sessionId) updatedSession else it }
      .sortedByDescending { it.completedAtEpochMs }

    val recomputedLatest = recomputeLatestByItem(current.seedBaselines, updatedSessions)

    val deletedAt = current.deletedSessionIds[sessionId]
    val nextTombstones = if (deletedAt != null && maxOf(updatedAtEpochMs, existing.completedAtEpochMs) > deletedAt) {
      current.deletedSessionIds - sessionId
    } else {
      current.deletedSessionIds
    }

    val nextState = current.copy(
      sessions = updatedSessions,
      latestByItem = recomputedLatest,
      deletedSessionIds = nextTombstones
    )
    return nextState to updatedSession
  }

  /**
   * Rebuilds `latestByItem` starting from initial seed baselines and overlaying chronologically
   * from oldest session to newest session so deleting/editing a session restores prior values cleanly.
   */
  fun recomputeLatestByItem(
    seedBaselines: Map<String, LoggedEntry>,
    sessions: List<WorkoutSession>
  ): Map<String, LoggedEntry> {
    val result = LinkedHashMap<String, LoggedEntry>(seedBaselines)
    sessions
      .sortedBy { it.completedAtEpochMs }
      .forEach { session ->
        session.entries.forEach { entry ->
          result[entry.itemId] = entry
        }
      }
    return result
  }

  private fun recordTombstone(tombstones: Map<String, Long>, id: String, nowEpochMs: Long): Map<String, Long> {
    if (id.isBlank()) return tombstones
    val ts = maxOf(nowEpochMs, tombstones[id] ?: Long.MIN_VALUE)
    return pruneTombstones(tombstones + (id to ts))
  }

  private fun pruneTombstones(tombstones: Map<String, Long>): Map<String, Long> {
    if (tombstones.size <= MAX_TOMBSTONES) return tombstones
    return tombstones.entries
      .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
      .take(MAX_TOMBSTONES)
      .associate { it.key to it.value }
  }

  private fun <T> reconcileWithTombstones(
    localItems: List<T>,
    remoteItems: List<T>,
    localTombstones: Map<String, Long>,
    remoteTombstones: Map<String, Long>,
    idOf: (T) -> String,
    timestampOf: (T) -> Long
  ): Pair<List<T>, Map<String, Long>> {
    val mergedTombstones = LinkedHashMap<String, Long>(localTombstones)
    remoteTombstones.forEach { (id, remoteTs) ->
      val existing = mergedTombstones[id]
      if (existing == null || remoteTs > existing) mergedTombstones[id] = remoteTs
    }
    val surviving = ArrayList<T>()
    (localItems + remoteItems)
      .groupBy(idOf)
      .forEach { (id, group) ->
        val winner = group.maxBy(timestampOf)
        val deletedAt = mergedTombstones[id]
        if (deletedAt != null && timestampOf(winner) <= deletedAt) return@forEach
        if (deletedAt != null) mergedTombstones.remove(id)
        surviving += winner
      }
    return surviving to pruneTombstones(mergedTombstones)
  }

  /**
   * Merges [local] and [remote] decrypted Drive vault states without data loss:
   * - Unions logged sessions and timer presets by ID, honoring newer timestamps and delete tombstones
   * - Picks newer `updatedAtEpochMs` per template slot and schedule settings
   * - Recomputes `latestByItem` deterministically from merged surviving sessions
   */
  fun mergeStates(local: PersistedAppState, remote: PersistedAppState): PersistedAppState {
    val mergedSeedBaselines = LinkedHashMap<String, LoggedEntry>().apply {
      putAll(local.seedBaselines)
      putAll(remote.seedBaselines)
    }

    val (unsortedSessions, mergedDeletedSessions) = reconcileWithTombstones(
      local.sessions, remote.sessions,
      local.deletedSessionIds, remote.deletedSessionIds,
      idOf = { it.id },
      timestampOf = { maxOf(it.completedAtEpochMs, it.updatedAtEpochMs) }
    )
    val mergedSessions = unsortedSessions.sortedByDescending { it.completedAtEpochMs }

    val mergedTemplates = LinkedHashMap<String, DayTemplate>(local.templates)
    remote.templates.forEach { (slotId, remoteTpl) ->
      val localTpl = mergedTemplates[slotId]
      val remoteWins = when {
        localTpl == null -> true
        remoteTpl.updatedAtEpochMs != localTpl.updatedAtEpochMs ->
          remoteTpl.updatedAtEpochMs > localTpl.updatedAtEpochMs
        localTpl.items.isEmpty() && localTpl.archivedItems.isEmpty() &&
          (remoteTpl.items.isNotEmpty() || remoteTpl.archivedItems.isNotEmpty()) -> true
        localTpl.items.isEmpty() && localTpl.archivedItems.isEmpty() &&
          remoteTpl.items.isEmpty() && remoteTpl.archivedItems.isEmpty() &&
          remote.seededVersion > local.seededVersion -> true
        else -> false
      }
      if (remoteWins) {
        mergedTemplates[slotId] = remoteTpl
      }
    }

    val mergedOverrides = LinkedHashMap<String, DateSlotOverride>(local.dateSlotOverrides)
    remote.dateSlotOverrides.forEach { (dateIso, remoteOvr) ->
      val localOvr = mergedOverrides[dateIso]
      if (localOvr == null || remoteOvr.updatedAtEpochMs > localOvr.updatedAtEpochMs) {
        mergedOverrides[dateIso] = remoteOvr
      }
    }

    val (mergedPresets, mergedDeletedPresets) = reconcileWithTombstones(
      local.timerPresets, remote.timerPresets,
      local.deletedPresetIds, remote.deletedPresetIds,
      idOf = { it.id },
      timestampOf = { it.updatedAtEpochMs }
    )

    val (mergedCustomModes, mergedDeletedCustomModes) = reconcileWithTombstones(
      local.customWorkoutModes, remote.customWorkoutModes,
      local.deletedCustomModeIds, remote.deletedCustomModeIds,
      idOf = { it.id },
      timestampOf = { it.updatedAtEpochMs }
    )

    val winnerSettings = if (remote.settings.updatedAtEpochMs > local.settings.updatedAtEpochMs) {
      remote.settings
    } else {
      local.settings
    }
    val mergedSettings = winnerSettings.sanitized()

    val mergedLatest = recomputeLatestByItem(mergedSeedBaselines, mergedSessions)

    return local.copy(
      seededVersion = maxOf(local.seededVersion, remote.seededVersion),
      settings = mergedSettings,
      templates = mergedTemplates,
      dateSlotOverrides = mergedOverrides,
      sessions = mergedSessions,
      seedBaselines = mergedSeedBaselines,
      latestByItem = mergedLatest,
      timerPresets = mergedPresets,
      customWorkoutModes = mergedCustomModes.map { it.sanitized() },
      deletedSessionIds = mergedDeletedSessions,
      deletedPresetIds = mergedDeletedPresets,
      deletedCustomModeIds = mergedDeletedCustomModes
    )
  }

  fun exportJson(state: PersistedAppState): String = prettyJson.encodeToString(state)

  fun parseImportJson(rawJson: String): PersistedAppState {
    val cleaned = rawJson.removePrefix("\uFEFF").trim()
    require(cleaned.isNotEmpty()) { "Backup file is empty." }
    val element = prettyJson.parseToJsonElement(cleaned)
    val obj = element as? JsonObject
      ?: throw IllegalArgumentException("Backup JSON must be a top-level object.")
    require(obj.keys.any { it in KNOWN_STATE_KEYS }) {
      "File is not a valid Workout Tracker JSON backup."
    }
    val decoded = prettyJson.decodeFromJsonElement<PersistedAppState>(obj)
    return decoded.copy(
      settings = decoded.settings.sanitized(),
      customWorkoutModes = decoded.customWorkoutModes.map { it.sanitized() }
    )
  }

  fun decodeBackupBytes(rawBytes: ByteArray, candidateKey: String?): BackupDecodeOutcome {
    if (rawBytes.isEmpty()) {
      return BackupDecodeOutcome.InvalidBackup("Backup file is empty.")
    }
    if (rawBytes.size > MAX_BACKUP_READ_BYTES) {
      return BackupDecodeOutcome.InvalidBackup("Backup file exceeds maximum supported size.")
    }
    if (VaultCrypto.hasWtv1Magic(rawBytes)) {
      if (rawBytes.size <= VaultCrypto.MIN_VAULT_BYTES) {
        return BackupDecodeOutcome.InvalidBackup("Encrypted backup file is truncated.")
      }
      if (rawBytes[4] != VaultCrypto.FORMAT_VERSION) {
        return BackupDecodeOutcome.InvalidBackup("Unsupported encrypted backup version: ${rawBytes[4]}.")
      }
      val cleanKey = candidateKey?.trim().orEmpty()
      if (cleanKey.isEmpty()) {
        return BackupDecodeOutcome.NeedsPassphrase(wrongKey = false)
      }
      return try {
        BackupDecodeOutcome.Success(VaultCrypto.decryptState(rawBytes, cleanKey))
      } catch (err: VaultDecryptionException) {
        if (err.cause is AEADBadTagException) {
          BackupDecodeOutcome.NeedsPassphrase(wrongKey = true)
        } else {
          BackupDecodeOutcome.InvalidBackup(err.message ?: "Encrypted backup could not be decoded.")
        }
      } catch (_: AEADBadTagException) {
        BackupDecodeOutcome.NeedsPassphrase(wrongKey = true)
      } catch (err: Exception) {
        BackupDecodeOutcome.InvalidBackup(err.message ?: "Encrypted backup could not be decoded.")
      }
    }
    return try {
      BackupDecodeOutcome.Success(parseImportJson(rawBytes.toString(Charsets.UTF_8)))
    } catch (err: Exception) {
      BackupDecodeOutcome.InvalidBackup(
        err.message?.takeIf { it.isNotBlank() } ?: "File is not a valid Workout Tracker backup (.wtenc or .json)."
      )
    }
  }

  fun exportCsv(state: PersistedAppState): String {
    fun esc(value: String?): String {
      val v = value.orEmpty()
      return if (v.contains(',') || v.contains('"') || v.contains('\n') || v.contains('\r')) {
        "\"${v.replace("\"", "\"\"")}\""
      } else v
    }

    val sb = StringBuilder()
    sb.appendLine("date,session_title,slot_id,exercise_name,kind,set_mode,sets,reps,weight_kg,intervals,work_sec,rest_sec,avg_power_w,total_duration_sec,progression_signal,difficulty_note,avg_hr_bpm,peak_hr_bpm,hr_z1_sec,hr_z2_sec,hr_z3_sec,hr_z4_sec,hr_z5_sec,session_rpe")
    state.sessions
      .sortedByDescending { it.completedAtEpochMs }
      .forEach { session ->
        val zones = session.hrZoneSec
        session.entries.forEach { e ->
          sb.appendLine(
            listOf(
              esc(session.dateIso),
              esc(session.title),
              esc(session.sourceSlotId),
              esc(e.exerciseName),
              esc(e.kind.name),
              esc(e.setMode?.name),
              esc((if (e.kind == BlockKind.WOD) (e.wodCompletedRounds ?: e.wodConfig?.rounds) else e.setsCompleted)?.toString()),
              esc(if (e.kind == BlockKind.WOD) e.wodConfig?.compactSummary() else e.repsCompleted),
              esc(e.weightKg),
              esc(e.intervals?.toString()),
              esc(e.workSec?.toString()),
              esc(e.restSec?.toString()),
              esc(e.avgPowerWatts?.toString()),
              esc(e.totalDurationSec?.toString()),
              esc(e.progressionSignal.symbol()),
              esc(e.difficultyNote),
              esc(session.avgHrBpm?.toString()),
              esc(session.peakHrBpm?.toString()),
              esc(zones.getOrNull(0)?.toString()),
              esc(zones.getOrNull(1)?.toString()),
              esc(zones.getOrNull(2)?.toString()),
              esc(zones.getOrNull(3)?.toString()),
              esc(zones.getOrNull(4)?.toString()),
              esc(session.sessionRpe?.toString())
            ).joinToString(",")
          )
        }
      }
    return sb.toString()
  }
}
