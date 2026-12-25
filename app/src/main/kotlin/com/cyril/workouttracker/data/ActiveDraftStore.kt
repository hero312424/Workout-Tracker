package com.cyril.workouttracker.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal inline fun <T> runSuspendCatching(block: () -> T): Result<T> = try {
  Result.success(block())
} catch (err: CancellationException) {
  throw err
} catch (err: Throwable) {
  Result.failure(err)
}

internal const val MAX_BACKUP_READ_BYTES = 32 * 1024 * 1024

internal fun readStreamBounded(stream: InputStream, maxBytes: Int = MAX_BACKUP_READ_BYTES): ByteArray {
  val out = ByteArrayOutputStream()
  val buf = ByteArray(16 * 1024)
  var total = 0
  while (true) {
    val read = stream.read(buf)
    if (read < 0) break
    total += read
    if (total > maxBytes) {
      val limitLabel = if (maxBytes >= 1024 * 1024 && maxBytes % (1024 * 1024) == 0) {
        "${maxBytes / (1024 * 1024)} MB"
      } else {
        "$maxBytes bytes"
      }
      throw IllegalStateException("File exceeds $limitLabel limit.")
    }
    out.write(buf, 0, read)
  }
  return out.toByteArray()
}

internal fun readUriBytesBounded(
  cr: ContentResolver,
  uri: Uri,
  maxBytes: Int = MAX_BACKUP_READ_BYTES
): ByteArray? {
  val input = cr.openInputStream(uri) ?: return null
  return input.use { stream -> readStreamBounded(stream, maxBytes) }
}

internal fun resolveUriDisplayName(
  cr: ContentResolver,
  uri: Uri,
  fallback: String = "workout_tracker.wtenc"
): String {
  runCatching {
    cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
      ?.use { cursor ->
        if (cursor.moveToFirst()) {
          val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (idx >= 0) {
            val name = cursor.getString(idx)
            if (!name.isNullOrBlank()) return name
          }
        }
      }
  }
  return uri.lastPathSegment?.substringAfterLast('/') ?: fallback
}

internal fun writeTextAtomic(file: File, content: String) {
  val parent = file.parentFile
  if (parent != null && !parent.exists()) {
    parent.mkdirs()
  }
  val tmp = File(parent, "${file.name}.tmp")
  tmp.writeText(content)
  if (!tmp.renameTo(file)) {
    try {
      file.writeText(content)
    } finally {
      tmp.delete()
    }
  }
}

internal fun writeUriBytesTruncated(
  cr: ContentResolver,
  uri: Uri,
  bytes: ByteArray,
  openFailureMsg: String
) {
  val stream = runCatching { cr.openOutputStream(uri, "wt") }.getOrNull()
    ?: runCatching { cr.openOutputStream(uri, "rwt") }.getOrNull()
    ?: cr.openOutputStream(uri)
    ?: throw IllegalStateException(openFailureMsg)
  stream.use { out ->
    (out as? FileOutputStream)?.channel?.truncate(0L)
    out.write(bytes)
    out.flush()
    runCatching { (out as? FileOutputStream)?.fd?.sync() }
  }
}

/**
 * Atomic sidecar persistence for in-progress workout drafts (`active_workout_drafts.json`).
 * Strictly local to the device and excluded from `.wtenc` encrypted vault snapshots.
 */
class ActiveDraftStore(private val draftsFile: File) {

  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
  }

  fun load(): ActiveWorkoutDraftsSnapshot? {
    if (!draftsFile.exists()) return null
    return runCatching {
      val raw = draftsFile.readText()
      if (raw.isBlank()) return null
      val decoded = json.decodeFromString<ActiveWorkoutDraftsSnapshot>(raw)
      if (decoded.draftsBySlot.isEmpty() && !decoded.isCustomMode) null else decoded
    }.getOrNull()
  }

  fun saveAtomic(snapshot: ActiveWorkoutDraftsSnapshot) {
    writeTextAtomic(draftsFile, json.encodeToString(snapshot))
  }

  fun clear() {
    runCatching {
      File(draftsFile.parentFile, "${draftsFile.name}.tmp").delete()
      if (draftsFile.exists()) draftsFile.delete()
    }
  }
}
