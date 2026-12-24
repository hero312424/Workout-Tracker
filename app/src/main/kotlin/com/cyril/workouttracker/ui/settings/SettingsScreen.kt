package com.cyril.workouttracker.ui.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.AppViewModel
import com.cyril.workouttracker.data.AppSettings
import com.cyril.workouttracker.data.ProgressionSignal
import com.cyril.workouttracker.data.SetLogHelper
import com.cyril.workouttracker.data.formatSecondsShort
import com.cyril.workouttracker.i18n.AppLanguage
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.ui.hr.HeartRateSettingsCard
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private class PersistableCreateVaultContract : ActivityResultContract<String, Uri?>() {
  override fun createIntent(context: Context, input: String): Intent =
    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "application/octet-stream"
      putExtra(Intent.EXTRA_TITLE, input)
      addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
          Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
          Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
      )
    }

  override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
    if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}

private class PersistableOpenDocumentContract(
  private val writable: Boolean
) : ActivityResultContract<Unit, Uri?>() {
  override fun createIntent(context: Context, input: Unit): Intent =
    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "*/*"
      val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
        if (writable) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
      addFlags(flags)
    }

  override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
    if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}

internal data class SettingsDocumentActions(
  val createVault: () -> Unit,
  val openVault: () -> Unit,
  val exportJson: () -> Unit,
  val exportCsv: () -> Unit,
  val shareCsv: () -> Unit,
  val importBackup: () -> Unit
)

internal fun stageCsvExportFile(cacheDir: File, csvText: String): File {
  val exportsDir = File(cacheDir, "exports")
  if (!exportsDir.isDirectory && !exportsDir.mkdirs()) {
    throw IOException("Unable to create CSV export directory.")
  }
  val targetFile = File(exportsDir, "workout_logs.csv")
  val tmpFile = File(exportsDir, "workout_logs.csv.tmp")
  try {
    tmpFile.writeText(csvText, Charsets.UTF_8)
    if (!tmpFile.renameTo(targetFile)) {
      targetFile.writeText(csvText, Charsets.UTF_8)
    }
  } finally {
    if (tmpFile.exists()) tmpFile.delete()
  }
  return targetFile
}

@Composable
private fun rememberSettingsDocumentActions(viewModel: AppViewModel): SettingsDocumentActions {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var isSharingCsv by remember { mutableStateOf(false) }
  val syncController = viewModel.syncController
  val createVaultLauncher = rememberLauncherForActivityResult(PersistableCreateVaultContract()) { uri ->
    if (uri != null) syncController.onCreatedDriveVaultUri(uri)
  }
  val openVaultLauncher = rememberLauncherForActivityResult(PersistableOpenDocumentContract(writable = true)) { uri ->
    if (uri != null) syncController.onOpenedExistingDriveVaultUri(uri)
  }
  val exportJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
    if (uri != null) viewModel.exportJsonToUri(uri)
  }
  val exportCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
    if (uri != null) viewModel.exportCsvToUri(uri)
  }
  val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) syncController.importBackupFromUri(uri)
  }
  return SettingsDocumentActions(
    createVault = { createVaultLauncher.launch("workout_tracker.wtenc") },
    openVault = { openVaultLauncher.launch(Unit) },
    exportJson = { exportJsonLauncher.launch("workout_tracker_backup.json") },
    exportCsv = { exportCsvLauncher.launch("workout_logs.csv") },
    shareCsv = {
      if (!isSharingCsv) {
        isSharingCsv = true
        scope.launch {
          try {
            val file = withContext(Dispatchers.IO) {
              stageCsvExportFile(context.cacheDir, viewModel.buildExportCsv())
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val share = Intent(Intent.ACTION_SEND).apply {
              type = "text/csv"
              putExtra(Intent.EXTRA_SUBJECT, "Workout Tracker Export")
              putExtra(Intent.EXTRA_STREAM, uri)
              clipData = ClipData.newRawUri("workout_logs.csv", uri)
              addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val lang = viewModel.appState.value.settings.appLanguage
            context.startActivity(Intent.createChooser(share, lang.pick("Share Workout CSV", "Workout-CSV teilen")))
          } catch (err: CancellationException) {
            throw err
          } catch (_: Throwable) {
            val lang = viewModel.appState.value.settings.appLanguage
            viewModel.postMessage(lang.pick("Unable to share CSV file. Use CSV export instead.", "CSV-Datei konnte nicht geteilt werden. Nutze stattdessen den CSV-Export."))
          } finally {
            isSharingCsv = false
          }
        }
      }
    },
    importBackup = { importBackupLauncher.launch(arrayOf("*/*")) }
  )
}

@Composable
fun SettingsScreen(viewModel: AppViewModel, onInstallApkUpdate: () -> Unit = {}) {
  val appState by viewModel.appState.collectAsState()
  val syncController = viewModel.syncController
  val backupImport by syncController.backupImportState.collectAsState()
  val actions = rememberSettingsDocumentActions(viewModel)

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    item { Text(tr("Settings", "Einstellungen"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp)) }
    item { LanguageSettingsCard(appState.settings.appLanguage, viewModel::updateLanguage) }
    item {
      AutoProgressionSettingsCard(
        settings = appState.settings,
        onUpdateProgressionSteps = viewModel::updateProgressionSteps,
        onUpdateNormalRestSec = viewModel::updateNormalRestSec,
        onUpdateDefaultStrengthSignal = viewModel::updateDefaultStrengthProgressionSignal
      )
    }
    item { HeartRateSettingsCard(appState.settings.maxHrBpm, viewModel::updateMaxHrBpm) }
    item { DriveVaultSyncCard(syncController = syncController, documentActions = actions) }
    item {
      ApkUpdateSettingsCard(
        syncController = syncController,
        onInstallApkUpdate = onInstallApkUpdate
      )
    }
  }

  backupImport.pendingUri?.let { pendingUri ->
    key(pendingUri) {
      BackupPassphraseDialog(
        wrongKey = backupImport.wrongKey,
        triedBoundKey = backupImport.triedBoundKey,
        isImporting = backupImport.isImporting,
        onDismiss = syncController::dismissBackupImportDialog,
        onSubmit = syncController::submitBackupImportPassphrase
      )
    }
  }
}

