package tw.luitl.noveltranslator.browser

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.util.AtomicFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * Persists the WebView back/forward list for open-browsing tabs.
 *
 * WebView state is an Android-version-specific parcel, so incompatible or damaged files are
 * discarded instead of preventing a tab from loading its last URL. Private tabs never call this
 * store and remain memory-only.
 */
class PersistentWebViewStateStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, DIRECTORY_NAME)
    private val lock = Any()

    fun restore(tabId: String): Bundle? = synchronized(lock) {
        val file = stateFile(tabId)
        if (!file.isFile) return@synchronized null
        runCatching {
            DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
                require(input.readInt() == FILE_MAGIC)
                require(input.readInt() == FILE_VERSION)
                require(input.readInt() == Build.VERSION.SDK_INT)
                val size = input.readInt()
                require(size in 1..MAX_STATE_BYTES)
                val bytes = ByteArray(size)
                input.readFully(bytes)
                unmarshallBundle(bytes)
            }
        }.getOrElse {
            file.delete()
            null
        }
    }

    fun save(tabId: String, state: Bundle) = synchronized(lock) {
        val bytes = marshallBundle(state)
        if (bytes.isEmpty() || bytes.size > MAX_STATE_BYTES) return@synchronized
        check(directory.exists() || directory.mkdirs()) {
            "瀏覽紀錄儲存目錄建立失敗"
        }
        val atomicFile = AtomicFile(stateFile(tabId))
        val output = atomicFile.startWrite()
        val data = DataOutputStream(BufferedOutputStream(output))
        try {
            data.writeInt(FILE_MAGIC)
            data.writeInt(FILE_VERSION)
            data.writeInt(Build.VERSION.SDK_INT)
            data.writeInt(bytes.size)
            data.write(bytes)
            data.flush()
            atomicFile.finishWrite(output)
        } catch (error: Throwable) {
            atomicFile.failWrite(output)
            throw error
        }
    }

    fun delete(tabId: String) = synchronized(lock) {
        AtomicFile(stateFile(tabId)).delete()
    }

    fun retain(tabIds: Set<String>) = synchronized(lock) {
        if (!directory.isDirectory) return@synchronized
        val retainedNames = tabIds.mapTo(mutableSetOf()) { fileName(it) }
        directory.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.endsWith(FILE_SUFFIX) && it.name !in retainedNames }
            .forEach(File::delete)
    }

    private fun stateFile(tabId: String): File = File(directory, fileName(tabId))

    private fun fileName(tabId: String): String = sha256(tabId.trim()) + FILE_SUFFIX

    private fun marshallBundle(bundle: Bundle): ByteArray {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
    }

    private fun unmarshallBundle(bytes: ByteArray): Bundle {
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            requireNotNull(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private companion object {
        const val DIRECTORY_NAME = "browser-view-state"
        const val FILE_SUFFIX = ".state"
        const val FILE_MAGIC = 0x4E545753
        const val FILE_VERSION = 1
        const val MAX_STATE_BYTES = 4 * 1024 * 1024
    }
}
