package tw.luitl.noveltranslator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.key
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.luitl.noveltranslator.browser.BrowserDownload
import tw.luitl.noveltranslator.browser.BrowserDownloadManager
import tw.luitl.noveltranslator.browser.BrowserDownloadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadsSheet(
    manager: BrowserDownloadManager,
    onDismiss: () -> Unit,
    onError: (Throwable) -> Unit,
) {
    var downloads by remember { mutableStateOf<List<BrowserDownload>>(emptyList()) }
    var refreshGeneration by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(manager, refreshGeneration) {
        while (true) {
            runCatching { withContext(Dispatchers.IO) { manager.queryDownloads() } }
                .onSuccess {
                    downloads = it
                    loadError = null
                }
                .onFailure { loadError = it.message ?: context.getString(R.string.downloads_load_failed) }
            delay(DOWNLOAD_REFRESH_INTERVAL_MILLIS)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.downloads_title),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(
                    onClick = {
                        manager.openSystemDownloads().onFailure(onError)
                    },
                ) {
                    Text(stringResource(R.string.downloads_system))
                }
            }
            loadError?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (downloads.isEmpty() && loadError == null) {
                Text(
                    text = stringResource(R.string.downloads_empty),
                    modifier = Modifier.padding(vertical = 28.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(downloads, key = BrowserDownload::id) { download ->
                        DownloadRow(
                            download = download,
                            onOpen = {
                                manager.open(download.id).onFailure(onError)
                            },
                            onRemove = {
                                coroutineScope.launch {
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            check(manager.remove(download.id)) {
                                                context.getString(R.string.downloads_missing)
                                            }
                                        }
                                    }.onFailure(onError)
                                    refreshGeneration += 1
                                }
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DownloadRow(
    download: BrowserDownload,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = download.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            val progress = download.totalBytes
                .takeIf { it > 0 }
                ?.let { download.downloadedBytes.toFloat() / it.toFloat() }
                ?.coerceIn(0f, 1f)
            if (progress != null && download.status in setOf(
                    BrowserDownloadStatus.PENDING,
                    BrowserDownloadStatus.RUNNING,
                    BrowserDownloadStatus.PAUSED,
                )
            ) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 9.dp)
                        .height(3.dp)
                        .clip(CircleShape),
                )
            }
            Text(
                text = downloadStatusLabel(download),
                modifier = Modifier.padding(top = 6.dp),
                color = if (download.status == BrowserDownloadStatus.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (download.status == BrowserDownloadStatus.COMPLETE) {
                    TextButton(onClick = onOpen) { Text(stringResource(R.string.action_open)) }
                }
                TextButton(onClick = onRemove) {
                    Text(
                        if (download.status in setOf(
                                BrowserDownloadStatus.PENDING,
                                BrowserDownloadStatus.RUNNING,
                                BrowserDownloadStatus.PAUSED,
                            )
                        ) {
                            stringResource(R.string.action_cancel)
                        } else {
                            stringResource(R.string.action_delete)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun downloadStatusLabel(download: BrowserDownload): String {
    val transferred = formatByteCount(download.downloadedBytes)
    val size = download.totalBytes.takeIf { it > 0 }?.let(::formatByteCount)
    return when (download.status) {
        BrowserDownloadStatus.PENDING ->
            stringResource(R.string.download_status_pending) + size?.let { " · $transferred / $it" }.orEmpty()
        BrowserDownloadStatus.RUNNING ->
            stringResource(R.string.download_status_running) + (size?.let { " · $transferred / $it" } ?: " · $transferred")
        BrowserDownloadStatus.PAUSED ->
            stringResource(R.string.download_status_paused) + size?.let { " · $transferred / $it" }.orEmpty()
        BrowserDownloadStatus.COMPLETE ->
            stringResource(R.string.download_status_complete) + size?.let { " · $it" }.orEmpty()
        BrowserDownloadStatus.FAILED -> stringResource(R.string.download_status_failed, download.reason)
    }
}

private fun formatByteCount(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private const val DOWNLOAD_REFRESH_INTERVAL_MILLIS = 1_000L
