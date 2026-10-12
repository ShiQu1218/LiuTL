package tw.luitl.noveltranslator.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.luitl.noveltranslator.web.tabThumbnailFileName
import java.io.File
import java.io.IOException

/** Open-browsing tab thumbnails in the cache directory; failures are ignored. */
class TabThumbnailStore(private val directory: File) {
    suspend fun save(tabId: String, bitmap: Bitmap) {
        val name = tabThumbnailFileName(tabId) ?: return
        withContext(Dispatchers.IO) {
            try {
                directory.mkdirs()
                val temp = File(directory, "$name.tmp")
                temp.outputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
                }
                if (!temp.renameTo(File(directory, name))) temp.delete()
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
        }
    }

    suspend fun load(tabId: String): Bitmap? {
        val name = tabThumbnailFileName(tabId) ?: return null
        return withContext(Dispatchers.IO) {
            try {
                File(directory, name)
                    .takeIf(File::isFile)
                    ?.let { BitmapFactory.decodeFile(it.path) }
            } catch (_: SecurityException) {
                null
            }
        }
    }

    suspend fun delete(tabId: String) {
        val name = tabThumbnailFileName(tabId) ?: return
        withContext(Dispatchers.IO) {
            try {
                File(directory, name).delete()
            } catch (_: SecurityException) {
            }
        }
    }

    suspend fun retain(tabIds: Set<String>) {
        val keep = tabIds.mapNotNull(::tabThumbnailFileName).toSet()
        withContext(Dispatchers.IO) {
            try {
                directory.listFiles { file -> file.extension == "jpg" }
                    ?.filter { it.name !in keep }
                    ?.forEach(File::delete)
            } catch (_: SecurityException) {
            }
        }
    }
}
