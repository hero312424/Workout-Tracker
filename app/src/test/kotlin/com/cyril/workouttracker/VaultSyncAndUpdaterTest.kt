package com.cyril.workouttracker

import com.cyril.workouttracker.data.ActiveDraftStore
import com.cyril.workouttracker.data.ActiveWorkoutDraftsSnapshot
import com.cyril.workouttracker.data.ApkUpdateStatus
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.BackupDecodeOutcome
import com.cyril.workouttracker.data.GitHubReleaseCache
import com.cyril.workouttracker.data.GitHubReleaseCacheStore
import com.cyril.workouttracker.data.GitHubReleaseEvaluator
import com.cyril.workouttracker.data.GitHubReleaseManifest
import com.cyril.workouttracker.data.MAX_BACKUP_READ_BYTES
import com.cyril.workouttracker.data.PersistedAppState
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SeedTemplates
import com.cyril.workouttracker.data.SessionStateReducer
import com.cyril.workouttracker.data.SetMode
import com.cyril.workouttracker.data.VaultCrypto
import com.cyril.workouttracker.data.VaultDecryptionException
import com.cyril.workouttracker.data.WeekParity
import com.cyril.workouttracker.data.WorkoutSession
import com.cyril.workouttracker.data.WorkoutTimeMode
import com.cyril.workouttracker.data.decryptVaultForKeyChange
import com.cyril.workouttracker.data.readStreamBounded
import java.io.File
import javax.crypto.AEADBadTagException
import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultSyncAndUpdaterTest {

  @Test
  fun `vault crypto encrypts with AES-256-GCM using distinct salts and rejects wrong keys or tampered bytes`() {
    val state = seedState()
    val keyA = "my-custom-gym-secret-2026!"
    val keyB = VaultCrypto.generateStrongKey()

    val enc1 = VaultCrypto.encryptState(state, keyA)
    val enc2 = VaultCrypto.encryptState(state, keyA)
    assertFalse(enc1.contentEquals(enc2))

    val decryptedA = VaultCrypto.decryptState(enc1, keyA)
    assertEquals(state.templates.size, decryptedA.templates.size)
    assertEquals(state.latestByItem["a1_back_squat"]?.weightKg, decryptedA.latestByItem["a1_back_squat"]?.weightKg)

    val encB = VaultCrypto.encryptState(state, keyB)
    assertEquals("143", VaultCrypto.decryptState(encB, keyB).latestByItem["b3_snatch_grip_dl"]?.weightKg)

    assertThrows<VaultDecryptionException> { VaultCrypto.decryptState(enc1, "wrong-passphrase") }

    val tampered = enc1.copyOf()
    tampered[tampered.lastIndex - 3] = (tampered[tampered.lastIndex - 3].toInt() xor 0x01).toByte()
    assertThrows<VaultDecryptionException> { VaultCrypto.decryptState(tampered, keyA) }
  }

  @Test
  fun `drive vault state merge preserves offline sessions from both devices and honors newer template edits`() {
    val seed = buildFixtureSeed()
    val base = seedState(seed)
    val backSquat = seed.templates.getValue("A_1").items.first { it.exerciseName == "Back Squat" }
    val splitSquat = seed.templates.getValue("B_1").items.first { it.exerciseName == "ATG Split Squat" }

    val (phoneAState, _) = SessionStateReducer.commitSession(
      base, "sess_phone_a", "2026-11-16", 1_000L, "A_1", "Monday A",
      listOf(strengthDraft(backSquat.id, backSquat.exerciseName, SetMode.DENSE, "5", "", "108", ProgressionSignal.PLUS))
    )!!
    val editedMonB = seed.templates.getValue("B_1").copy(title = "Monday B (Heavy)", updatedAtEpochMs = 5_000L)
    val (driveRemoteState, _) = SessionStateReducer.commitSession(
      base.copy(templates = base.templates + ("B_1" to editedMonB)), "sess_phone_b", "2026-11-23", 2_000L, "B_1", "Monday B",
      listOf(strengthDraft(splitSquat.id, splitSquat.exerciseName, SetMode.DENSE, "5", "", "52.5", ProgressionSignal.EQUAL))
    )!!

    val merged = SessionStateReducer.mergeStates(phoneAState, driveRemoteState)
    assertEquals(2, merged.sessions.size)
    assertEquals("Monday B (Heavy)", merged.templates.getValue("B_1").title)
    assertEquals("108", merged.latestByItem.getValue(backSquat.id).weightKg)
    assertEquals("52.5", merged.latestByItem.getValue(splitSquat.id).weightKg)
  }

  @Test
  fun `merging existing populated wtenc vault into fresh clean install preserves unedited 0-timestamp workout templates baselines and Quick KB swaps while honoring newer deliberate clears`() {
    val cleanSeed = SeedTemplates.buildCleanSeed()
    val cleanInstallState = seedState(cleanSeed, SeedTemplates.CURRENT_SEED_VERSION)
    val populatedVaultState = seedState(buildFixtureSeed(), 2)

    for (merged in listOf(
      SessionStateReducer.mergeStates(cleanInstallState, populatedVaultState),
      SessionStateReducer.mergeStates(populatedVaultState, cleanInstallState)
    )) {
      assertEquals("Lower A", merged.templates.getValue("A_1").title)
      assertEquals("Goblet Squat", merged.templates.getValue("A_1").items.first { it.exerciseName == "Back Squat" }.kbSwapName)
      assertEquals("104", merged.latestByItem.getValue("a1_back_squat").weightKg)
      assertEquals("Rest / Open", merged.templates.getValue("A_6").title)
      assertTrue(merged.templates.getValue("B_3").items.isNotEmpty())
    }

    val clearedMonA = cleanSeed.templates.getValue("A_1").copy(title = "Cleared Monday", items = emptyList(), updatedAtEpochMs = 5_000L)
    val afterIntentionalClear = SessionStateReducer.mergeStates(
      populatedVaultState,
      cleanInstallState.copy(templates = cleanInstallState.templates + ("A_1" to clearedMonA))
    )
    assertEquals("Cleared Monday", afterIntentionalClear.templates.getValue("A_1").title)
    assertTrue(afterIntentionalClear.templates.getValue("A_1").items.isEmpty())
    assertTrue(afterIntentionalClear.templates.getValue("B_3").items.isNotEmpty())
  }

  @Test
  fun `active draft store persists multi-slot drafts atomically and excludes drafts from encrypted wtenc vault`() {
    withTempDir("wt_draft_roundtrip") { tempDir ->
      val draftsFile = File(tempDir, "active_workout_drafts.json")
      val store = ActiveDraftStore(draftsFile)
      assertNull(store.load())

      val snapshot = ActiveWorkoutDraftsSnapshot(
        draftsBySlot = mapOf(
          "2026-11-27|A_1|HALF_SETS" to listOf(strengthDraft("a1_back_squat", "Back Squat", SetMode.DENSE, "5", "(10, 2)", "107.5", ProgressionSignal.PLUS, note = "Bar high")),
          "CUSTOM_ACTIVE" to listOf(intervalDraft("custom_erg_1", "Assault Bike", "8", "20", "10", "245", "4.0", ProgressionSignal.EQUAL, "Steady cadence"))
        ),
        isCustomMode = true,
        customWorkoutTitle = "Hotel Pump",
        selectedWeek = WeekParity.B,
        selectedDayOfWeek = 3,
        selectedTimeMode = WorkoutTimeMode.HALF_SETS,
        savedAtEpochMs = 1_764_200_000_000L
      )

      store.saveAtomic(snapshot)
      assertTrue(draftsFile.exists())
      assertFalse(File(tempDir, "active_workout_drafts.json.tmp").exists())

      val restored = ActiveDraftStore(draftsFile).load()!!
      assertEquals(snapshot, restored)
      assertEquals("107.5", restored.draftsBySlot.getValue("2026-11-27|A_1|HALF_SETS").single().weightText)
      assertEquals("245", restored.draftsBySlot.getValue("CUSTOM_ACTIVE").single().avgPowerText)

      val state = seedState()
      val exportedJson = SessionStateReducer.exportJson(state)
      val exportedObj = Json.parseToJsonElement(exportedJson) as JsonObject
      assertFalse("draftsBySlot" in exportedObj.keys)
      assertFalse("customWorkoutTitle" in exportedObj.keys)
      assertEquals(state, SessionStateReducer.parseImportJson(exportedJson))

      val decrypted = VaultCrypto.decryptState(VaultCrypto.encryptState(state, "test-vault-pass"), "test-vault-pass")
      assertTrue(decrypted.sessions.isEmpty())
    }
  }

  @Test
  fun `active draft store updates remaining slots on partial save and deletes sidecar when final draft clears`() {
    withTempDir("wt_draft_clear") { tempDir ->
      val draftsFile = File(tempDir, "active_workout_drafts.json")
      val store = ActiveDraftStore(draftsFile)
      val initial = ActiveWorkoutDraftsSnapshot(
        draftsBySlot = mapOf(
          "2026-11-27|A_1|FULL" to listOf(strengthDraft("a1_cossack", "Cossack Squat", sets = "2", reps = "10", weight = "44")),
          "CUSTOM_ACTIVE" to listOf(strengthDraft("custom_pull", "Pull-Up", sets = "3", reps = "12"))
        ),
        isCustomMode = true,
        customWorkoutTitle = "Extra Pulling",
        selectedWeek = WeekParity.A,
        selectedDayOfWeek = 1,
        selectedTimeMode = WorkoutTimeMode.FULL,
        savedAtEpochMs = 100L
      )
      store.saveAtomic(initial)
      store.saveAtomic(initial.copy(draftsBySlot = initial.draftsBySlot - "2026-11-27|A_1|FULL"))

      val reloaded = ActiveDraftStore(draftsFile).load()!!
      assertEquals(setOf("CUSTOM_ACTIVE"), reloaded.draftsBySlot.keys)
      assertEquals("Extra Pulling", reloaded.customWorkoutTitle)

      store.clear()
      assertFalse(draftsFile.exists())
      assertNull(ActiveDraftStore(draftsFile).load())
    }
  }

  @Test
  fun `mergeStates honors updatedAtEpochMs on edited sessions while sorting by completedAtEpochMs and decodes legacy payloads`() {
    val legacyJson = """
      {"seededVersion":2,"sessions":[{"id":"legacy_s1","dateIso":"2026-11-16","completedAtEpochMs":1000,"sourceSlotId":"A_1","title":"Lower A","entries":[{"itemId":"a1_back_squat","exerciseName":"Back Squat","kind":"STRENGTH","weightKg":"100","progressionSignal":"EQUAL","loggedDateIso":"2026-11-16"}]}]}
    """.trimIndent()
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    assertEquals(0L, json.decodeFromString<PersistedAppState>(legacyJson).sessions.single().updatedAtEpochMs)

    val seed = buildFixtureSeed()
    val base = seedState(seed)
    val backSquat = seed.templates.getValue("A_1").items.first { it.exerciseName == "Back Squat" }
    val dl = seed.templates.getValue("B_3").items.first { it.exerciseName == "Snatch Grip DL" }

    val (withS1, _) = SessionStateReducer.commitSession(
      base, "s_1", "2026-11-16", 1_000L, "A_1", "Lower A",
      listOf(strengthDraft(backSquat.id, backSquat.exerciseName, SetMode.DENSE, "5", "3", "100", ProgressionSignal.EQUAL))
    )!!
    val (deviceA, _) = SessionStateReducer.commitSession(
      withS1, "s_2", "2026-11-18", 2_000L, "B_3", "Hinge B",
      listOf(strengthDraft(dl.id, dl.exerciseName, SetMode.DENSE, "5", "3", "145", ProgressionSignal.EQUAL))
    )!!
    val (deviceB, _) = SessionStateReducer.editSession(
      withS1, "s_1", "Lower A (Corrected)",
      listOf(withS1.sessions.single().entries.single().copy(weightKg = "104.5", progressionSignal = ProgressionSignal.PLUS)),
      updatedAtEpochMs = 5_000L
    )!!

    for (merged in listOf(SessionStateReducer.mergeStates(deviceA, deviceB), SessionStateReducer.mergeStates(deviceB, deviceA))) {
      assertEquals(listOf("s_2", "s_1"), merged.sessions.map { it.id })
      val mergedS1 = merged.sessions.last()
      assertEquals("Lower A (Corrected)", mergedS1.title)
      assertEquals(5_000L, mergedS1.updatedAtEpochMs)
      assertEquals("104.5", mergedS1.entries.single().weightKg)
      assertEquals("104.5", merged.latestByItem.getValue(backSquat.id).weightKg)
      assertEquals(ProgressionSignal.PLUS, merged.latestByItem.getValue(backSquat.id).progressionSignal)
      assertEquals("145", merged.latestByItem.getValue(dl.id).weightKg)
    }
  }

  @Test
  fun `fresh install zero-timestamp seed settings do not clobber existing vault parity on merge`() {
    val merged = SessionStateReducer.mergeStates(
      PersistedAppState(settings = AppSettings(anchorMondayIso = "2026-11-16", updatedAtEpochMs = 0L)),
      PersistedAppState(settings = AppSettings(anchorMondayIso = "2026-11-23", updatedAtEpochMs = 5_000L))
    )
    assertEquals("2026-11-23", merged.settings.anchorMondayIso)
    assertEquals(5_000L, merged.settings.updatedAtEpochMs)
  }

  @Test
  fun `VaultCrypto decrypts OpenSSL and Rust WTV1 wire vector and enforces trimmed passphrase rules`() {
    val hex = (
      "57545631010102030405060708090a0b0c0d0e0f102122232425262728292a2b2c" +
        "a5c2e125441a2fde555a04baa28a678cab3ef7f7d279ffed2716993a561e21d6eb" +
        "b0c7a32ecefae84d2c9c1d1ce33cfc35e064f308f6a5a71b2dadb60e64a8dc4f75" +
        "204529e808db9ed5b3aeace3e56bb6af89bc8153dedb3688b7c4c00cf2bea79df9" +
        "d83b356865fb22aa56caca93541aca202f4baebd692637a4201749b0e7f5560613" +
        "19b496639dd2c8d4ead96724f6e87cd3ffb8cbbee234d75cab4faf3becaa25bd8a" +
        "5f77c7204f4f2cd73202af155e0aa59fe6ea519c70f2885b1bd6583ba6920e21f3" +
        "79128825e8d1960707409372cb8d786d48dcfcdb61282f45a7434dc37c3a73ebc7" +
        "b51a9fb3a88cda8ab39e4e45fddf90a47586b19a2f3b0866552b1c61004fa432d5" +
        "e9c9e44acad1c1e735b20549253bc3ca9452f0389ebe239bcd60a7fd61fee8809f" +
        "6cd58086cbbf99fcc94d90473e3ea017e920346fc017be2008026fd4e276a9523b" +
        "a20990400059a0ee61ecc9ca709b931ed8ed76e19eaef76eec89cbf9646edc188f" +
        "ba32fbb3d2994b7de96a925150945045c631b69aa027186fad946c35278a818d4d" +
        "3f8e28b71c116b7bdbc2f799d87dece7fcca8b6304e3ae1a87bccfb118165f083d" +
        "25c3d182751e919f61d3d8af34519939b21495817e35b0352eef0e2d938ca80e14" +
        "7a990272beadc593e77c17bedabe1a1043ea33234b165281023481a20cd4e240e0" +
        "386b9a27c561011b6de13abde9370527462a6a782df3d386af65"
      )
    val decoded = VaultCrypto.decryptState(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), "  MyGymKey-2026!  ")
    assertEquals(1, decoded.sessions.size)
    assertEquals("Calf Raise", decoded.sessions.single().entries.single().exerciseName)
    assertEquals("10, 7+", decoded.sessions.single().entries.single().repsCompleted)
    assertEquals(ProgressionSignal.EQUAL, decoded.sessions.single().entries.single().progressionSignal)

    val rawCipher = VaultCrypto.encryptBytes("ok".toByteArray(), "  MyGymKey-2026!  ")
    assertEquals("ok", VaultCrypto.decryptBytes(rawCipher, "MyGymKey-2026!").toString(Charsets.UTF_8))
    assertThrows<IllegalArgumentException> { VaultCrypto.encryptBytes("ok".toByteArray(), "abc") }
  }

  @Test
  fun `github release updater validates repo slug manifest urls sha256 cache store and isolates WTV1 vault`() {
    val validSha = "a".repeat(64)
    val manifest = GitHubReleaseManifest(
      packageName = "com.workouttracker.clean",
      versionCode = 179_597_000L,
      versionName = "2026.12.20-1230",
      apkFileName = "workout-tracker.apk",
      sha256 = validSha.uppercase()
    )

    // Repo slug & 6h auto-check cadence
    for (badSlug in listOf("", "  ", "only-owner", "a/b/c", "user/repo?x=1")) {
      assertFalse(GitHubReleaseEvaluator.isValidRepoSlug(badSlug))
      assertFalse(GitHubReleaseEvaluator.isAutoCheckDue(badSlug, 0L, 1_000_000L))
    }
    assertTrue(GitHubReleaseEvaluator.isValidRepoSlug("cyril/workout-tracker"))
    assertTrue(GitHubReleaseEvaluator.isAutoCheckDue("cyril/workout-tracker", 0L, 1_000_000L))
    assertFalse(GitHubReleaseEvaluator.isAutoCheckDue("cyril/workout-tracker", 1_000_000L, 1_000_000L + 5L * 60L * 60_000L))
    assertTrue(GitHubReleaseEvaluator.isAutoCheckDue("cyril/workout-tracker", 1_000_000L, 1_000_000L + 6L * 60L * 60_000L))

    // Manifest parsing & evaluation (update available, up-to-date, mismatch, unsafe filename, invalid sha256)
    val parsed = GitHubReleaseEvaluator.parseManifest(
      """{"packageName":"com.workouttracker.clean","versionCode":179597000,"versionName":"2026.12.20-1230","apkFileName":"workout-tracker.apk","sha256":"$validSha"}"""
    ).getOrThrow()
    assertEquals(179_597_000L, parsed.versionCode)
    assertTrue(GitHubReleaseEvaluator.parseManifest("{not-json").isFailure)

    val available = GitHubReleaseEvaluator.evaluateManifest(
      "com.workouttracker.clean", 179_596_000L, "2026.12.19-1200", manifest, 10_000L
    ).getOrThrow() as ApkUpdateStatus.UpdateAvailable
    assertEquals("2026.12.20-1230", available.remoteVersionName)
    assertEquals(179_597_000L, available.remoteVersionCode)
    assertEquals(validSha, available.sha256)

    assertTrue(
      GitHubReleaseEvaluator.evaluateManifest(
        "com.workouttracker.clean", 179_597_000L, "2026.12.20-1230", manifest, 20_000L
      ).getOrThrow() is ApkUpdateStatus.UpToDate
    )
    assertTrue(
      GitHubReleaseEvaluator.evaluateManifest(
        "com.workouttracker.clean", 10L, "1.0", manifest.copy(packageName = "com.other.app"), 30_000L
      ).isFailure
    )
    assertTrue(
      GitHubReleaseEvaluator.evaluateManifest(
        "com.workouttracker.clean", 10L, "1.0", manifest.copy(apkFileName = "../evil.apk"), 30_000L
      ).isFailure
    )
    assertTrue(
      GitHubReleaseEvaluator.evaluateManifest(
        "com.workouttracker.clean", 10L, "1.0", manifest.copy(sha256 = "short"), 30_000L
      ).isFailure
    )

    // HTTPS & GitHub host redirect allowlist
    assertTrue(GitHubReleaseEvaluator.isAllowedHttpsUrl(GitHubReleaseEvaluator.manifestUrl("cyril/workout-tracker")))
    assertTrue(GitHubReleaseEvaluator.isAllowedHttpsUrl("https://objects.githubusercontent.com/github-production-release-asset/1"))
    assertTrue(GitHubReleaseEvaluator.isAllowedHttpsUrl("https://release-assets.githubusercontent.com/asset.apk"))
    assertFalse(GitHubReleaseEvaluator.isAllowedHttpsUrl("http://github.com/cyril/workout-tracker/releases/latest/download/release.json"))
    assertFalse(GitHubReleaseEvaluator.isAllowedHttpsUrl("https://evil.example/workout-tracker.apk"))
    assertFalse(GitHubReleaseEvaluator.isAllowedHttpsUrl("https://github.com.evil.example/release.json"))
    assertFalse(GitHubReleaseEvaluator.isAllowedHttpsUrl("https://user@github.com/cyril/workout-tracker"))

    // Downloaded archive SHA-256 + package/version validation
    assertTrue(
      GitHubReleaseEvaluator.validateDownloadedArchive(
        "com.workouttracker.clean", 100L, 200L, validSha, validSha, "com.workouttracker.clean", 200L
      ).isSuccess
    )
    assertTrue(
      GitHubReleaseEvaluator.validateDownloadedArchive(
        "com.workouttracker.clean", 100L, 200L, validSha, "b".repeat(64), "com.workouttracker.clean", 200L
      ).isFailure
    )
    assertTrue(
      GitHubReleaseEvaluator.validateDownloadedArchive(
        "com.workouttracker.clean", 100L, 200L, validSha, validSha, "com.workouttracker.clean", 100L
      ).isFailure
    )
    assertTrue(
      GitHubReleaseEvaluator.validateDownloadedArchive(
        "com.workouttracker.clean", 100L, 200L, validSha, validSha, "com.other.app", 200L
      ).isFailure
    )

    // Atomic cache store & SHA-256 file hashing
    withTempDir("wt_github_updater") { tempDir ->
      val cacheFile = File(tempDir, "github_release_updater_state.json")
      val store = GitHubReleaseCacheStore(cacheFile)
      assertEquals(GitHubReleaseCache(), store.load())
      val saved = GitHubReleaseCache(lastCheckedEpochMs = 1_000_000L, cachedManifest = manifest)
      store.saveAtomic(saved)
      assertTrue(cacheFile.exists() && !File(tempDir, "github_release_updater_state.json.tmp").exists())
      assertEquals(saved, GitHubReleaseCacheStore(cacheFile).load())

      val sampleFile = File(tempDir, "sample.bin").apply { writeText("abc") }
      assertEquals(
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        GitHubReleaseEvaluator.sha256Hex(sampleFile)
      )
    }

    val exportedKeys = (Json.parseToJsonElement(SessionStateReducer.exportJson(PersistedAppState())) as JsonObject).keys
    assertFalse("cachedManifest" in exportedKeys)
    assertFalse("lastCheckedEpochMs" in exportedKeys)
  }

  @Test
  fun `normalRestSec preserves WTV1 backward compatibility merges by updatedAtEpochMs and clamps bounds`() {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val legacyPayload = """{"seededVersion":1,"settings":{"anchorMondayIso":"2026-11-16","weightStepKg":2.5,"repStep":1,"updatedAtEpochMs":100}}"""
    assertEquals(120, json.decodeFromString<PersistedAppState>(legacyPayload).settings.normalRestSec)
    val legacyEncrypted = VaultCrypto.encryptBytes(legacyPayload.toByteArray(Charsets.UTF_8), "rest-vault-pass")
    assertEquals(120, VaultCrypto.decryptState(legacyEncrypted, "rest-vault-pass").settings.normalRestSec)

    val state180 = PersistedAppState(settings = AppSettings(normalRestSec = 180, updatedAtEpochMs = 200L))
    val state90 = PersistedAppState(settings = AppSettings(normalRestSec = 90, updatedAtEpochMs = 100L))
    assertEquals(180, VaultCrypto.decryptState(VaultCrypto.encryptState(state180, "rest-vault-pass"), "rest-vault-pass").settings.normalRestSec)
    assertEquals(90, VaultCrypto.decryptState(VaultCrypto.encryptState(state90, "rest-vault-pass"), "rest-vault-pass").settings.normalRestSec)

    val mergedRemoteNewer = SessionStateReducer.mergeStates(state90, state180)
    assertEquals(180, mergedRemoteNewer.settings.normalRestSec)
    assertEquals(200L, mergedRemoteNewer.settings.updatedAtEpochMs)
    val state150Newer = PersistedAppState(settings = AppSettings(normalRestSec = 150, updatedAtEpochMs = 300L))
    val mergedLocalNewer = SessionStateReducer.mergeStates(state150Newer, state180)
    assertEquals(150, mergedLocalNewer.settings.normalRestSec)
    assertEquals(300L, mergedLocalNewer.settings.updatedAtEpochMs)

    listOf(-15 to 60, 0 to 60, 59 to 60, 60 to 60, 120 to 120, 240 to 240, 241 to 240, Int.MAX_VALUE to 240).forEach { (input, expected) ->
      assertEquals(expected, AppSettings.clampNormalRestSec(input))
    }
    assertEquals(60, SessionStateReducer.mergeStates(state180, PersistedAppState(settings = AppSettings(normalRestSec = 10, updatedAtEpochMs = 500L))).settings.normalRestSec)
    assertEquals(240, SessionStateReducer.mergeStates(state180, PersistedAppState(settings = AppSettings(normalRestSec = 999, updatedAtEpochMs = 600L))).settings.normalRestSec)
  }

  @Test
  fun `one-shot json backup round-trip decodes cleanly merges conflicting sessions by updatedAt and rejects malformed inputs`() {
    val seed = buildFixtureSeed()
    val sharedOld = session("sess_shared", "2026-11-16", 1_000L, "A_1", "Lower A (Old)", listOf(strengthEntry("a1_back_squat", "Back Squat", SetMode.DENSE, 5, "3", "105", ProgressionSignal.EQUAL, "2026-11-16")), updatedAt = 1_500L)
    val sharedNew = sharedOld.copy(title = "Lower A (Edited)", updatedAtEpochMs = 9_000L, entries = listOf(strengthEntry("a1_back_squat", "Back Squat", SetMode.DENSE, 5, "3", "112.5", ProgressionSignal.PLUS, "2026-11-16")))
    val backupOnly = session("sess_from_backup", "2026-11-18", 3_000L, "A_3", "Hinge A", listOf(strengthEntry("a3_rdl_stretch", "RDL Stretch Focused", SetMode.DENSE, 5, "3", "115", ProgressionSignal.PLUS, "2026-11-18")))
    val localOnly = session("sess_local_only", "2026-11-23", 4_000L, "B_1", "Lower B", listOf(strengthEntry("b1_atg_split_squat", "ATG Split Squat", SetMode.DENSE, 5, "3", "55", ProgressionSignal.EQUAL, "2026-11-23")))

    val stateA = seedState(seed, 2).copy(
      settings = AppSettings(normalRestSec = 150, updatedAtEpochMs = 5_000L),
      templates = seed.templates + ("A_1" to seed.templates.getValue("A_1").copy(title = "Lower A (Pack v2)", updatedAtEpochMs = 8_000L)),
      sessions = listOf(sharedNew, backupOnly),
      latestByItem = SessionStateReducer.recomputeLatestByItem(seed.baselines, listOf(sharedNew, backupOnly))
    )
    val stateB = seedState(seed, 2).copy(
      settings = AppSettings(normalRestSec = 120, updatedAtEpochMs = 1_000L),
      sessions = listOf(sharedOld, localOnly),
      latestByItem = SessionStateReducer.recomputeLatestByItem(seed.baselines, listOf(sharedOld, localOnly))
    )

    val withExtraField = "\uFEFF" + SessionStateReducer.exportJson(stateA).replaceFirst("{", "{\"unknownFutureFlag\": true, ")
    val imported = (SessionStateReducer.decodeBackupBytes(withExtraField.toByteArray(Charsets.UTF_8), null) as BackupDecodeOutcome.Success).state

    val merged = SessionStateReducer.mergeStates(stateB, imported)
    assertEquals(3, merged.sessions.size)
    assertEquals("Lower A (Edited)", merged.sessions.first { it.id == "sess_shared" }.title)
    assertEquals("112.5", merged.latestByItem.getValue("a1_back_squat").weightKg)
    assertEquals("115", merged.latestByItem.getValue("a3_rdl_stretch").weightKg)
    assertEquals("55", merged.latestByItem.getValue("b1_atg_split_squat").weightKg)
    assertEquals("Lower A (Pack v2)", merged.templates.getValue("A_1").title)
    assertEquals(150, merged.settings.normalRestSec)

    listOf(
      ByteArray(0),
      "{not valid json".toByteArray(),
      "{}".toByteArray(),
      "{\"unrelated\": 42}".toByteArray(),
      "[1, 2, 3]".toByteArray(),
      byteArrayOf(0x00, 0xFF.toByte(), 0x13, 0x37, 0x42, 0x7F)
    ).forEach { bad ->
      assertTrue(SessionStateReducer.decodeBackupBytes(bad, null) is BackupDecodeOutcome.InvalidBackup)
    }
  }

  @Test
  fun `one-shot encrypted WTV1 backup decode prompts on missing or wrong key succeeds on matching key and enforces bounded reads`() {
    val seed = buildFixtureSeed()
    val packSession = session("sess_friend_pack", "2026-11-20", 5_000L, "A_5", "Upper A", listOf(strengthEntry("a5_atg_dip_bars", "ATG Dip on Bars", SetMode.DENSE, 5, "5", "15", ProgressionSignal.PLUS, "2026-11-20")))
    val packState = seedState(seed, 2).copy(
      settings = AppSettings("2026-11-16", 1.25, 2, 90, 4_000L),
      sessions = listOf(packSession),
      latestByItem = SessionStateReducer.recomputeLatestByItem(seed.baselines, listOf(packSession))
    )
    val encrypted = VaultCrypto.encryptState(packState, "friend-key")

    assertEquals(BackupDecodeOutcome.NeedsPassphrase(wrongKey = false), SessionStateReducer.decodeBackupBytes(encrypted, null))
    assertEquals(BackupDecodeOutcome.NeedsPassphrase(wrongKey = false), SessionStateReducer.decodeBackupBytes(encrypted, "   "))
    assertEquals(BackupDecodeOutcome.NeedsPassphrase(wrongKey = true), SessionStateReducer.decodeBackupBytes(encrypted, "my-own-key"))
    assertEquals(packState, (SessionStateReducer.decodeBackupBytes(encrypted, "friend-key") as BackupDecodeOutcome.Success).state)

    assertTrue(SessionStateReducer.decodeBackupBytes("WTV1\u0001short".toByteArray(Charsets.US_ASCII), null) is BackupDecodeOutcome.InvalidBackup)
    assertTrue(SessionStateReducer.decodeBackupBytes(encrypted.copyOf().apply { this[4] = 9 }, "friend-key") is BackupDecodeOutcome.InvalidBackup)
    listOf("not-json-at-all", "{}", "{\"unrelated\": 1}").forEach { payload ->
      val enc = VaultCrypto.encryptBytes(payload.toByteArray(), "friend-key")
      assertTrue(SessionStateReducer.decodeBackupBytes(enc, "friend-key") is BackupDecodeOutcome.InvalidBackup)
    }

    listOf(16, 1024).forEach { limit ->
      val exact = ByteArray(limit) { 0x5A }
      assertTrue(exact.contentEquals(readStreamBounded(exact.inputStream(), maxBytes = limit)))
      assertThrows<IllegalStateException> { readStreamBounded(ByteArray(limit + 1) { 0x5A }.inputStream(), maxBytes = limit) }
    }
  }

  private fun buildMalformedWtv1FuzzCases(
    rng: Random,
    encPopulated: ByteArray,
    encMinimal: ByteArray
  ): List<Pair<String, ByteArray>> = buildList {
    listOf(0, 1, 3, 4, 5, 12, 20, 32, 33, 40, 48, 49).forEach { len ->
      add("truncated_$len" to encPopulated.copyOf(len))
    }
    repeat(4) { i -> add("rand_short_$i" to rng.nextBytes(rng.nextInt(1, 50))) }
    repeat(10) { i ->
      val buf = encPopulated.copyOf()
      val pos = rng.nextInt(0, 4)
      buf[pos] = (buf[pos].toInt() xor (1 shl rng.nextInt(0, 8))).toByte()
      add("bad_magic_$i" to buf)
    }
    listOf(0, 2, 3, 7, 127, -1).forEach { ver ->
      add("bad_ver_$ver" to encPopulated.copyOf().apply { this[4] = ver.toByte() })
    }
    repeat(2) { i -> add("random_garbage_$i" to rng.nextBytes(rng.nextInt(60, 200))) }
    repeat(26) { i ->
      val mutated = (if (i % 2 == 0) encPopulated else encMinimal).copyOf()
      val idx = when {
        i < 6 -> rng.nextInt(5, 21)
        i < 12 -> rng.nextInt(21, 33)
        i < 20 -> rng.nextInt(33, mutated.size - 16)
        else -> rng.nextInt(mutated.size - 16, mutated.size)
      }
      mutated[idx] = (mutated[idx].toInt() xor (1 shl rng.nextInt(0, 8))).toByte()
      add("bitflip_${i}_at_$idx" to mutated)
    }
    add("cut_tag_1" to encPopulated.copyOf(encPopulated.size - 1))
    add("cut_tag_16" to encPopulated.copyOf(encPopulated.size - 16))
    add("trailing_byte" to (encMinimal + byteArrayOf(0x42)))
    add("trailing_garbage" to (encMinimal + rng.nextBytes(19)))
  }

  @Test
  fun `deterministic fuzzing rejects truncated bit-flipped and bad-magic WTV1 payloads safely while valid round-trips succeed`() {
    val rng = Random(20261205L)
    val populatedState = seedState(buildFixtureSeed(), version = 2)
    val minimalState = PersistedAppState(settings = AppSettings(normalRestSec = 150, updatedAtEpochMs = 42L))
    val key1 = "fuzz-vault-key-alpha!"
    val key2 = "fuzz-vault-key-beta!"

    val encPopulated = VaultCrypto.encryptState(populatedState, key1)
    val encMinimal = VaultCrypto.encryptState(minimalState, key2)
    assertEquals(populatedState.templates.size, VaultCrypto.decryptState(encPopulated, key1).templates.size)
    assertEquals(150, VaultCrypto.decryptState(encMinimal, key2).settings.normalRestSec)

    listOf("", "   ", "\t\n").forEach { blank ->
      assertThrows<IllegalArgumentException> { VaultCrypto.decryptState(encPopulated, blank) }
    }

    val malformedCases = buildMalformedWtv1FuzzCases(rng, encPopulated, encMinimal)
    assertTrue("Expected >= 50 fuzz cases, got ${malformedCases.size}", malformedCases.size >= 50)

    malformedCases.forEach { (label, payload) ->
      val key = if (label.contains("trailing") || (label.startsWith("bitflip_") && label.substringAfter("bitflip_").substringBefore("_").toInt() % 2 == 1)) key2 else key1
      val thrown = assertThrows<VaultDecryptionException> { VaultCrypto.decryptState(payload, key) }
      if (label.startsWith("bitflip_") || label.startsWith("cut_tag") || label.startsWith("trailing")) {
        assertTrue("Expected AEADBadTagException cause for $label, got ${thrown.cause}", thrown.cause is AEADBadTagException)
      }
    }

    listOf("wrong-key-1", "fuzz-vault-key-alpha?", key2).forEach { wrong ->
      assertTrue(assertThrows<VaultDecryptionException> { VaultCrypto.decryptState(encPopulated, wrong) }.cause is AEADBadTagException)
    }

    val oversizedWtv1 = ByteArray(MAX_BACKUP_READ_BYTES + 1).apply { encMinimal.copyInto(this, endIndex = 5) }
    assertThrows<IllegalArgumentException> { VaultCrypto.encryptBytes(oversizedWtv1, key1) }
    assertThrows<VaultDecryptionException> { VaultCrypto.decryptState(oversizedWtv1, key1) }
    assertTrue(SessionStateReducer.decodeBackupBytes(oversizedWtv1, candidateKey = null) is BackupDecodeOutcome.InvalidBackup)
  }

  @Test
  fun `decryptVaultForKeyChange rotates from prevKey, adopts already-rotated newKey, and rejects unmatched keys`() {
    val state = PersistedAppState(settings = AppSettings(normalRestSec = 165, updatedAtEpochMs = 99L))
    val oldKey = "old-vault-key-2026!"
    val newKey = "new-vault-key-2026!"
    val wrongKey = "stale-unrelated-key!"

    // Rotating prevKey -> newKey: remote still encrypted with oldKey decrypts via prevKey fallback
    val encWithOld = VaultCrypto.encryptState(state, oldKey)
    assertEquals(165, decryptVaultForKeyChange(encWithOld, newKey = newKey, prevKey = oldKey).settings.normalRestSec)

    // Adopting already-rotated newKey when local prevKey is stale/wrong: newKey succeeds first
    val encWithNew = VaultCrypto.encryptState(state, newKey)
    assertEquals(165, decryptVaultForKeyChange(encWithNew, newKey = newKey, prevKey = wrongKey).settings.normalRestSec)

    // Rejecting when neither key matches (with distinct prevKey, same prevKey, or null prevKey)
    assertThrows<VaultDecryptionException> { decryptVaultForKeyChange(encWithOld, newKey = newKey, prevKey = wrongKey) }
    assertThrows<VaultDecryptionException> { decryptVaultForKeyChange(encWithOld, newKey = newKey, prevKey = newKey) }
    assertThrows<VaultDecryptionException> { decryptVaultForKeyChange(encWithOld, newKey = newKey, prevKey = null) }
  }

  @Test
  fun `sessionRpe round-trips through VaultCrypto and legacy JSON without sessionRpe decodes as null`() {
    val session = WorkoutSession(
      id = "s_rpe_vault",
      dateIso = "2026-12-24",
      completedAtEpochMs = 100_000L,
      title = "Vault RPE Session",
      sessionRpe = 7
    )
    val state = PersistedAppState(sessions = listOf(session))
    val key = "rpe-vault-roundtrip-key!"

    val encrypted = VaultCrypto.encryptState(state, key)
    val decrypted = VaultCrypto.decryptState(encrypted, key)
    assertEquals(7, decrypted.sessions.single().sessionRpe)

    val legacyJson = """{"sessions":[{"id":"s_legacy","dateIso":"2026-01-01","completedAtEpochMs":1,"title":"Old"}]}"""
    val legacyDecoded = SessionStateReducer.parseImportJson(legacyJson)
    assertEquals(null, legacyDecoded.sessions.single().sessionRpe)
  }
}
