package tw.luitl.noveltranslator.web

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class WebContentClipboard(
    context: Context,
    private val httpClient: OkHttpClient = defaultImageClient(),
) {
    private val appContext = context.applicationContext
    private val clipboard = appContext.getSystemService(ClipboardManager::class.java)

    fun copyText(label: String, text: String) {
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    suspend fun copyImage(target: WebContextMenuTarget): Result<Unit> = runCatching {
        val imageUrl = requireNotNull(target.imageUrl) { "目前項目沒有圖片網址" }
        val uri = Uri.parse(imageUrl)
        require(
            (uri.scheme.equals("http", ignoreCase = true) ||
                uri.scheme.equals("https", ignoreCase = true)) &&
                !uri.host.isNullOrBlank(),
        ) { "圖片網址必須是有效的 HTTP(S) 網址" }

        val cachedImage = withContext(Dispatchers.IO) {
            cacheImage(imageUrl, target)
        }
        withContext(Dispatchers.Main) {
            val contentUri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.files",
                cachedImage,
            )
            clipboard.setPrimaryClip(ClipData.newUri(appContext.contentResolver, "圖片", contentUri))
        }
    }

    private fun cacheImage(url: String, target: WebContextMenuTarget): File {
        val requestBuilder = Request.Builder().url(url)
        target.userAgent?.takeIf(String::isNotBlank)?.let {
            requestBuilder.header("User-Agent", it)
        }
        target.imageCookieHeader?.takeIf(String::isNotBlank)?.let {
            requestBuilder.header("Cookie", it)
        }
        target.pageUrl?.takeIf(String::isNotBlank)?.let {
            requestBuilder.header("Referer", it)
        }

        return httpClient.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("圖片下載失敗：HTTP ${response.code}")
            }
            val body = requireNotNull(response.body) { "圖片回應沒有內容" }
            if (body.contentLength() > MAX_CLIPBOARD_IMAGE_BYTES) {
                throw IOException("圖片超過可複製的 25 MB 上限")
            }
            val mediaType = body.contentType()?.toString()?.substringBefore(';')
            require(mediaType?.startsWith("image/", ignoreCase = true) == true) {
                "選取的資源不是圖片"
            }
            val extension = MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(mediaType)
                ?.takeIf(String::isNotBlank)
                ?: "img"
            val directory = File(appContext.cacheDir, CLIPBOARD_DIRECTORY)
            check(directory.exists() || directory.mkdirs()) { "圖片暫存目錄建立失敗" }
            directory.listFiles().orEmpty().forEach(File::delete)
            val output = File(directory, "clipboard-image.$extension")
            body.byteStream().use { input ->
                output.outputStream().buffered().use { stream ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        copied += read
                        if (copied > MAX_CLIPBOARD_IMAGE_BYTES) {
                            throw IOException("圖片超過可複製的 25 MB 上限")
                        }
                        stream.write(buffer, 0, read)
                    }
                }
            }
            output
        }
    }

    private companion object {
        const val CLIPBOARD_DIRECTORY = "clipboard-images"
        const val MAX_CLIPBOARD_IMAGE_BYTES = 25L * 1024L * 1024L

        fun defaultImageClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
