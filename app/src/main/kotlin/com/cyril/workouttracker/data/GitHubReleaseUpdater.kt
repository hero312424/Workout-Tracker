package com.cyril.workouttracker.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import com.cyril.workouttracker.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class GitHubReleaseManifest(
  val packageName: String = "",
  val versionCode: Long = 0L,
  val versionName: String = "",
  val apkFileName: String = GitHubReleaseEvaluator.EXPECTED_APK_FILE_NAME,
  val sha256: String = ""
)

@Serializable
data class GitHubReleaseCache(
  val lastCheckedEpochMs: Long = 0L,
  val cachedManifest: GitHubReleaseManifest? = null
)

sealed interface ApkUpdateStatus {
  data object Unconfigured : ApkUpdateStatus
  data object Checking : ApkUpdateStatus
  data class UpToDate(
    val installedVersionName: String,
    val lastCheckedEpochMs: Long
  ) : ApkUpdateStatus

  data class UpdateAvailable(
    val installedVersionName: String,
    val remoteVersionName: String,
    val remoteVersionCode: Long,
    val apkFileName: String,
    val sha256: String
  ) : ApkUpdateStatus

  data class Downloading(
    val remoteVersionName: String,
    val progressPercent: Int? = null
  ) : ApkUpdateStatus

  data class Error(val message: String) : ApkUpdateStatus
}

class GitHubReleaseCacheStore(private val cacheFile: File) {
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
  }

  fun load(): GitHubReleaseCache {
    if (!cacheFile.exists()) return GitHubReleaseCache()
    return runCatching {
      json.decodeFromString<GitHubReleaseCache>(cacheFile.readText())
    }.getOrDefault(GitHubReleaseCache())
  }

  fun saveAtomic(cache: GitHubReleaseCache) {
    writeTextAtomic(cacheFile, json.encodeToString(cache))
  }
}

object GitHubReleaseEvaluator {
  const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60_000L
  const val EXPECTED_APK_FILE_NAME = "workout-tracker.apk"
  const val MANIFEST_FILE_NAME = "release.json"
  const val MAX_MANIFEST_BYTES = 64L * 1024L
  const val MAX_APK_BYTES = 100L * 1024L * 1024L
  const val MAX_REDIRECTS = 5

  private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
  private val APK_FILE_NAME_REGEX = Regex("^[A-Za-z0-9._-]+\\.apk$")
  private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
  private val manifestJson = Json { ignoreUnknownKeys = true }

  fun isValidRepoSlug(repoSlug: String): Boolean = REPO_SLUG_REGEX.matches(repoSlug.trim())

  fun isSafeApkFileName(fileName: String): Boolean =
    APK_FILE_NAME_REGEX.matches(fileName) && !fileName.contains("..")

  fun isValidSha256(hash: String): Boolean = SHA256_REGEX.matches(hash.trim())

  fun manifestUrl(repoSlug: String): String =
    "https://github.com/${repoSlug.trim()}/releases/latest/download/$MANIFEST_FILE_NAME"

  fun apkAssetUrl(repoSlug: String, apkFileName: String): String =
    "https://github.com/${repoSlug.trim()}/releases/latest/download/$apkFileName"

