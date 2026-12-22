package com.cyril.workouttracker.ui.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cyril.workouttracker.BackupImportUiState
import com.cyril.workouttracker.VaultAndApkSyncController
import com.cyril.workouttracker.data.ApkUpdateStatus
import com.cyril.workouttracker.data.DriveSyncStatus
import com.cyril.workouttracker.data.DriveVaultConfig
import com.cyril.workouttracker.i18n.LocalAppLanguage
import com.cyril.workouttracker.i18n.formatApkStatusLine
import com.cyril.workouttracker.i18n.formatDriveStatusLine
import com.cyril.workouttracker.i18n.tr
import com.cyril.workouttracker.ui.theme.AppIcons

@Composable
internal fun DriveVaultSyncCard(
  syncController: VaultAndApkSyncController,
  documentActions: SettingsDocumentActions
) {
  val cs = MaterialTheme.colorScheme
  val vaultCfg by syncController.vaultConfig.collectAsState()
  val syncStatus by syncController.syncStatus.collectAsState()
  val backupImport by syncController.backupImportState.collectAsState()
  var showDriveVaultPanel by remember { mutableStateOf(false) }

  Surface(
    color = cs.surfaceContainerLow,
    shape = RoundedCornerShape(24.dp),
    modifier = Modifier.fillMaxWidth()
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
          Icon(AppIcons.Lock, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Column {
            Text(tr("Encrypted Google Drive Sync", "Verschlüsselter Google-Drive-Sync"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
              text = formatDriveStatusLine(syncStatus, LocalAppLanguage.current),
              style = MaterialTheme.typography.bodySmall,
              color = if (syncStatus is DriveSyncStatus.Synced) cs.primary else cs.onSurfaceVariant
            )
          }
        }
        FilledTonalButton(
          onClick = { showDriveVaultPanel = !showDriveVaultPanel },
          shape = CircleShape,
          contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
          modifier = Modifier.height(34.dp)
        ) {
          Text(if (showDriveVaultPanel) tr("Done", "Fertig") else tr("Configure", "Einrichten"), fontSize = 12.sp)
        }
      }

      AnimatedVisibility(visible = showDriveVaultPanel) {
        DriveVaultConfigPanel(
          vaultCfg = vaultCfg,
          syncStatus = syncStatus,
          initialKey = remember(showDriveVaultPanel) { syncController.readStoredEncryptionKey().orEmpty() },
          onGenerateKey = syncController::generateRandomKey,
          onSaveKey = syncController::saveEncryptionKey,
          onCreateInDrive = documentActions.createVault,
          onOpenExistingInDrive = documentActions.openVault,
          onSyncNow = syncController::triggerDriveVaultSync,
          onUnlink = syncController::unlinkDriveVault,
          onCopiedKey = syncController::notifyEncryptionKeyCopied
        )
      }

      BackupExportActionsRow(
        backupImport = backupImport,
        onExportJson = documentActions.exportJson,
        onExportCsv = documentActions.exportCsv,
        onShareCsv = documentActions.shareCsv,
        onImportBackup = documentActions.importBackup
      )
    }
  }
}

@Composable
private fun BackupExportActionsRow(
  backupImport: BackupImportUiState,
  onExportJson: () -> Unit,
  onExportCsv: () -> Unit,
  onShareCsv: () -> Unit,
  onImportBackup: () -> Unit
) {
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = onExportJson, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text("JSON", fontSize = 12.sp)
    }
    OutlinedButton(onClick = onExportCsv, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text("CSV", fontSize = 12.sp)
    }
    OutlinedButton(onClick = onShareCsv, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text(tr("Share", "Teilen"), fontSize = 12.sp)
    }
  }
  FilledTonalButton(
    onClick = onImportBackup,
    enabled = !backupImport.isImporting,
    modifier = Modifier.fillMaxWidth(),
    shape = CircleShape
  ) {
    Text(
      text = if (backupImport.isImporting && backupImport.pendingUri == null) {
        tr("Importing Backup…", "Importiere Backup…")
      } else {
        tr("Import Backup (.wtenc / .json)", "Backup importieren (.wtenc / .json)")
      },
      fontSize = 12.sp,
      fontWeight = FontWeight.SemiBold
    )
  }
}

