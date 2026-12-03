package tw.luitl.noveltranslator.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun AppUpdateSettingsSection(viewModel: AppUpdateViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val isBusy = state.status is UpdateStatus.Checking || state.status is UpdateStatus.Downloading

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("應用程式更新", style = MaterialTheme.typography.titleMedium)
        Text(
            text = "目前版本：v${state.currentVersionName}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("啟動時自動檢查更新", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "開啟 App 時於背景定期檢查 GitHub Releases 新版本。",
                    modifier = Modifier.padding(top = 3.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(
                checked = state.autoCheckUpdates,
                onCheckedChange = viewModel::setAutoCheckUpdates,
            )
        }

        OutlinedTextField(
            value = state.githubTokenDraft,
            onValueChange = viewModel::onGithubTokenDraftChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("GitHub 唯讀 Token（選填）") },
            supportingText = {
                Text(
                    if (state.githubTokenConfigured) {
                        "已以 Android Keystore 加密保存；僅在儲存庫為私人時需要（Fine-grained PAT，權限：Contents: Read-only）。輸入新值可更新。"
                    } else {
                        "選填，僅在儲存庫為私人時需要。請使用僅具「Contents: Read-only」權限的 Fine-grained PAT，將以 Android Keystore 加密儲存。"
                    },
                )
            },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = viewModel::saveGithubToken,
                enabled = state.githubTokenDraft.isNotBlank(),
            ) {
                Text("儲存 Token")
            }
            if (state.githubTokenConfigured) {
                TextButton(onClick = viewModel::clearGithubToken) {
                    Text("清除 Token")
                }
            }
        }

        OutlinedButton(
            onClick = viewModel::checkForUpdatesManual,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state.status is UpdateStatus.Checking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(8.dp))
                Text("正在檢查更新…")
            } else {
                Text("檢查更新")
            }
        }

        when (val status = state.status) {
            UpdateStatus.Idle, UpdateStatus.Checking -> Unit
            is UpdateStatus.UpToDate -> {
                Text(
                    text = "目前已是最新版本（v${status.currentVersion}）。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            is UpdateStatus.Available -> {
                Text(
                    text = "發現新版本：${status.release.tagName}",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (status.release.releaseNotes.isNotBlank()) {
                    Text(
                        text = status.release.releaseNotes,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 4,
                    )
                }
                Button(
                    onClick = { viewModel.downloadAndInstall(status.release) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("下載並安裝 ${status.release.tagName}")
                }
            }
            is UpdateStatus.Downloading -> {
                Text(
                    text = "正在下載 ${status.release.tagName}…",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (status.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { (status.bytesRead.toFloat() / status.totalBytes).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "${Formatter.formatFileSize(context, status.bytesRead)} / ${Formatter.formatFileSize(context, status.totalBytes)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            is UpdateStatus.ReadyToInstall -> {
                if (status.needsInstallPermission) {
                    Text(
                        text = "已下載並通過 SHA-256 驗證。請先允許本應用程式安裝未知來源的應用程式，再繼續安裝。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::requestInstallPermissionSettings) {
                            Text("前往授權")
                        }
                        OutlinedButton(onClick = viewModel::retryInstall) {
                            Text("重試安裝")
                        }
                    }
                } else {
                    Text(
                        text = "已下載並驗證 ${status.release.tagName}。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = viewModel::retryInstall,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("安裝更新")
                    }
                }
            }
            is UpdateStatus.Error -> {
                Text(
                    text = status.message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                status.release?.let { release ->
                    TextButton(onClick = { viewModel.downloadAndInstall(release) }) {
                        Text("重試下載")
                    }
                }
            }
        }
    }
}

@Composable
fun AppUpdatePromptDialog(
    state: AppUpdateUiState,
    onDownloadAndInstall: (tw.luitl.noveltranslator.update.UpdateRelease) -> Unit,
    onRequestInstallPermission: () -> Unit,
    onRetryInstall: () -> Unit,
    onDismiss: () -> Unit,
    onSkipVersion: (String) -> Unit,
) {
    if (!state.showUpdateDialog) return

    val context = LocalContext.current
    val release = when (val status = state.status) {
        is UpdateStatus.Available -> status.release
        is UpdateStatus.Downloading -> status.release
        is UpdateStatus.ReadyToInstall -> status.release
        is UpdateStatus.Error -> status.release
        else -> null
    } ?: return

    val isDownloading = state.status is UpdateStatus.Downloading

    AlertDialog(
        onDismissRequest = { if (!isDownloading) onDismiss() },
        title = { Text("發現新版本 ${release.tagName}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "目前版本：v${state.currentVersionName} → 最新版本：${release.tagName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = release.releaseNotes.ifBlank { "此版本未提供更新說明。" },
                    style = MaterialTheme.typography.bodyMedium,
                )
                when (val status = state.status) {
                    is UpdateStatus.Downloading -> {
                        if (status.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { (status.bytesRead.toFloat() / status.totalBytes).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "${Formatter.formatFileSize(context, status.bytesRead)} / ${Formatter.formatFileSize(context, status.totalBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is UpdateStatus.ReadyToInstall -> {
                        if (status.needsInstallPermission) {
                            Text(
                                text = "已通過 SHA-256 驗證，請先授權安裝未知來源的應用程式。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    is UpdateStatus.Error -> {
                        Text(
                            text = status.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (val status = state.status) {
                is UpdateStatus.ReadyToInstall -> {
                    if (status.needsInstallPermission) {
                        Button(onClick = onRequestInstallPermission) {
                            Text("前往授權")
                        }
                    } else {
                        Button(onClick = onRetryInstall) {
                            Text("安裝更新")
                        }
                    }
                }
                else -> {
                    Button(
                        onClick = { onDownloadAndInstall(release) },
                        enabled = !isDownloading,
                    ) {
                        Text(if (isDownloading) "下載中…" else "下載並安裝")
                    }
                }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = { onSkipVersion(release.tagName) },
                    enabled = !isDownloading,
                ) {
                    Text("略過此版本")
                }
                TextButton(
                    onClick = onDismiss,
                    enabled = !isDownloading,
                ) {
                    Text("稍後再說")
                }
            }
        },
    )
}