  fun isAllowedHttpsUrl(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null) return false
    val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
    return host == "github.com" || host.endsWith(".githubusercontent.com")
  }

  fun isAutoCheckDue(
    repoSlug: String,
    lastCheckedEpochMs: Long,
    nowEpochMs: Long,
    minIntervalMs: Long = AUTO_CHECK_INTERVAL_MS
  ): Boolean =
    isValidRepoSlug(repoSlug) &&
      (lastCheckedEpochMs <= 0L || nowEpochMs - lastCheckedEpochMs >= minIntervalMs)

  fun parseManifest(rawJson: String): Result<GitHubReleaseManifest> = runCatching {
    manifestJson.decodeFromString<GitHubReleaseManifest>(rawJson)
  }

  fun evaluateManifest(
    installedPackageName: String,
    installedVersionCode: Long,
    installedVersionName: String,
    manifest: GitHubReleaseManifest,
    checkedAtEpochMs: Long
  ): Result<ApkUpdateStatus> {
    if (manifest.packageName.isBlank()) {
      return Result.failure(IllegalArgumentException("Release manifest is missing packageName."))
    }
    if (manifest.packageName != installedPackageName) {
      return Result.failure(
        IllegalArgumentException("Package mismatch (${manifest.packageName} vs $installedPackageName).")
      )
    }
    if (manifest.versionCode <= 0L) {
      return Result.failure(IllegalArgumentException("Release manifest has invalid versionCode."))
    }
    if (!isSafeApkFileName(manifest.apkFileName)) {
      return Result.failure(IllegalArgumentException("Release manifest has unsafe APK file name."))
    }
    if (!isValidSha256(manifest.sha256)) {
      return Result.failure(IllegalArgumentException("Release manifest has invalid SHA-256 digest."))
    }
    return if (manifest.versionCode > installedVersionCode) {
      Result.success(
        ApkUpdateStatus.UpdateAvailable(
          installedVersionName = installedVersionName,
          remoteVersionName = manifest.versionName.ifBlank { "#${manifest.versionCode}" },
          remoteVersionCode = manifest.versionCode,
          apkFileName = manifest.apkFileName,
          sha256 = manifest.sha256.lowercase()
        )
      )
    } else {
      Result.success(
        ApkUpdateStatus.UpToDate(
          installedVersionName = installedVersionName,
          lastCheckedEpochMs = checkedAtEpochMs
        )
      )
    }
  }

  fun validateDownloadedArchive(
    installedPackageName: String,
    installedVersionCode: Long,
    expectedVersionCode: Long,
    expectedSha256: String,
    actualSha256: String,
    archivePackageName: String?,
    archiveVersionCode: Long
  ): Result<Unit> {
    if (!isValidSha256(expectedSha256) || !actualSha256.equals(expectedSha256.trim(), ignoreCase = true)) {
      return Result.failure(IllegalStateException("Downloaded APK failed SHA-256 verification."))
    }
    if (archivePackageName.isNullOrBlank()) {
      return Result.failure(IllegalArgumentException("Downloaded file is not a valid Android APK."))
    }
    if (archivePackageName != installedPackageName) {
      return Result.failure(
        IllegalArgumentException("Package mismatch ($archivePackageName vs $installedPackageName).")
      )
    }
    if (archiveVersionCode < expectedVersionCode || archiveVersionCode <= installedVersionCode) {
      return Result.failure(
        IllegalStateException("Downloaded APK version ($archiveVersionCode) does not match expected update.")
      )
    }
    return Result.success(Unit)
  }

  fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buf = ByteArray(16 * 1024)
      while (true) {
        val read = input.read(buf)
        if (read < 0) break
        digest.update(buf, 0, read)
      }
    }
    return digest.digest().toHexStringLower()
  }

  internal fun ByteArray.toHexStringLower(): String = buildString(size * 2) {
    for (b in this@toHexStringLower) {
      val v = b.toInt() and 0xFF
      append("0123456789abcdef"[v ushr 4])
      append("0123456789abcdef"[v and 0x0F])
    }
  }
}

