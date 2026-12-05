package tw.luitl.noveltranslator.ui

import android.text.format.Formatter
import tw.luitl.noveltranslator.R
import androidx.compose.ui.res.stringResource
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
        Text(stringResource(R.string.update_title), style = MaterialTheme.typography.titleMedium)
        Text(
            text = stringResource(R.string.update_current_version, state.currentVersionName),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.update_auto_check), style = MaterialTheme.typography.titleSmall)
                Text(
                    text = stringResource(R.string.update_auto_check_summary),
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
            label = { Text(stringResource(R.string.update_github_token)) },
            supportingText = {
                Text(
                    if (state.githubTokenConfigured) {
                        stringResource(R.string.update_github_token_stored)
                    } else {
                        stringResource(R.string.update_github_token_new)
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
                Text(stringResource(R.string.update_save_token))
            }
            if (state.githubTokenConfigured) {
                TextButton(onClick = viewModel::clearGithubToken) {
                    Text(stringResource(R.string.update_clear_token))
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
                Text(stringResource(R.string.update_checking))
            } else {
                Text(stringResource(R.string.update_check))
            }
        }

        when (val status = state.status) {
            UpdateStatus.Idle, UpdateStatus.Checking -> Unit
            is UpdateStatus.UpToDate -> {
                Text(
                    text = stringResource(R.string.update_up_to_date, status.currentVersion),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            is UpdateStatus.Available -> {
                Text(
                    text = stringResource(R.string.update_found, status.release.tagName),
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
                    Text(stringResource(R.string.update_download_and_install_version, status.release.tagName))
                }
            }
            is UpdateStatus.Downloading -> {
                Text(
                    text = stringResource(R.string.update_downloading_version, status.release.tagName),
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
                        text = stringResource(R.string.update_install_permission_needed),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = viewModel::requestInstallPermissionSettings) {
                            Text(stringResource(R.string.update_grant_permission))
                        }
                        OutlinedButton(onClick = viewModel::retryInstall) {
                            Text(stringResource(R.string.update_retry_install))
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.update_downloaded_verified, status.release.tagName),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = viewModel::retryInstall,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.update_install))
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
                        Text(stringResource(R.string.update_retry_download))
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
        title = { Text(stringResource(R.string.update_found_short, release.tagName)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.update_version_change, state.currentVersionName, release.tagName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = release.releaseNotes.ifBlank { stringResource(R.string.update_no_notes) },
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
                                text = stringResource(R.string.update_verified_permission_needed),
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
                            Text(stringResource(R.string.update_grant_permission))
                        }
                    } else {
                        Button(onClick = onRetryInstall) {
                            Text(stringResource(R.string.update_install))
                        }
                    }
                }
                else -> {
                    Button(
                        onClick = { onDownloadAndInstall(release) },
                        enabled = !isDownloading,
                    ) {
                        Text(if (isDownloading) stringResource(R.string.update_downloading) else stringResource(R.string.update_download_and_install))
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
                    Text(stringResource(R.string.update_skip_version))
                }
                TextButton(
                    onClick = onDismiss,
                    enabled = !isDownloading,
                ) {
                    Text(stringResource(R.string.update_later))
                }
            }
        },
    )
}
