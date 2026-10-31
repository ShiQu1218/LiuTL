package tw.luitl.noveltranslator.browser

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import tw.luitl.noveltranslator.web.WebDownloadRequest
import java.io.File

enum class BrowserDownloadStatus {
    PENDING,
    RUNNING,
    PAUSED,
    COMPLETE,
    FAILED,
}

data class BrowserDownload(
    val id: Long,
    val title: String,
    val status: BrowserDownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val mimeType: String?,
    val localUri: String?,
    val reason: Int,
    val lastModifiedEpochMillis: Long,
)

class BrowserDownloadManager(context: Context) {
    private val appContext = context.applicationContext
    private val downloadManager = appContext.getSystemService(DownloadManager::class.java)
    private val modelsPath = appContext.getExternalFilesDir("models")?.absolutePath

    @Suppress("DEPRECATION")
    fun enqueue(download: WebDownloadRequest): Long {
        val uri = requireHttpUri(download.url)
        val fileName = uniquePublicDownloadName(
            suggestedDownloadFileName(
                download.url,
                download.contentDisposition,
                download.mimeType,
                download.suggestedFileName,
            ),
        )
        val request = DownloadManager.Request(uri)
            .setTitle(fileName)
            .setDescription(uri.host.orEmpty())
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED,
            )
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)

        download.mimeType?.takeIf(String::isNotBlank)?.let(request::setMimeType)
        download.userAgent?.takeIf(String::isNotBlank)?.let {
            request.addRequestHeader("User-Agent", it)
        }
        download.cookieHeader?.takeIf(String::isNotBlank)?.let {
            request.addRequestHeader("Cookie", it)
        }
        download.referrer?.takeIf(String::isNotBlank)?.let {
            request.addRequestHeader("Referer", it)
        }
        return downloadManager.enqueue(request)
    }

    fun queryDownloads(): List<BrowserDownload> {
        val query = DownloadManager.Query()
        return downloadManager.query(query)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val titleColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
            val statusColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val downloadedColumn = cursor.getColumnIndexOrThrow(
                DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
            )
            val totalColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val mimeColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)
            val uriColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
            val reasonColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val modifiedColumn = cursor.getColumnIndexOrThrow(
                DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP,
            )
            buildList {
                while (cursor.moveToNext()) {
                    val localUri = cursor.getString(uriColumn)
                    if (modelsPath != null && Uri.parse(localUri.orEmpty()).path?.startsWith("$modelsPath/") == true) {
                        continue
                    }
                    add(
                        BrowserDownload(
                            id = cursor.getLong(idColumn),
                            title = cursor.getString(titleColumn).orEmpty().ifBlank { "下載項目" },
                            status = cursor.getInt(statusColumn).toBrowserStatus(),
                            downloadedBytes = cursor.getLong(downloadedColumn).coerceAtLeast(0),
                            totalBytes = cursor.getLong(totalColumn),
                            mimeType = cursor.getString(mimeColumn),
                            localUri = localUri,
                            reason = cursor.getInt(reasonColumn),
                            lastModifiedEpochMillis = cursor.getLong(modifiedColumn),
                        ),
                    )
                }
            }
        }.orEmpty().sortedByDescending(BrowserDownload::lastModifiedEpochMillis)
    }

    fun remove(downloadId: Long): Boolean = downloadManager.remove(downloadId) > 0

    fun open(downloadId: Long): Result<Unit> = runCatching {
        val uri = requireNotNull(downloadManager.getUriForDownloadedFile(downloadId)) {
            "下載尚未完成或檔案已移除"
        }
        val mimeType = downloadManager.getMimeTypeForDownloadedFile(downloadId)
            ?: appContext.contentResolver.getType(uri)
            ?: "application/octet-stream"
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        appContext.startActivity(intent)
    }

    fun openSystemDownloads(): Result<Unit> = runCatching {
        appContext.startActivity(
            Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    @Suppress("DEPRECATION")
    private fun uniquePublicDownloadName(preferred: String): String {
        val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val extensionIndex = preferred.lastIndexOf('.').takeIf { it > 0 } ?: preferred.length
        val stem = preferred.substring(0, extensionIndex)
        val extension = preferred.substring(extensionIndex)
        var candidate = preferred
        var suffix = 2
        while (File(directory, candidate).exists() && suffix <= 999) {
            candidate = "$stem ($suffix)$extension"
            suffix += 1
        }
        return candidate
    }
}

internal fun suggestedDownloadFileName(
    url: String,
    contentDisposition: String?,
    mimeType: String?,
    preferred: String? = null,
): String {
    val guessed = preferred?.trim().takeUnless { it.isNullOrBlank() }
        ?: URLUtil.guessFileName(url, contentDisposition, mimeType)
    var sanitized = guessed
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cc}]"), "_")
        .trim()
        .trimEnd('.', ' ')
        .take(180)
        .ifBlank { "download" }
    if (!sanitized.substringAfterLast('.', "").any(Char::isLetterOrDigit)) {
        MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mimeType?.substringBefore(';')?.trim())
            ?.takeIf(String::isNotBlank)
            ?.let { sanitized += ".$it" }
    }
    return sanitized
}

private fun requireHttpUri(url: String): Uri {
    val uri = Uri.parse(url.trim())
    require(
        (uri.scheme.equals("http", ignoreCase = true) ||
            uri.scheme.equals("https", ignoreCase = true)) &&
            !uri.host.isNullOrBlank(),
    ) { "下載網址必須是有效的 HTTP(S) 網址" }
    return uri
}

private fun Int.toBrowserStatus(): BrowserDownloadStatus = when (this) {
    DownloadManager.STATUS_PENDING -> BrowserDownloadStatus.PENDING
    DownloadManager.STATUS_RUNNING -> BrowserDownloadStatus.RUNNING
    DownloadManager.STATUS_PAUSED -> BrowserDownloadStatus.PAUSED
    DownloadManager.STATUS_SUCCESSFUL -> BrowserDownloadStatus.COMPLETE
    else -> BrowserDownloadStatus.FAILED
}