class GitHubReleaseUpdater(
  private val appContext: Context,
  rawRepoSlug: String = appContext.getString(R.string.github_release_repo)
) {
  private val mutex = Mutex()
  private val cacheStore = GitHubReleaseCacheStore(File(appContext.filesDir, "github_release_updater_state.json"))
  private val updatesDir = File(appContext.cacheDir, "updates")
  private val stagedApkFile = File(updatesDir, "staged_update.apk")

  val repoSlug: String = rawRepoSlug.trim()
  val isConfigured: Boolean get() = GitHubReleaseEvaluator.isValidRepoSlug(repoSlug)

  val installedVersionName: String
    get() = readInstalledVersion().second

  private val initialCache = cacheStore.load()
  private val _lastCheckedEpochMs = MutableStateFlow(initialCache.lastCheckedEpochMs)
  val lastCheckedEpochMs: StateFlow<Long> = _lastCheckedEpochMs.asStateFlow()

  private var cachedManifest: GitHubReleaseManifest? = initialCache.cachedManifest
  private val _status = MutableStateFlow(deriveInitialStatus(initialCache))
  val status: StateFlow<ApkUpdateStatus> = _status.asStateFlow()

  private fun deriveInitialStatus(cache: GitHubReleaseCache): ApkUpdateStatus {
    if (!isConfigured) return ApkUpdateStatus.Unconfigured
    val (installedCode, installedName) = readInstalledVersion()
    val manifest = cache.cachedManifest
    if (manifest != null) {
      val evaluated = GitHubReleaseEvaluator.evaluateManifest(
        installedPackageName = appContext.packageName,
        installedVersionCode = installedCode,
        installedVersionName = installedName,
        manifest = manifest,
        checkedAtEpochMs = cache.lastCheckedEpochMs
      ).getOrNull()
      if (evaluated is ApkUpdateStatus.UpdateAvailable) return evaluated
      if (evaluated is ApkUpdateStatus.UpToDate) {
        runCatching { if (stagedApkFile.exists()) stagedApkFile.delete() }
        return evaluated
      }
    }
    return ApkUpdateStatus.UpToDate(installedName, cache.lastCheckedEpochMs)
  }

  suspend fun checkForUpdate(force: Boolean): Result<ApkUpdateStatus> = withContext(Dispatchers.IO) {
    mutex.withLock {
      if (!isConfigured) {
        _status.value = ApkUpdateStatus.Unconfigured
        return@withLock Result.failure(IllegalStateException("GitHub release repo is not configured."))
      }
      val previousStatus = _status.value
      if (force || previousStatus !is ApkUpdateStatus.UpdateAvailable) {
        _status.value = ApkUpdateStatus.Checking
      }
      runCatching {
        val rawJson = fetchManifestText(GitHubReleaseEvaluator.manifestUrl(repoSlug))
        val manifest = GitHubReleaseEvaluator.parseManifest(rawJson).getOrThrow()
        val (installedCode, installedName) = readInstalledVersion()
        val now = System.currentTimeMillis()
        val evaluated = GitHubReleaseEvaluator.evaluateManifest(
          installedPackageName = appContext.packageName,
          installedVersionCode = installedCode,
          installedVersionName = installedName,
          manifest = manifest,
          checkedAtEpochMs = now
        ).getOrThrow()

        if (evaluated is ApkUpdateStatus.UpToDate) {
          runCatching { if (stagedApkFile.exists()) stagedApkFile.delete() }
        }
        cachedManifest = manifest
        cacheStore.saveAtomic(GitHubReleaseCache(now, manifest))
        _lastCheckedEpochMs.value = now
        _status.value = evaluated
        evaluated
      }.onFailure { err ->
        if (force) {
          _status.value = ApkUpdateStatus.Error(err.message ?: "Failed to check GitHub Releases.")
        } else {
          _status.value = previousStatus
        }
      }
    }
  }

  suspend fun downloadAndBuildInstallIntent(context: Context): Result<Intent> = withContext(Dispatchers.IO) {
    mutex.withLock {
      if (!isConfigured) {
        return@withLock Result.failure(IllegalStateException("GitHub release repo is not configured."))
      }
      val (installedCode, installedName) = readInstalledVersion()
      val target = resolvePendingUpdate(installedCode, installedName)
        ?: return@withLock Result.failure(IllegalStateException("No update available — tap Check Now."))

      if (isStagedApkValid(installedCode, target)) {
        return@withLock buildInstallIntent(context)
      }

      val candidateFile = File(updatesDir, "candidate_update.apk")
      _status.value = ApkUpdateStatus.Downloading(target.remoteVersionName, progressPercent = 0)
      runCatching {
        val actualSha256 = downloadApkFile(
          url = GitHubReleaseEvaluator.apkAssetUrl(repoSlug, target.apkFileName),
          dest = candidateFile
        ) { pct ->
          _status.value = ApkUpdateStatus.Downloading(target.remoteVersionName, pct)
        }
        val (archivePkg, archiveCode) = readArchiveVersion(candidateFile)
        GitHubReleaseEvaluator.validateDownloadedArchive(
          installedPackageName = appContext.packageName,
          installedVersionCode = installedCode,
          expectedVersionCode = target.remoteVersionCode,
          expectedSha256 = target.sha256,
          actualSha256 = actualSha256,
          archivePackageName = archivePkg,
          archiveVersionCode = archiveCode
        ).getOrThrow()
        promoteCandidateToStaged(candidateFile)
        _status.value = target
        buildInstallIntent(context).getOrThrow()
      }.onFailure {
        runCatching { candidateFile.delete() }
        _status.value = target
      }
    }
  }

  private fun resolvePendingUpdate(installedCode: Long, installedName: String): ApkUpdateStatus.UpdateAvailable? {
    (_status.value as? ApkUpdateStatus.UpdateAvailable)?.let { return it }
    val manifest = cachedManifest ?: return null
    return GitHubReleaseEvaluator.evaluateManifest(
      installedPackageName = appContext.packageName,
      installedVersionCode = installedCode,
      installedVersionName = installedName,
      manifest = manifest,
      checkedAtEpochMs = _lastCheckedEpochMs.value
    ).getOrNull() as? ApkUpdateStatus.UpdateAvailable
  }

  private fun isStagedApkValid(installedCode: Long, target: ApkUpdateStatus.UpdateAvailable): Boolean {
    if (!stagedApkFile.exists() || stagedApkFile.length() <= 0L) return false
    val actualSha = runCatching { GitHubReleaseEvaluator.sha256Hex(stagedApkFile) }.getOrNull() ?: return false
    val (archivePkg, archiveCode) = readArchiveVersion(stagedApkFile)
    return GitHubReleaseEvaluator.validateDownloadedArchive(
      installedPackageName = appContext.packageName,
      installedVersionCode = installedCode,
      expectedVersionCode = target.remoteVersionCode,
      expectedSha256 = target.sha256,
      actualSha256 = actualSha,
      archivePackageName = archivePkg,
      archiveVersionCode = archiveCode
    ).isSuccess
  }

  private fun openAllowedConnection(initialUrl: String): HttpURLConnection {
    var currentUrl = initialUrl
    repeat(GitHubReleaseEvaluator.MAX_REDIRECTS + 1) {
      if (!GitHubReleaseEvaluator.isAllowedHttpsUrl(currentUrl)) {
        throw SecurityException("Blocked non-GitHub or insecure update URL.")
      }
      val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        requestMethod = "GET"
        setRequestProperty("User-Agent", "WorkoutTracker-Android/$installedVersionName")
        setRequestProperty("Accept", "*/*")
      }
      val code = conn.responseCode
      if (code in 300..399) {
        val location = conn.getHeaderField("Location")?.trim().orEmpty()
        conn.disconnect()
        if (location.isBlank()) throw IOException("GitHub redirect missing Location header.")
        currentUrl = URI(currentUrl).resolve(location).toString()
      } else if (code == HttpURLConnection.HTTP_OK) {
        return conn
      } else {
        conn.disconnect()
        val msg = if (code == HttpURLConnection.HTTP_NOT_FOUND) {
          "No published GitHub release found yet."
        } else {
          "GitHub returned HTTP $code."
        }
        throw IOException(msg)
      }
    }
    throw IOException("Too many redirects while contacting GitHub Releases.")
  }

  private fun fetchManifestText(url: String): String {
    val conn = openAllowedConnection(url)
    try {
      conn.inputStream.use { src ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4 * 1024)
        var total = 0L
        while (true) {
          val read = src.read(buf)
          if (read < 0) break
          total += read
          if (total > GitHubReleaseEvaluator.MAX_MANIFEST_BYTES) {
            throw IOException("Release manifest exceeds size limit.")
          }
          out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
      }
    } finally {
      conn.disconnect()
    }
  }

  private fun downloadApkFile(url: String, dest: File, onProgress: (Int?) -> Unit): String {
    if (!updatesDir.exists()) updatesDir.mkdirs()
    if (dest.exists()) dest.delete()
    val conn = openAllowedConnection(url)
    val contentLength = conn.contentLengthLong
    val digest = MessageDigest.getInstance("SHA-256")
    var totalBytes = 0L
    var lastReportedPct = -1
    try {
      conn.inputStream.use { src ->
        dest.outputStream().use { out ->
          val buf = ByteArray(16 * 1024)
          while (true) {
            val read = src.read(buf)
            if (read < 0) break
            totalBytes += read
            if (totalBytes > GitHubReleaseEvaluator.MAX_APK_BYTES) {
              throw IOException("Downloaded APK exceeds 100 MB size limit.")
            }
            digest.update(buf, 0, read)
            out.write(buf, 0, read)
            if (contentLength > 0L) {
              val pct = ((totalBytes * 100L) / contentLength).toInt().coerceIn(0, 100)
              if (pct != lastReportedPct) {
                lastReportedPct = pct
                onProgress(pct)
              }
            }
          }
          out.flush()
        }
      }
      if (totalBytes <= 0L) throw IOException("GitHub returned an empty APK file.")
      return with(GitHubReleaseEvaluator) { digest.digest().toHexStringLower() }
    } catch (err: Throwable) {
      runCatching { dest.delete() }
      throw err
    } finally {
      conn.disconnect()
    }
  }

  private fun buildInstallIntent(context: Context): Result<Intent> = runCatching {
    val apkUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", stagedApkFile)
    Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(apkUri, APK_MIME_TYPE)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  }

  private fun promoteCandidateToStaged(candidateFile: File) {
    if (!updatesDir.exists()) updatesDir.mkdirs()
    if (stagedApkFile.exists()) stagedApkFile.delete()
    if (!candidateFile.renameTo(stagedApkFile)) {
      candidateFile.copyTo(stagedApkFile, overwrite = true)
      candidateFile.delete()
    }
  }

  private fun readInstalledVersion(): Pair<Long, String> {
    val pm = appContext.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      pm.getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(0L))
    } else {
      @Suppress("DEPRECATION")
      pm.getPackageInfo(appContext.packageName, 0)
    }
    return info.longVersionCode to info.versionName.orEmpty().ifBlank { "1.0" }
  }

  private fun readArchiveVersion(apkFile: File): Pair<String?, Long> {
    val pm = appContext.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0L))
    } else {
      @Suppress("DEPRECATION")
      pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
    }
    return info?.packageName to (info?.longVersionCode ?: 0L)
  }

  companion object {
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
  }
}