@Composable
private fun LanguageSettingsCard(
  selected: AppLanguage,
  onSelect: (AppLanguage) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(tr("Language", "Sprache"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
      Text(
        text = tr("Switch app language immediately without interrupting active workouts or timers.", "App-Sprache sofort wechseln, ohne aktive Workouts oder Timer zu unterbrechen."),
        style = MaterialTheme.typography.bodySmall,
        color = cs.onSurfaceVariant
      )
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(AppLanguage.EN to "English", AppLanguage.DE to "Deutsch").forEach { (lang, label) ->
          FilterChip(
            selected = selected == lang,
            onClick = { onSelect(lang) },
            label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
            shape = CircleShape
          )
        }
      }
    }
  }
}

@Composable
private fun AutoProgressionSettingsCard(
  settings: AppSettings,
  onUpdateProgressionSteps: (Double, Int) -> Unit,
  onUpdateNormalRestSec: (Int) -> Unit,
  onUpdateDefaultStrengthSignal: (ProgressionSignal) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var weightStepUi by remember { mutableFloatStateOf(settings.weightStepKg.toFloat().coerceIn(0.5f, 10.0f)) }
  var repStepUi by remember { mutableFloatStateOf(settings.repStep.toFloat().coerceIn(1f, 5f)) }
  var normalRestSecUi by remember { mutableFloatStateOf(AppSettings.clampNormalRestSec(settings.normalRestSec).toFloat()) }

  LaunchedEffect(settings.weightStepKg, settings.repStep, settings.normalRestSec) {
    weightStepUi = settings.weightStepKg.toFloat().coerceIn(0.5f, 10.0f)
    repStepUi = settings.repStep.toFloat().coerceIn(1f, 5f)
    normalRestSecUi = AppSettings.clampNormalRestSec(settings.normalRestSec).toFloat()
  }

  val snappedWeightLabel = SetLogHelper.formatKg((weightStepUi * 4f).roundToInt() / 4.0)
  val snappedRepInt = repStepUi.roundToInt().coerceIn(1, 5)

  Surface(color = cs.surfaceContainerLow, shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(tr("Auto-Progression (+ / −)", "Auto-Progression (+ / −)"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
      Text(
        text = tr(
          "When a Strength exercise is logged with + or −, the next session automatically steps weight (weighted lifts) or reps (bodyweight lifts).",
          "Wenn eine Kraftübung mit + oder − gespeichert wird, passt die nächste Einheit Gewicht (Zusatzgewicht) oder Wiederholungen (Eigengewicht) automatisch an."
        ),
        style = MaterialTheme.typography.bodySmall,
        color = cs.onSurfaceVariant
      )
      SliderValueHeader(tr("Weight Step (+ / −)", "Gewichtsschritt (+ / −)"), "±$snappedWeightLabel kg")
      Slider(
        value = weightStepUi,
        onValueChange = { weightStepUi = it },
        onValueChangeFinished = { onUpdateProgressionSteps(weightStepUi.toDouble(), repStepUi.roundToInt()) },
        valueRange = 0.5f..10.0f,
        steps = 37
      )
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(0.5, 1.25, 2.5, 5.0).forEach { option ->
          FilterChip(
            selected = abs(settings.weightStepKg - option) < 0.01,
            onClick = {
              weightStepUi = option.toFloat()
              onUpdateProgressionSteps(option, repStepUi.roundToInt())
            },
            label = { Text("${SetLogHelper.formatKg(option)} kg", fontSize = 11.sp) },
            shape = CircleShape
          )
        }
      }
      HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
      val repUnit = if (snappedRepInt == 1) tr("rep", "Wdh.") else tr("reps", "Wdh.")
      SliderValueHeader(tr("Bodyweight Rep Step (no weight)", "Wdh.-Schritt (Eigengewicht)"), "±$snappedRepInt $repUnit")
      Slider(
        value = repStepUi,
        onValueChange = { repStepUi = it },
        onValueChangeFinished = { onUpdateProgressionSteps(weightStepUi.toDouble(), repStepUi.roundToInt()) },
        valueRange = 1f..5f,
        steps = 3
      )
      HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
      DefaultRestDurationSection(
        normalRestSecUi = normalRestSecUi,
        persistedRestSec = settings.normalRestSec,
        onSliderChange = { normalRestSecUi = it },
        onCommitRestSec = { snapped ->
          normalRestSecUi = snapped.toFloat()
          onUpdateNormalRestSec(snapped)
        }
      )
      HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
      DefaultStrengthSignalSection(settings.defaultStrengthProgressionSignal, onUpdateDefaultStrengthSignal)
    }
  }
}

