package com.cyril.workouttracker

import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.DateSlotOverride
import com.cyril.workouttracker.data.DriveSyncStatus
import com.cyril.workouttracker.data.DriveVaultConfig
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.RESUME_SYNC_DEBOUNCE_MS
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.TimerPreset
import com.cyril.workouttracker.data.TimerStageConfig
import com.cyril.workouttracker.data.TimerStageType
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.VaultDecryptionException
import com.cyril.workouttracker.data.hydrateLoadedOrSeedState
import com.cyril.workouttracker.data.pullMergeAndWriteVault
import com.cyril.workouttracker.data.shouldSyncVaultOnResume
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultTombstoneAndPullMergeTest {

  private fun preset(id: String, name: String, updatedAt: Long) = TimerPreset(
    id = id,
    name = name,
    prepCountdownSec = 10,
    stages = listOf(TimerStageConfig("${id}_st", "Work", TimerStageType.EMOM, rounds = 10, intervalSec = 60)),
    updatedAtEpochMs = updatedAt
  )

  @Test
  fun `mergeStates propagates session and preset delete tombstones and lets strictly newer edits win`() {
    val seed = buildFixtureSeed()
    val base = seedState(seed).copy(timerPresets = listOf(preset("p1", "EMOM 10", 1_500L)))
    val squat = seed.templates.getValue("A_1").items.first { it.exerciseName == "Back Squat" }
    val dl = seed.templates.getValue("B_3").items.first { it.exerciseName == "Snatch Grip DL" }

    val (withS1, _) = SessionStateReducer.commitSession(
      base, "s1", "2026-11-16", 1_000L, "A_1", "Lower A",
      listOf(strengthDraft(squat.id, squat.exerciseName, SetMode.DENSE, "5", "3", "110", ProgressionSignal.PLUS))
    )!!
    val (withS1Edited, _) = SessionStateReducer.editSession(
      withS1, "s1", "Lower A", withS1.sessions.single().entries, updatedAtEpochMs = 1_500L
    )!!

    val deviceA = SessionStateReducer.deleteTimerPreset(
      SessionStateReducer.deleteSession(withS1Edited, "s1", nowEpochMs = 2_000L),
      "p1",
      nowEpochMs = 2_000L
    )
    val (deviceBWithS2, _) = SessionStateReducer.commitSession(
      withS1Edited, "s2", "2026-11-18", 2_100L, "B_3", "Hinge B",
      listOf(strengthDraft(dl.id, dl.exerciseName, SetMode.DENSE, "5", "1", "150", ProgressionSignal.EQUAL))
    )!!
    val deviceB = SessionStateReducer.saveTimerPreset(deviceBWithS2, preset("p2", "Tabata", 0L), nowEpochMs = 2_100L)

    for (merged in listOf(SessionStateReducer.mergeStates(deviceA, deviceB), SessionStateReducer.mergeStates(deviceB, deviceA))) {
      assertEquals(listOf("s2"), merged.sessions.map { it.id })
      assertEquals(2_000L, merged.deletedSessionIds["s1"])
      assertEquals("104", merged.latestByItem.getValue(squat.id).weightKg)
      assertEquals("150", merged.latestByItem.getValue(dl.id).weightKg)
      assertEquals(listOf("p2"), merged.timerPresets.map { it.id })
      assertEquals(2_000L, merged.deletedPresetIds["p1"])
    }

    // Equal timestamp (2_000 == 2_000) still honors delete; strictly newer edit (2_500 > 2_000) wins and drops tombstone
    val (equalEditB, _) = SessionStateReducer.editSession(
      withS1Edited, "s1", "Same-ms edit", withS1Edited.sessions.single().entries, updatedAtEpochMs = 2_000L
    )!!
    assertTrue(SessionStateReducer.mergeStates(deviceA, equalEditB).sessions.none { it.id == "s1" })

    val (newerEditB, _) = SessionStateReducer.editSession(
      withS1Edited, "s1", "Newer Edit",
      listOf(withS1Edited.sessions.single().entries.single().copy(weightKg = "112.5")),
      updatedAtEpochMs = 2_500L
    )!!
    val newerPresetB = SessionStateReducer.saveTimerPreset(newerEditB, preset("p1", "EMOM 12", 0L), nowEpochMs = 2_500L)
    for (merged in listOf(SessionStateReducer.mergeStates(deviceA, newerPresetB), SessionStateReducer.mergeStates(newerPresetB, deviceA))) {
      assertEquals("Newer Edit", merged.sessions.single { it.id == "s1" }.title)
      assertEquals("112.5", merged.latestByItem.getValue(squat.id).weightKg)
      assertNull(merged.deletedSessionIds["s1"])
      assertEquals("EMOM 12", merged.timerPresets.single { it.id == "p1" }.name)
      assertNull(merged.deletedPresetIds["p1"])
    }

    // Clock-skew delete: Phone B saved s_skew/p_skew at +10s ahead; Phone A deletes at an earlier wall clock
    val (withSkew, _) = SessionStateReducer.commitSession(
      base.copy(timerPresets = listOf(preset("p_skew", "Skew Preset", 1_700_000_015_000L))),
      "s_skew", "2026-11-20", 1_700_000_015_000L, "A_1", "Lower A",
      listOf(strengthDraft(squat.id, squat.exerciseName, SetMode.DENSE, "5", "3", "115"))
    )!!
    val deletedSkew = SessionStateReducer.deleteTimerPreset(
      SessionStateReducer.deleteSession(withSkew, "s_skew", nowEpochMs = 1_700_000_005_000L),
      "p_skew",
      nowEpochMs = 1_700_000_005_000L
    )
    assertEquals(1_700_000_015_000L, deletedSkew.deletedSessionIds["s_skew"])
    assertEquals(1_700_000_015_000L, deletedSkew.deletedPresetIds["p_skew"])
    val mergedSkew = SessionStateReducer.mergeStates(deletedSkew, withSkew)
    assertTrue(mergedSkew.sessions.none { it.id == "s_skew" })
    assertTrue(mergedSkew.timerPresets.none { it.id == "p_skew" })
  }

  @Test
  fun `re-saving clears tombstones only when newer, blank IDs are ignored, and pruning caps at 2000 newest`() {
    val base = seedState()
    val afterBlank = SessionStateReducer.deleteTimerPreset(SessionStateReducer.deleteSession(base, "   ", 1_000L), "", 1_000L)
    assertTrue(afterBlank.deletedSessionIds.isEmpty() && afterBlank.deletedPresetIds.isEmpty())

    val deleted = SessionStateReducer.deleteTimerPreset(
      SessionStateReducer.deleteSession(base, "s_re", 5_000L), "p_re", 5_000L
    )
    // Older re-save keeps tombstone; newer re-save clears it
    val (olderResave, _) = SessionStateReducer.commitSession(
      deleted, "s_re", "2026-11-16", 4_000L, "A_1", "Old",
      listOf(strengthDraft("a1_back_squat", "Back Squat", SetMode.DENSE, "5", "3", "105"))
    )!!
    assertEquals(5_000L, olderResave.deletedSessionIds["s_re"])
    val (newerResave, _) = SessionStateReducer.commitSession(
      deleted, "s_re", "2026-11-16", 6_000L, "A_1", "New",
      listOf(strengthDraft("a1_back_squat", "Back Squat", SetMode.DENSE, "5", "3", "105"))
    )!!
    assertNull(newerResave.deletedSessionIds["s_re"])

    val olderPreset = SessionStateReducer.saveTimerPreset(deleted, preset("p_re", "Old", 0L), nowEpochMs = 4_000L)
    assertEquals(5_000L, olderPreset.deletedPresetIds["p_re"])
    val newerPreset = SessionStateReducer.saveTimerPreset(deleted, preset("p_re", "New", 0L), nowEpochMs = 6_000L)
    assertNull(newerPreset.deletedPresetIds["p_re"])

    // Pruning caps > 2_000 tombstones to newest 2_000 deterministically across merge orders
    val localT = (1..1_500).associate { "s_$it" to (it * 10L) }
    val remoteT = (1_001..2_500).associate { "s_$it" to (it * 10L) }
    val pLocal = (1..2_200).associate { "p_$it" to (it * 5L) }
    val pRemote = mapOf("p_1" to 999_999L, "p_2201" to 1_000_000L)

    val mergedAB = SessionStateReducer.mergeStates(
      PersistedAppState(deletedSessionIds = localT, deletedPresetIds = pLocal),
      PersistedAppState(deletedSessionIds = remoteT, deletedPresetIds = pRemote)
    )
    val mergedBA = SessionStateReducer.mergeStates(
      PersistedAppState(deletedSessionIds = remoteT, deletedPresetIds = pRemote),
      PersistedAppState(deletedSessionIds = localT, deletedPresetIds = pLocal)
    )
    assertEquals(SessionStateReducer.MAX_TOMBSTONES, mergedAB.deletedSessionIds.size)
    assertEquals(SessionStateReducer.MAX_TOMBSTONES, mergedAB.deletedPresetIds.size)
    assertEquals(mergedAB.deletedSessionIds, mergedBA.deletedSessionIds)
    assertEquals(mergedAB.deletedPresetIds, mergedBA.deletedPresetIds)
    assertFalse("s_500" in mergedAB.deletedSessionIds)
    assertTrue("s_501" in mergedAB.deletedSessionIds && "s_2500" in mergedAB.deletedSessionIds)
    assertEquals(999_999L, mergedAB.deletedPresetIds["p_1"])
    assertEquals(1_000_000L, mergedAB.deletedPresetIds["p_2201"])
  }

  @Test
  fun `WTV1 roundtrip preserves tombstones with sessions presets and hrZoneSec and decodes legacy JSON`() {
    val legacyJson = """{"seededVersion":2,"sessions":[{"id":"s_old","dateIso":"2026-11-16","completedAtEpochMs":1000,"title":"Lower A","entries":[]}]}"""
    val legacyDecoded = SessionStateReducer.parseImportJson(legacyJson)
    assertTrue(legacyDecoded.deletedSessionIds.isEmpty() && legacyDecoded.deletedPresetIds.isEmpty())
    val mergedLegacy = SessionStateReducer.mergeStates(
      legacyDecoded,
      PersistedAppState(deletedSessionIds = mapOf("s_old" to 2_000L))
    )
    assertTrue(mergedLegacy.sessions.isEmpty())
    assertEquals(2_000L, mergedLegacy.deletedSessionIds["s_old"])

    val hrSession = session(
      "s_hr", "2026-11-20", 3_000L, "A_1", "Lower A",
      listOf(strengthEntry("a1_back_squat", "Back Squat", SetMode.DENSE, 5, "3", "108", ProgressionSignal.PLUS, "2026-11-20"))
    ).copy(avgHrBpm = 148, peakHrBpm = 176, hrZoneSec = listOf(120, 480, 600, 300, 60))
    val richState = PersistedAppState(
      seededVersion = 2,
      sessions = listOf(hrSession),
      timerPresets = listOf(preset("p_live", "EMOM 15", 4_000L)),
      deletedSessionIds = mapOf("s_gone" to 2_500L),
      deletedPresetIds = mapOf("p_gone" to 2_600L)
    )
    val encrypted = VaultCrypto.encryptState(richState, "tombstone-vault-key!")
    val decrypted = VaultCrypto.decryptState(encrypted, "tombstone-vault-key!")
    assertEquals(richState.deletedSessionIds, decrypted.deletedSessionIds)
    assertEquals(richState.deletedPresetIds, decrypted.deletedPresetIds)
    assertEquals(listOf(120, 480, 600, 300, 60), decrypted.sessions.single().hrZoneSec)
    assertEquals("p_live", decrypted.timerPresets.single().id)
  }

  @Test
  fun `pullMergeAndWriteVault aborts without overwriting on offline read, wrong key, forbidden empty remote, or cancellation`() {
    val key = "sync-passphrase-2026!"
    val s1 = session("s1", "2026-11-16", 1_000L, "A_1", "Lower A", listOf(strengthEntry("a1_back_squat", "Back Squat", weight = "105", date = "2026-11-16")))
    val s2 = session("s2", "2026-11-18", 2_000L, "B_1", "Lower B", listOf(strengthEntry("b1_atg_split_squat", "ATG Split Squat", weight = "52.5", date = "2026-11-18")))
    val localState = PersistedAppState(sessions = listOf(s1, s2))
    val remoteBytes = VaultCrypto.encryptState(PersistedAppState(deletedSessionIds = mapOf("s1" to 1_500L)), key)
    var localPersistCount = 0
    var remoteWriteCount = 0

    assertThrows<IOException> {
      runBlocking {
        pullMergeAndWriteVault(
          readRemote = { throw IOException("Drive offline") },
          decrypt = { VaultCrypto.decryptState(it, key) },
          mergeAndPersistLocal = { localPersistCount++; localState },
          encrypt = { VaultCrypto.encryptState(it, key) },
          writeRemote = { remoteWriteCount++ },
          requireNonNullRead = true,
          forbidEmptyRemote = true
        )
      }
    }
    assertThrows<VaultDecryptionException> {
      runBlocking {
        pullMergeAndWriteVault(
          readRemote = { remoteBytes },
          decrypt = { VaultCrypto.decryptState(it, "wrong-key-9999!") },
          mergeAndPersistLocal = { localPersistCount++; localState },
          encrypt = { VaultCrypto.encryptState(it, "wrong-key-9999!") },
          writeRemote = { remoteWriteCount++ },
          requireNonNullRead = true,
          forbidEmptyRemote = true
        )
      }
    }
    assertThrows<IllegalStateException> {
      runBlocking {
        pullMergeAndWriteVault(
          readRemote = { ByteArray(0) },
          decrypt = { VaultCrypto.decryptState(it, key) },
          mergeAndPersistLocal = { localState },
          encrypt = { VaultCrypto.encryptState(it, key) },
          writeRemote = { remoteWriteCount++ },
          requireNonNullRead = true,
          forbidEmptyRemote = true
        )
      }
    }
    assertThrows<CancellationException> {
      runBlocking {
        pullMergeAndWriteVault(
          readRemote = { throw CancellationException("cancelled") },
          decrypt = { VaultCrypto.decryptState(it, key) },
          mergeAndPersistLocal = { localState },
          encrypt = { VaultCrypto.encryptState(it, key) },
          writeRemote = { remoteWriteCount++ },
          swallowReadError = true
        )
      }
    }
    assertEquals(0, localPersistCount)
    assertEquals(0, remoteWriteCount)
  }

  @Test
  fun `pullMergeAndWriteVault writes brand-new empty vault, merges remote changes, skips unchanged uploads, and supports forceWriteRemote`() {
    runBlocking {
      val key = "sync-passphrase-2026!"
      val s1 = session("s1", "2026-11-16", 1_000L, "A_1", "Lower A", listOf(strengthEntry("a1_back_squat", "Back Squat", weight = "105", date = "2026-11-16")))
      val s2 = session("s2", "2026-11-18", 2_000L, "B_1", "Lower B", listOf(strengthEntry("b1_atg_split_squat", "ATG Split Squat", weight = "52.5", date = "2026-11-18")))
      val s3 = session("s3", "2026-11-19", 2_200L, "A_3", "Hinge A", listOf(strengthEntry("a3_rdl_stretch", "RDL", weight = "115", date = "2026-11-19")))

      var localState = PersistedAppState(sessions = listOf(s1, s2))
      var newFileBytes = ByteArray(0)
      pullMergeAndWriteVault(
        readRemote = { newFileBytes }, decrypt = { VaultCrypto.decryptState(it, key) },
        mergeAndPersistLocal = { localState }, encrypt = { VaultCrypto.encryptState(it, key) },
        writeRemote = { newFileBytes = it }, requireNonNullRead = true, forbidEmptyRemote = false
      )
      assertEquals(listOf("s1", "s2"), VaultCrypto.decryptState(newFileBytes, key).sessions.map { it.id })

      var remoteBytes = VaultCrypto.encryptState(PersistedAppState(sessions = listOf(s3), deletedSessionIds = mapOf("s1" to 1_500L)), key)
      var localPersistCount = 0
      var encryptCount = 0
      var remoteWriteCount = 0
      var beforeWriteCount = 0
      val mergePersist: suspend (PersistedAppState?) -> PersistedAppState = { remote ->
        val next = if (remote != null) SessionStateReducer.mergeStates(localState, remote) else localState
        if (next != localState) { localState = next; localPersistCount++ }
        next
      }

      pullMergeAndWriteVault(
        readRemote = { remoteBytes }, decrypt = { VaultCrypto.decryptState(it, key) },
        mergeAndPersistLocal = mergePersist, encrypt = { encryptCount++; VaultCrypto.encryptState(it, key) },
        writeRemote = { remoteWriteCount++; remoteBytes = it }, requireNonNullRead = true, forbidEmptyRemote = true
      )
      assertEquals(1, localPersistCount); assertEquals(1, encryptCount); assertEquals(1, remoteWriteCount)
      assertEquals(listOf("s3", "s2"), localState.sessions.map { it.id })
      assertEquals(1_500L, localState.deletedSessionIds["s1"])
      assertEquals(listOf("s3", "s2"), VaultCrypto.decryptState(remoteBytes, key).sessions.map { it.id })

      // Identical remote skips disk persist and PBKDF2 re-encrypt/upload, while still running beforeWrite
      pullMergeAndWriteVault(
        readRemote = { remoteBytes }, decrypt = { VaultCrypto.decryptState(it, key) },
        mergeAndPersistLocal = mergePersist, encrypt = { encryptCount++; VaultCrypto.encryptState(it, key) },
        writeRemote = { remoteWriteCount++; remoteBytes = it }, requireNonNullRead = true, forbidEmptyRemote = true,
        beforeWrite = { beforeWriteCount++ }
      )
      assertEquals(1, localPersistCount); assertEquals(1, encryptCount); assertEquals(1, remoteWriteCount); assertEquals(1, beforeWriteCount)

      // forceWriteRemote = true (key rotation) re-encrypts and writes even when state matches remote
      pullMergeAndWriteVault(
        readRemote = { remoteBytes }, decrypt = { VaultCrypto.decryptState(it, key) },
        mergeAndPersistLocal = mergePersist, encrypt = { encryptCount++; VaultCrypto.encryptState(it, "rotated-key-2026!") },
        writeRemote = { remoteWriteCount++; remoteBytes = it }, requireNonNullRead = true, forbidEmptyRemote = true,
        forceWriteRemote = true
      )
      assertEquals(2, encryptCount); assertEquals(2, remoteWriteCount)
      assertEquals(listOf("s3", "s2"), VaultCrypto.decryptState(remoteBytes, "rotated-key-2026!").sessions.map { it.id })
    }
  }

  @Test
  fun `shouldSyncVaultOnResume enforces config, active syncing guard, 30s debounce, and error retry`() {
    val unconfigured = DriveVaultConfig()
    val configured = DriveVaultConfig("content://drive/1", "vault.wtenc", "cipher", "iv", lastSyncedEpochMs = 100_000L)
    val synced = DriveSyncStatus.Synced("vault.wtenc", 100_000L)
    val syncing = DriveSyncStatus.Syncing("vault.wtenc")
    val error = DriveSyncStatus.Error("vault.wtenc", "Offline")

    assertFalse(shouldSyncVaultOnResume(unconfigured, DriveSyncStatus.Unconfigured, 0L, 200_000L))
    assertFalse(shouldSyncVaultOnResume(configured, syncing, 0L, 200_000L))
    assertFalse(shouldSyncVaultOnResume(configured, synced, 100_000L, 100_000L + RESUME_SYNC_DEBOUNCE_MS - 1L))
    assertTrue(shouldSyncVaultOnResume(configured, synced, 100_000L, 100_000L + RESUME_SYNC_DEBOUNCE_MS))
    assertFalse(shouldSyncVaultOnResume(configured, error, 120_000L, 120_000L + 10_000L))
    assertTrue(shouldSyncVaultOnResume(configured, error, 120_000L, 120_000L + RESUME_SYNC_DEBOUNCE_MS))
    assertTrue(shouldSyncVaultOnResume(configured.copy(lastSyncedEpochMs = 0L), DriveSyncStatus.Unconfigured, 0L, 100_000L))
    // Backwards clock skew still allows stale recovery instead of locking out sync
    assertTrue(shouldSyncVaultOnResume(configured, synced, 100_000L, 50_000L))
  }

  @Test
  fun `hydrateLoadedOrSeedState preserves presets settings overrides and tombstones when templates and sessions are empty`() {
    val fresh = hydrateLoadedOrSeedState(null)
    assertEquals(14, fresh.templates.size)
    assertEquals(4, fresh.timerPresets.size)

    val customPreset = preset("p_custom", "My Tabata", 4_000L)
    val baseline = strengthEntry("a1_squat", "Back Squat", weight = "100", date = "2026-11-01")
    val emptyTemplatesAndSessions = PersistedAppState(
      seededVersion = 2,
      settings = AppSettings(anchorMondayIso = "2026-11-23", weightStepKg = 99.0, normalRestSec = 150, updatedAtEpochMs = 5_000L),
      templates = emptyMap(),
      dateSlotOverrides = mapOf("2026-11-25" to DateSlotOverride("2026-11-25", "B_1", 6_000L)),
      sessions = emptyList(),
      seedBaselines = mapOf(baseline.itemId to baseline),
      latestByItem = mapOf(baseline.itemId to baseline),
      timerPresets = listOf(customPreset),
      deletedSessionIds = mapOf("s_deleted" to 7_000L),
      deletedPresetIds = mapOf("p_deleted" to 8_000L)
    )

    val hydrated = hydrateLoadedOrSeedState(emptyTemplatesAndSessions)
    assertEquals(14, hydrated.templates.size)
    assertEquals(AppSettings.MAX_WEIGHT_STEP_KG, hydrated.settings.weightStepKg, 0.001)
    assertEquals(150, hydrated.settings.normalRestSec)
    assertEquals(listOf(customPreset), hydrated.timerPresets)
    assertEquals(emptyTemplatesAndSessions.seedBaselines, hydrated.seedBaselines)
    assertEquals(emptyTemplatesAndSessions.dateSlotOverrides, hydrated.dateSlotOverrides)
    assertEquals(mapOf("s_deleted" to 7_000L), hydrated.deletedSessionIds)
    assertEquals(mapOf("p_deleted" to 8_000L), hydrated.deletedPresetIds)

    val populated = seedState()
    assertEquals(populated.templates, hydrateLoadedOrSeedState(populated).templates)
  }

  @Test
  fun `wtenc round-trip preserves round splits and legacy json decodes with empty lists`() {
    val entry = com.cyril.workouttracker.data.LoggedEntry("w1", "Fran", kind = com.cyril.workouttracker.data.BlockKind.WOD, roundSplitsSec = listOf(72, 78), roundAvgHrBpm = listOf(152, 161))
    val state = PersistedAppState(sessions = listOf(com.cyril.workouttracker.data.WorkoutSession("s1", "2026-11-20", 1L, title = "T", entries = listOf(entry))))
    val back = VaultCrypto.decryptState(VaultCrypto.encryptState(state, "splits-vault-key!"), "splits-vault-key!").sessions.single().entries.single()
    assertEquals(listOf(72, 78), back.roundSplitsSec)
    assertEquals(listOf(152, 161), back.roundAvgHrBpm)
    val legacy = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
      .decodeFromString<com.cyril.workouttracker.data.LoggedEntry>("""{"itemId":"w1","exerciseName":"Fran","unknownFutureField":1}""")
    assertEquals(emptyList<Int>(), legacy.roundSplitsSec)
    assertEquals(emptyList<Int>(), legacy.roundAvgHrBpm)
  }
}
