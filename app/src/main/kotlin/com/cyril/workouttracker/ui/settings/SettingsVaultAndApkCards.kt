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
import com.cyril.workouttracker.ui.theme.AppIcons
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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
            Text("Encrypted Google Drive Sync", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
              text = formatDriveStatusLine(syncStatus),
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
          Text(if (showDriveVaultPanel) "Done" else "Configure", fontSize = 12.sp)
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
      Text("Share", fontSize = 12.sp)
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
        "Importing Backup…"
      } else {
        "Import Backup (.wtenc / .json)"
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
          Text("App Updates (GitHub)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
          Text(
            text = formatApkStatusLine(apkStatus, installedVersionName),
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
          text = "GitHub release updates are not configured in this build.",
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
                "Downloading ${downloading.remoteVersionName}…$pct"
              }
              available != null -> "Download & Update (${available.remoteVersionName})"
              else -> "Update"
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
          Text(if (apkStatus is ApkUpdateStatus.Checking) "Checking…" else "Check Now", fontSize = 12.sp)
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
      Text("Decrypt Backup (.wtenc)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = if (triedBoundKey && !wrongKey) {
            "Your saved Drive Vault key didn't unlock this file. Enter the one-time key for this backup."
          } else {
            "Enter the encryption key for this backup. Your saved Drive Vault key will not be changed."
          },
          style = MaterialTheme.typography.bodySmall,
          color = cs.onSurfaceVariant
        )
        OutlinedTextField(
          value = keyInput,
          onValueChange = { keyInput = it },
          label = { Text("Backup Encryption Key") },
          singleLine = true,
          enabled = !isImporting,
          isError = wrongKey,
          visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
          shape = RoundedCornerShape(12.dp),
          trailingIcon = {
            TextButton(onClick = { revealKey = !revealKey }) {
              Text(if (revealKey) "Hide" else "Show", fontSize = 11.sp)
            }
          },
          supportingText = if (wrongKey) {
            { Text("Wrong key — try again", color = cs.error) }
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
        Text(if (isImporting) "Decrypting…" else "Import")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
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

  Text("1. Choose Your Encryption Key (AES-256-GCM)", style = MaterialTheme.typography.labelLarge, color = cs.primary)
  OutlinedTextField(
    value = keyInput,
    onValueChange = onKeyChange,
    label = { Text("Passphrase or Secret Key") },
    singleLine = true,
    visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
    shape = RoundedCornerShape(12.dp),
    trailingIcon = {
      TextButton(onClick = onToggleReveal) {
        Text(if (revealKey) "Hide" else "Show", fontSize = 11.sp)
      }
    },
    modifier = Modifier.fillMaxWidth()
  )
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    FilledTonalButton(onClick = onGenerateKey, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text("Generate", fontSize = 12.sp)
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
        Text("Copy", fontSize = 12.sp)
      }
    }
    Button(
      onClick = onSaveKey,
      enabled = keyInput.trim().length >= 4,
      modifier = Modifier.weight(1f),
      shape = CircleShape
    ) {
      Text("Save Key", fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
  Text("2. Select Google Drive Folder / File", style = MaterialTheme.typography.labelLarge, color = cs.primary)
  Text(
    text = "Navigate to any folder inside Google Drive in Android's picker to create or link your encrypted .wtenc database.",
    style = MaterialTheme.typography.bodySmall,
    color = cs.onSurfaceVariant
  )
  Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Button(onClick = onCreateInDrive, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text("New in Drive", fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
    FilledTonalButton(onClick = onOpenExistingInDrive, modifier = Modifier.weight(1f), shape = CircleShape) {
      Text("Open Existing", fontSize = 12.sp)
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
        Text("Sync Now", fontSize = 12.sp)
      }
      TextButton(onClick = onUnlink, modifier = Modifier.weight(0.8f)) {
        Text("Unlink File", fontSize = 12.sp, color = cs.error)
      }
    }
  }
}

private fun formatApkStatusLine(
  status: ApkUpdateStatus,
  installedVersionName: String
): String = when (status) {
  ApkUpdateStatus.Unconfigured -> "Installed $installedVersionName • GitHub updates not configured"
  ApkUpdateStatus.Checking -> "Checking GitHub Releases…"
  is ApkUpdateStatus.UpToDate -> {
    if (status.lastCheckedEpochMs > 0L) {
      val time = Instant.ofEpochMilli(status.lastCheckedEpochMs)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm"))
      "Up to date (${status.installedVersionName}) • $time"
    } else {
      "Installed ${status.installedVersionName} • Ready to check"
    }
  }
  is ApkUpdateStatus.UpdateAvailable -> "Update ${status.remoteVersionName} available • Installed ${status.installedVersionName}"
  is ApkUpdateStatus.Downloading -> {
    val pct = status.progressPercent?.let { " $it%" }.orEmpty()
    "Downloading ${status.remoteVersionName}…$pct"
  }
  is ApkUpdateStatus.Error -> status.message
}

private fun formatDriveStatusLine(status: DriveSyncStatus): String = when (status) {
  DriveSyncStatus.Unconfigured -> "Local only • Choose your key & Google Drive folder"
  DriveSyncStatus.KeySetAwaitingFile -> "Key sealed • Pick a Google Drive folder next"
  is DriveSyncStatus.FileLinkedAwaitingKey -> "Linked ${status.fileName} • Set encryption key"
  is DriveSyncStatus.Syncing -> "Encrypting & syncing ${status.fileName}…"
  is DriveSyncStatus.Synced -> {
    val time = Instant.ofEpochMilli(status.lastSyncedEpochMs)
      .atZone(ZoneId.systemDefault())
      .format(DateTimeFormatter.ofPattern("HH:mm"))
    "AES-256-GCM • ${status.fileName} ($time)"
  }
  is DriveSyncStatus.Error -> "${status.fileName}: ${status.message}"
}