@Composable
private fun DefaultStrengthSignalSection(
  selected: ProgressionSignal,
  onSelect: (ProgressionSignal) -> Unit
) {
  Text(
    text = tr("Default Next Session (Strength)", "Standard nächste Einheit (Kraft)"),
    style = MaterialTheme.typography.labelLarge
  )
  val currentDefault = AppSettings.clampDefaultStrengthProgressionSignal(selected)
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    listOf(
      ProgressionSignal.EQUAL to tr("= Same", "= Gleich"),
      ProgressionSignal.PLUS to tr("+ More", "+ Mehr")
    ).forEach { (signal, label) ->
      FilterChip(
        selected = currentDefault == signal,
        onClick = { onSelect(signal) },
        label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
        shape = CircleShape
      )
    }
  }
}

@Composable
private fun DefaultRestDurationSection(
  normalRestSecUi: Float,
  persistedRestSec: Int,
  onSliderChange: (Float) -> Unit,
  onCommitRestSec: (Int) -> Unit
) {
  val snappedRestSec = AppSettings.clampNormalRestSec((normalRestSecUi / 15f).roundToInt() * 15)
  SliderValueHeader(tr("Default Strength Rest", "Standard-Satzpause (Kraft)"), formatSecondsShort(snappedRestSec))
  Slider(
    value = normalRestSecUi,
    onValueChange = onSliderChange,
    onValueChangeFinished = {
      onCommitRestSec(AppSettings.clampNormalRestSec((normalRestSecUi / 15f).roundToInt() * 15))
    },
    valueRange = AppSettings.MIN_NORMAL_REST_SEC.toFloat()..AppSettings.MAX_NORMAL_REST_SEC.toFloat(),
    steps = 11
  )
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    listOf(60, 90, 120, 180, 240).forEach { optionSec ->
      FilterChip(
        selected = AppSettings.clampNormalRestSec(persistedRestSec) == optionSec,
        onClick = { onCommitRestSec(optionSec) },
        label = { Text(formatSecondsShort(optionSec), fontSize = 11.sp) },
        shape = CircleShape
      )
    }
  }
}

@Composable
private fun SliderValueHeader(label: String, valueText: String) {
  val cs = MaterialTheme.colorScheme
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Text(valueText, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = cs.primary)
  }
}
