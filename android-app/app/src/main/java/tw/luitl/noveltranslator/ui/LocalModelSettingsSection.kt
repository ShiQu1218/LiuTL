package tw.luitl.noveltranslator.ui

import android.text.format.Formatter
import tw.luitl.noveltranslator.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle

@Composable
fun LocalModelSettingsSection(viewModel: LocalModelViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.observeVisible() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.local_model_title), style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = state.repo,
            onValueChange = viewModel::onRepoChanged,
            label = { Text("Hugging Face repo") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = viewModel::listFiles, enabled = !state.busy) {
            Text(if (state.busy) stringResource(R.string.local_model_busy) else stringResource(R.string.local_model_list_files))
        }
        state.files.forEach { file ->
            Column {
                Text(file.path)
                Text(Formatter.formatFileSize(context, file.size))
                if (file.path == "LFM3-1.7B-Uncensored-AD-Q4_K_M.gguf") Text(stringResource(R.string.local_model_recommended))
                val installed = state.settings.installed.any { it.model.repo == file.repo && it.model.path == file.path }
                val pending = state.settings.pending.any { it.model.repo == file.repo && it.model.path == file.path }
                TextButton(onClick = { viewModel.download(file) }, enabled = !installed && !pending && !state.busy) {
                    Text(if (installed) stringResource(R.string.local_model_installed) else if (pending) stringResource(R.string.local_model_downloading) else stringResource(R.string.action_download))
                }
            }
        }
        state.settings.pending.forEach { pending ->
            Column {
                Text(pending.model.path)
                val progress = state.progress.firstOrNull { it.downloadId == pending.downloadId }
                val error = pending.error ?: progress?.error
                if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                } else if (progress != null && progress.totalBytes > 0) {
                    LinearProgressIndicator(
                        progress = { (progress.downloadedBytes.toFloat() / progress.totalBytes).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("${Formatter.formatFileSize(context, progress.downloadedBytes)} / ${Formatter.formatFileSize(context, progress.totalBytes)}")
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                TextButton(onClick = { viewModel.cancelDownload(pending.downloadId) }, enabled = !state.busy) {
                    Text(if (error == null) stringResource(R.string.local_model_cancel_download) else stringResource(R.string.local_model_remove_download))
                }
            }
        }
        Text(stringResource(R.string.local_model_installed_models), style = MaterialTheme.typography.titleSmall)
        state.settings.installed.forEach { model ->
            Column {
                Text(model.model.path)
                Text(model.model.repo, style = MaterialTheme.typography.bodySmall)
                val active = model.path == state.settings.activePath
                Row {
                    TextButton(onClick = { viewModel.activate(model) }, enabled = !active && !state.busy) {
                        Text(if (active) stringResource(R.string.local_model_in_use) else stringResource(R.string.local_model_use))
                    }
                    TextButton(onClick = { viewModel.requestDelete(model) }, enabled = !state.busy) { Text(stringResource(R.string.action_delete)) }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.local_model_gpu), modifier = Modifier.weight(1f))
            Switch(checked = state.settings.useGpu, onCheckedChange = viewModel::setUseGpu, enabled = !state.busy)
        }
        state.stats?.let { stats ->
            Text(stringResource(R.string.local_model_speed, stats.promptTokensPerSec, stats.genTokensPerSec))
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    state.deleteConfirmation?.let { model ->
        AlertDialog(
            onDismissRequest = { viewModel.requestDelete(null) },
            title = { Text(stringResource(R.string.local_model_delete_title)) },
            text = { Text(stringResource(R.string.local_model_delete_message, model.model.path)) },
            confirmButton = { TextButton(onClick = viewModel::confirmDelete) { Text(stringResource(R.string.action_delete)) } },
            dismissButton = { TextButton(onClick = { viewModel.requestDelete(null) }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