@Composable
internal fun ApkUpdateSettingsCard(
  syncController: VaultAndApkSyncController,
  onInstallApkUpdate: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  val apkStatus by syncController.apkUpdateStatus.collectAsState()
  val installedVersionName = syncController.installedVersionName
  val isConfigured = syncController.isApkUpdateConfigured
  val isBusy = apkStatus is ApkUpdateStatus.Checking || apkStatus is ApkUpdateStatus.Downloading
  Surface(
    color = cs.surfaceContainerLow,
    shape = RoundedCornerShape(24.dp),
    modifier = Modifier.fillMaxWidth()
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.Download, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(tr("App Updates (GitHub)", "App-Updates (GitHub)"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
          Text(
            text = formatApkStatusLine(apkStatus, installedVersionName, LocalAppLanguage.current),
            style = MaterialTheme.typography.bodySmall,
            color = when (apkStatus) {
              is ApkUpdateStatus.UpdateAvailable, is ApkUpdateStatus.Downloading -> cs.primary
              is ApkUpdateStatus.Error -> cs.error
              else -> cs.onSurfaceVariant
            }
          )
        }
      }

      if (!isConfigured) {
        Text(
          text = tr("GitHub release updates are not configured in this build.", "GitHub-Release-Updates sind in diesem Build nicht konfiguriert."),
          style = MaterialTheme.typography.bodySmall,
          color = cs.onSurfaceVariant
        )
      } else {
        val available = apkStatus as? ApkUpdateStatus.UpdateAvailable
        val downloading = apkStatus as? ApkUpdateStatus.Downloading
        if (available != null || downloading != null) {
          Button(
            onClick = onInstallApkUpdate,
            enabled = downloading == null,
            modifier = Modifier.fillMaxWidth(),
            shape = CircleShape
          ) {
            val label = when {
              downloading != null -> {
                val pct = downloading.progressPercent?.let { " ($it%)" }.orEmpty()
                tr("Downloading ${downloading.remoteVersionName}…$pct", "Lade ${downloading.remoteVersionName} herunter…$pct")
              }
              available != null -> tr("Download & Update (${available.remoteVersionName})", "Herunterladen & aktualisieren (${available.remoteVersionName})")
              else -> tr("Update", "Aktualisieren")
            }
            Text(label, fontWeight = FontWeight.Bold)
          }
        }
        FilledTonalButton(
          onClick = syncController::triggerManualApkUpdateCheck,
          enabled = !isBusy,
          modifier = Modifier.fillMaxWidth(),
          shape = CircleShape
        ) {
          Text(if (apkStatus is ApkUpdateStatus.Checking) tr("Checking…", "Prüfe…") else tr("Check Now", "Jetzt prüfen"), fontSize = 12.sp)
        }
      }
    }
  }
}

@Composable
internal fun BackupPassphraseDialog(
  wrongKey: Boolean,
  triedBoundKey: Boolean,
  isImporting: Boolean,
  onDismiss: () -> Unit,
  onSubmit: (String) -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var keyInput by remember { mutableStateOf("") }
  var revealKey by remember { mutableStateOf(false) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Text(tr("Decrypt Backup (.wtenc)", "Backup entschlüsseln (.wtenc)"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = if (triedBoundKey && !wrongKey) {
            tr(
              "Your saved Drive Vault key didn't unlock this file. Enter the one-time key for this backup.",
              "Dein gespeicherter Drive-Tresor-Schlüssel konnte diese Datei nicht öffnen. Gib den Schlüssel für dieses Backup ein."
            )
          } else {
            tr(
              "Enter the encryption key for this backup. Your saved Drive Vault key will not be changed.",
              "Gib den Schlüssel für dieses Backup ein. Dein gespeicherter Drive-Tresor-Schlüssel bleibt unverändert."
            )
          },
          style = MaterialTheme.typography.bodySmall,
          color = cs.onSurfaceVariant
        )
        OutlinedTextField(
          value = keyInput,
          onValueChange = { keyInput = it },
          label = { Text(tr("Backup Encryption Key", "Backup-Schlüssel")) },
          singleLine = true,
          enabled = !isImporting,
          isError = wrongKey,
          visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
          shape = RoundedCornerShape(12.dp),
          trailingIcon = {
            TextButton(onClick = { revealKey = !revealKey }) {
              Text(if (revealKey) tr("Hide", "Verbergen") else tr("Show", "Anzeigen"), fontSize = 11.sp)
            }
          },
          supportingText = if (wrongKey) {
            { Text(tr("Wrong key — try again", "Falscher Schlüssel — erneut versuchen"), color = cs.error) }
          } else null,
          modifier = Modifier.fillMaxWidth()
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onSubmit(keyInput) },
        enabled = keyInput.trim().isNotEmpty() && !isImporting,
        shape = CircleShape
      ) {
        Text(if (isImporting) tr("Decrypting…", "Entschlüssele…") else tr("Import", "Importieren"))
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(tr("Cancel", "Abbrechen")) }
    }
  )
}

