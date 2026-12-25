package com.cyril.workouttracker.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.cyril.workouttracker.data.ApkUpdateStatus
import com.cyril.workouttracker.data.BlockKind
import com.cyril.workouttracker.data.DriveSyncStatus
import com.cyril.workouttracker.data.WorkoutTimeMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class AppLanguage(val code: String) {
  EN("en"),
  DE("de");

  fun pick(en: String, de: String): String = if (this == DE) de else en

  companion object {
    fun fromCode(raw: String?): AppLanguage =
      if (raw?.trim()?.lowercase(Locale.US)?.startsWith("de") == true) DE else EN
  }
}

val LocalAppLanguage = staticCompositionLocalOf { AppLanguage.EN }

@Composable
fun tr(en: String, de: String): String = LocalAppLanguage.current.pick(en, de)

private val DEFAULT_TEMPLATE_TITLES_DE = mapOf(
  "Monday A" to "Montag A",
  "Tuesday A" to "Dienstag A",
  "Wednesday A" to "Mittwoch A",
  "Thursday A" to "Donnerstag A",
  "Friday A" to "Freitag A",
  "Saturday A" to "Samstag A",
  "Sunday A" to "Sonntag A",
  "Monday B" to "Montag B",
  "Tuesday B" to "Dienstag B",
  "Wednesday B" to "Mittwoch B",
  "Thursday B" to "Donnerstag B",
  "Friday B" to "Freitag B",
  "Saturday B" to "Samstag B",
  "Sunday B" to "Sonntag B",
  "Rest / Open" to "Ruhetag / Offen",
  "Custom Session" to "Freies Training",
  "Open Session" to "Offenes Training"
)

fun localizeTemplateDisplayTitle(rawTitle: String, lang: AppLanguage): String {
  if (lang == AppLanguage.EN) return rawTitle
  val matchedMode = WorkoutTimeMode.entries.firstOrNull { mode ->
    mode != WorkoutTimeMode.FULL && rawTitle.endsWith(mode.sessionSuffix(AppLanguage.EN))
  }
  if (matchedMode != null) {
    val base = rawTitle.removeSuffix(matchedMode.sessionSuffix(AppLanguage.EN))
    val localizedBase = DEFAULT_TEMPLATE_TITLES_DE[base] ?: base
    return "$localizedBase${matchedMode.sessionSuffix(AppLanguage.DE)}"
  }
  val sepIdx = rawTitle.indexOf(" • ")
  if (sepIdx > 0) {
    val base = rawTitle.substring(0, sepIdx)
    DEFAULT_TEMPLATE_TITLES_DE[base]?.let { return "$it${rawTitle.substring(sepIdx)}" }
  }
  return DEFAULT_TEMPLATE_TITLES_DE[rawTitle] ?: rawTitle
}

fun BlockKind.chipLabel(lang: AppLanguage = AppLanguage.EN): String = when (this) {
  BlockKind.STRENGTH -> lang.pick("Strength", "Kraft")
  BlockKind.WOD -> "WOD"
  BlockKind.PLYO -> "Plyo"
  BlockKind.INTERVAL -> lang.pick("Interval", "Intervalle")
  BlockKind.SKILL_PREP -> lang.pick("Skill", "Skill / Warm-up")
}

fun BlockKind.progressionLabel(lang: AppLanguage = AppLanguage.EN): String = when (this) {
  BlockKind.STRENGTH -> lang.pick("Strength", "Kraft")
  BlockKind.INTERVAL -> lang.pick("Interval / Cardio", "Intervalle / Cardio")
  BlockKind.PLYO -> "Plyo"
  BlockKind.SKILL_PREP -> lang.pick("Skill / Mobility", "Skill / Warm-up")
  BlockKind.WOD -> "CrossFit WOD"
}

private val TIME_HH_MM = DateTimeFormatter.ofPattern("HH:mm")

fun formatDriveStatusLine(status: DriveSyncStatus, lang: AppLanguage = AppLanguage.EN): String = when (status) {
  DriveSyncStatus.Unconfigured -> lang.pick(
    "Local only • Choose your key & Google Drive folder",
    "Nur lokal • Schlüssel & Google-Drive-Ordner wählen"
  )
  DriveSyncStatus.KeySetAwaitingFile -> lang.pick(
    "Key sealed • Pick a Google Drive folder next",
    "Schlüssel gespeichert • Jetzt Google-Drive-Ordner wählen"
  )
  is DriveSyncStatus.FileLinkedAwaitingKey -> lang.pick(
    "Linked ${status.fileName} • Set encryption key",
    "Verknüpft: ${status.fileName} • Schlüssel festlegen"
  )
  is DriveSyncStatus.Syncing -> lang.pick(
    "Encrypting & syncing ${status.fileName}…",
    "Verschlüssele & synchronisiere ${status.fileName}…"
  )
  is DriveSyncStatus.Synced -> {
    val time = Instant.ofEpochMilli(status.lastSyncedEpochMs).atZone(ZoneId.systemDefault()).format(TIME_HH_MM)
    "AES-256-GCM • ${status.fileName} ($time)"
  }
  is DriveSyncStatus.Error -> "${status.fileName}: ${status.message}"
}

fun formatApkStatusLine(
  status: ApkUpdateStatus,
  installedVersionName: String,
  lang: AppLanguage = AppLanguage.EN
): String = when (status) {
  ApkUpdateStatus.Unconfigured -> lang.pick(
    "Installed $installedVersionName • GitHub updates not configured",
    "Installiert $installedVersionName • GitHub-Updates nicht konfiguriert"
  )
  ApkUpdateStatus.Checking -> lang.pick("Checking GitHub Releases…", "Prüfe GitHub-Releases…")
  is ApkUpdateStatus.UpToDate -> {
    if (status.lastCheckedEpochMs > 0L) {
      val time = Instant.ofEpochMilli(status.lastCheckedEpochMs).atZone(ZoneId.systemDefault()).format(TIME_HH_MM)
      lang.pick("Up to date (${status.installedVersionName}) • $time", "Aktuell (${status.installedVersionName}) • $time")
    } else {
      lang.pick("Installed ${status.installedVersionName} • Ready to check", "Installiert ${status.installedVersionName} • Bereit zur Prüfung")
    }
  }
  is ApkUpdateStatus.UpdateAvailable -> lang.pick(
    "Update ${status.remoteVersionName} available • Installed ${status.installedVersionName}",
    "Update ${status.remoteVersionName} verfügbar • Installiert ${status.installedVersionName}"
  )
  is ApkUpdateStatus.Downloading -> {
    val pct = status.progressPercent?.let { " $it%" }.orEmpty()
    lang.pick("Downloading ${status.remoteVersionName}…$pct", "Lade ${status.remoteVersionName} herunter…$pct")
  }
  is ApkUpdateStatus.Error -> status.message
}