@Composable
private fun DriveVaultConfigPanel(
  vaultCfg: DriveVaultConfig,
  syncStatus: DriveSyncStatus,
  initialKey: String,
  onGenerateKey: () -> String,
  onSaveKey: (String) -> Unit,
  onCreateInDrive: () -> Unit,
  onOpenExistingInDrive: () -> Unit,
  onSyncNow: () -> Unit,
  onUnlink: () -> Unit,
  onCopiedKey: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  var keyInput by remember(initialKey) { mutableStateOf(initialKey) }
  var revealKey by remember { mutableStateOf(false) }

  Surface(
    color = cs.surfaceContainerHigh,
    shape = RoundedCornerShape(18.dp),
    modifier = Modifier.fillMaxWidth()
  ) {
    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      VaultKeySection(
        keyInput = keyInput,
        revealKey = revealKey,
        onKeyChange = { keyInput = it },
        onToggleReveal = { revealKey = !revealKey },
        onGenerateKey = {
          keyInput = onGenerateKey()
          revealKey = true
        },
        onSaveKey = { onSaveKey(keyInput) },
        onCopiedKey = onCopiedKey
      )
      HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
      val autoSaveEditedKey = {
        val trimmed = keyInput.trim()
        if (trimmed.length >= 4 && (!vaultCfg.hasKey || (!vaultCfg.hasUri && trimmed != initialKey.trim()))) {
          onSaveKey(keyInput)
        }
      }
      VaultDriveFileSection(
        vaultCfg = vaultCfg,
        syncStatus = syncStatus,
        onCreateInDrive = {
          autoSaveEditedKey()
          onCreateInDrive()
        },
        onOpenExistingInDrive = {
          autoSaveEditedKey()
          onOpenExistingInDrive()
        },
        onSyncNow = onSyncNow,
        onUnlink = onUnlink
      )
    }
  }
}

@Composable
private fun VaultKeySection(
  keyInput: String,
  revealKey: Boolean,
  onKeyChange: (String) -> Unit,
  onToggleReveal: () -> Unit,
  onGenerateKey: () -> Unit,
  onSaveKey: () -> Unit,
  onCopiedKey: () -> Unit
) {
  val context = LocalContext.current
  val cs = MaterialTheme.colorScheme

  Text(tr("1. Choose Your Encryption Key (AES-256-GCM)", "1. Schlüssel festlegen (AES-256-GCM)"), style = MaterialTheme.typography.labelLarge, color = cs.primary)
  OutlinedTextField(
    value = keyInput,
    onValueChange = onKeyChange,
    label = { Text(tr("Passphrase or Secret Key", "Passphrase oder geheimer Schlüssel")) },
    singleLine = true,
    visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
    shape = RoundedCornerShape(12.dp),
    trailingIcon = {
      TextButton(onClick = onToggleReveal) {
        Text(if (revealKey) tr("Hide", "Verbergen") else tr("Show", "Anzeigen"), fontSize = 11.sp)
      }
    },
    modifier = Modifier.fillMaxWidth()
  )
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    FilledTonalButton(onClick = onGenerateKey, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text(tr("Generate", "Erzeugen"), fontSize = 12.sp)
    }
    if (keyInput.isNotBlank()) {
      OutlinedButton(
        onClick = {
          val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
          val clip = ClipData.newPlainText("Workout Vault Key", keyInput).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
              }
            }
          }
          cm.setPrimaryClip(clip)
          onCopiedKey()
        },
        modifier = Modifier.weight(0.8f),
        shape = CircleShape
      ) {
        Text(tr("Copy", "Kopieren"), fontSize = 12.sp)
      }
    }
    Button(
      onClick = onSaveKey,
      enabled = keyInput.trim().length >= 4,
      modifier = Modifier.weight(1f),
      shape = CircleShape
    ) {
      Text(tr("Save Key", "Speichern"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
  }
}

@Composable
private fun VaultDriveFileSection(
  vaultCfg: DriveVaultConfig,
  syncStatus: DriveSyncStatus,
  onCreateInDrive: () -> Unit,
  onOpenExistingInDrive: () -> Unit,
  onSyncNow: () -> Unit,
  onUnlink: () -> Unit
) {
  val cs = MaterialTheme.colorScheme
  Text(tr("2. Select Google Drive Folder / File", "2. Google-Drive-Ordner / -Datei wählen"), style = MaterialTheme.typography.labelLarge, color = cs.primary)
  Text(
    text = tr(
      "Navigate to any folder inside Google Drive in Android's picker to create or link your encrypted .wtenc database.",
      "Wähle im Android-Dateiauswahldialog einen Ordner in Google Drive, um deine verschlüsselte .wtenc-Datenbank anzulegen oder zu verknüpfen."
    ),
    style = MaterialTheme.typography.bodySmall,
    color = cs.onSurfaceVariant
  )
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Button(onClick = onCreateInDrive, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text(tr("New in Drive", "Neu in Drive"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
    FilledTonalButton(onClick = onOpenExistingInDrive, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text(tr("Open Existing", "Vorhandene öffnen"), fontSize = 12.sp)
    }
  }
  if (vaultCfg.hasUri) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FilledTonalButton(
        onClick = onSyncNow,
        enabled = syncStatus !is DriveSyncStatus.Syncing,
        modifier = Modifier.weight(1f),
        shape = CircleShape
      ) {
        Text(tr("Sync Now", "Jetzt syncen"), fontSize = 12.sp)
      }
      TextButton(onClick = onUnlink, modifier = Modifier.weight(0.8f)) {
        Text(tr("Unlink File", "Datei trennen"), fontSize = 12.sp, color = cs.error)
      }
    }
  }
}
