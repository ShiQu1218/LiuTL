package tw.luitl.noveltranslator.local

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import tw.luitl.noveltranslator.settings.SettingsRepository

@Serializable
data class RemoteModelFile(val repo: String, val path: String, val size: Long, val sha256: String)

@Serializable
data class InstalledModel(val model: RemoteModelFile, val path: String)

@Serializable
data class PendingModelDownload(val downloadId: Long, val model: RemoteModelFile, val error: String? = null)

@Serializable
data class LocalModelSettings(
    val installed: List<InstalledModel> = emptyList(),
    val pending: List<PendingModelDownload> = emptyList(),
    val activePath: String? = null,
    val useGpu: Boolean = false,
)

enum class ModelDownloadStatus { PENDING, RUNNING, PAUSED, COMPLETE, FAILED }

data class ModelDownloadProgress(
    val downloadId: Long,
    val model: RemoteModelFile,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val status: ModelDownloadStatus,
    val error: String? = null,
)

class ModelRepository internal constructor(
    private val directory: File,
    private val settings: SettingsRepository,
    private val httpClient: OkHttpClient,
    private val downloads: ModelDownloads,
    private val availableBytes: () -> Long = { StatFs(directory.absolutePath).availableBytes },
    private val unload: suspend () -> Unit = { LlamaSession.instance.unload() },
    private val verifySha256: (File, String) -> Boolean = ::verifyModelSha256,
) {
    constructor(context: Context, settings: SettingsRepository, httpClient: OkHttpClient) : this(
        requireNotNull(context.getExternalFilesDir("models")) { "無法使用模型儲存空間" },
        settings,
        httpClient,
        AndroidModelDownloads(context.applicationContext),
    )

    private val mutex = Mutex()

    suspend fun listRepoFiles(repo: String): List<RemoteModelFile> = withContext(Dispatchers.IO) {
        validateModelRepo(repo)
        val url = "https://huggingface.co/api/models/".toHttpUrl().newBuilder()
            .addPathSegments(repo).addPathSegments("tree/main").build()
        httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (response.code in listOf(401, 403, 404)) throw IOException("repo 不存在或需要授權")
            if (!response.isSuccessful) throw IOException("無法取得模型清單（HTTP ${response.code}）")
            parseModelTree(repo, response.body?.string() ?: throw IOException("模型清單是空的"))
        }
    }

    suspend fun download(file: RemoteModelFile): Long = withContext(Dispatchers.IO) {
        mutex.withLock {
            validateRemoteModel(file)
            val target = modelFile(file)
            val state = settings.localModels.first()
            require(state.pending.none { it.model.repo == file.repo && it.model.path == file.path }) {
                "此模型已有下載紀錄，請先刪除再重新下載"
            }
            require(!target.exists()) { "模型檔案已存在" }
            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs()) { "無法建立模型目錄" }
            requireModelSpace(file.size, availableBytes())
            val id = downloads.enqueue(file, target)
            try {
                settings.updateLocalModels { it.copy(pending = it.pending + PendingModelDownload(id, file)) }
            } catch (error: Exception) {
                downloads.remove(id)
                throw error
            }
            id
        }
    }

    suspend fun queryProgress(): List<ModelDownloadProgress> = withContext(Dispatchers.IO) {
        val snapshot = mutex.withLock { settings.localModels.first().pending }
        snapshot.mapNotNull { pollDownload(it) }
    }

    /** Returns null when the download was cancelled or deleted while it was being polled. */
    private suspend fun pollDownload(snapshot: PendingModelDownload): ModelDownloadProgress? {
        // Re-read under the lock: an overlapping poll may have failed this download since the snapshot.
        val (pending, progress) = mutex.withLock {
            val pending = currentPending(snapshot) ?: return null
            if (pending.error != null) return failedProgress(pending, pending.error)
            val progress = downloads.query(pending) ?: failedProgress(pending, "下載紀錄已移除")
            when (progress.status) {
                ModelDownloadStatus.COMPLETE -> pending to progress
                ModelDownloadStatus.FAILED -> return failDownload(pending, progress.error ?: "模型下載失敗")
                else -> return progress
            }
        }
        // Hash outside the lock: a multi-GB GGUF takes tens of seconds and activeModel() shares this lock.
        val verificationError = try {
            if (verifySha256(modelFile(pending.model), pending.model.sha256)) null else "模型 SHA-256 驗證失敗"
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            error.message ?: "模型驗證失敗"
        }
        return mutex.withLock {
            val current = currentPending(pending) ?: return null
            if (current.error != null) return failedProgress(current, current.error)
            if (verificationError != null) return failDownload(pending, verificationError)
            try {
                installVerified(pending)
                progress
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failDownload(pending, error.message ?: "模型驗證失敗")
            }
        }
    }

    private suspend fun currentPending(pending: PendingModelDownload): PendingModelDownload? =
        settings.localModels.first().pending.firstOrNull { it.downloadId == pending.downloadId }

    private suspend fun installVerified(pending: PendingModelDownload) {
        val installed = InstalledModel(pending.model, modelFile(pending.model).absolutePath)
        settings.updateLocalModels { state ->
            state.copy(
                pending = state.pending.filterNot { it.downloadId == pending.downloadId },
                installed = state.installed.filterNot { it.path == installed.path } + installed,
                activePath = state.activePath ?: installed.path,
            )
        }
    }

    suspend fun installed(): List<InstalledModel> = withContext(Dispatchers.IO) {
        mutex.withLock { installedModels() }
    }

    private suspend fun installedModels(): List<InstalledModel> {
        val state = settings.localModels.first()
        val present = state.installed.filter { it.path == modelFile(it.model).absolutePath && File(it.path).isFile }
        if (present != state.installed) {
            settings.updateLocalModels { current ->
                current.copy(
                    installed = present,
                    activePath = current.activePath?.takeIf { path -> present.any { it.path == path } },
                )
            }
        }
        return present
    }

    suspend fun activeModel(): ActiveLocalModel? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val installed = installedModels()
            val state = settings.localModels.first()
            installed.firstOrNull { it.path == state.activePath }?.let {
                ActiveLocalModel(it.path, it.model.sha256, state.useGpu)
            }
        }
    }

    suspend fun activate(model: InstalledModel) = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(model in installedModels()) { "模型檔案不存在或尚未安裝" }
            unload()
            settings.updateLocalModels { it.copy(activePath = model.path) }
        }
    }

    suspend fun delete(model: InstalledModel) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = modelFile(model.model)
            require(model.path == target.absolutePath) { "無效的模型路徑" }
            val state = settings.localModels.first()
            if (state.activePath == model.path) {
                unload()
                settings.updateLocalModels { it.copy(activePath = null) }
            }
            val pending = state.pending.filter { it.model.repo == model.model.repo && it.model.path == model.model.path }
            pending.forEach { downloads.remove(it.downloadId) }
            check(!target.exists() || target.delete()) { "無法刪除模型檔案" }
            settings.updateLocalModels { current ->
                current.copy(
                    installed = current.installed.filterNot { it.path == model.path },
                    pending = current.pending.filterNot { it in pending },
                )
            }
        }
    }

    /** Cancels a running download or dismisses a failed one, deleting any partial file. */
    suspend fun cancelDownload(downloadId: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val pending = settings.localModels.first().pending.firstOrNull { it.downloadId == downloadId }
                ?: return@withLock
            downloads.remove(downloadId)
            val target = modelFile(pending.model)
            check(!target.exists() || target.delete()) { "無法刪除模型檔案" }
            settings.updateLocalModels { state ->
                state.copy(pending = state.pending.filterNot { it.downloadId == downloadId })
            }
        }
    }

    private fun modelFile(model: RemoteModelFile): File {
        validateRemoteModel(model)
        val target = File(File(directory, model.repo.replace("/", "__")), model.path)
        require(target.canonicalPath.startsWith(directory.canonicalPath + File.separator)) { "無效的模型路徑" }
        return target
    }

    private suspend fun failDownload(pending: PendingModelDownload, message: String): ModelDownloadProgress {
        downloads.remove(pending.downloadId)
        val target = modelFile(pending.model)
        val error = if (target.exists() && !target.delete()) "$message；無法刪除模型檔案" else message
        settings.updateLocalModels { state ->
            state.copy(pending = state.pending.map { if (it.downloadId == pending.downloadId) it.copy(error = error) else it })
        }
        return failedProgress(pending, error)
    }
}

private fun failedProgress(pending: PendingModelDownload, error: String) = ModelDownloadProgress(
    pending.downloadId, pending.model, 0, pending.model.size, ModelDownloadStatus.FAILED, error,
)

internal interface ModelDownloads {
    fun enqueue(model: RemoteModelFile, target: File): Long
    fun query(pending: PendingModelDownload): ModelDownloadProgress?
    fun remove(id: Long)
}

private class AndroidModelDownloads(context: Context) : ModelDownloads {
    private val manager = context.getSystemService(DownloadManager::class.java)

    override fun enqueue(model: RemoteModelFile, target: File): Long {
        val url = "https://huggingface.co/".toHttpUrl().newBuilder()
            .addPathSegments(model.repo).addPathSegments("resolve/main").addPathSegment(model.path).build()
        return manager.enqueue(
            DownloadManager.Request(Uri.parse(url.toString()))
                .setTitle(model.path)
                .setDescription(model.repo)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationUri(Uri.fromFile(target)),
        )
    }

    override fun query(pending: PendingModelDownload): ModelDownloadProgress? =
        manager.query(DownloadManager.Query().setFilterById(pending.downloadId))?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val status = when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                DownloadManager.STATUS_PENDING -> ModelDownloadStatus.PENDING
                DownloadManager.STATUS_RUNNING -> ModelDownloadStatus.RUNNING
                DownloadManager.STATUS_PAUSED -> ModelDownloadStatus.PAUSED
                DownloadManager.STATUS_SUCCESSFUL -> ModelDownloadStatus.COMPLETE
                else -> ModelDownloadStatus.FAILED
            }
            ModelDownloadProgress(
                pending.downloadId,
                pending.model,
                cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                status,
                if (status == ModelDownloadStatus.FAILED) {
                    "模型下載失敗（${cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))}）"
                } else null,
            )
        }

    override fun remove(id: Long) { manager.remove(id) }
}

@Serializable
private data class ModelTreeEntry(val type: String, val path: String, val size: Long = 0, val lfs: ModelLfs? = null)

@Serializable
private data class ModelLfs(val oid: String? = null)

private val modelTreeJson = Json { ignoreUnknownKeys = true }

internal fun parseModelTree(repo: String, body: String): List<RemoteModelFile> {
    validateModelRepo(repo)
    return modelTreeJson.decodeFromString<List<ModelTreeEntry>>(body)
        .filter { it.type == "file" && validModelFileName(it.path) && it.lfs?.oid != null }
        .map { RemoteModelFile(repo, it.path, it.size, it.lfs!!.oid!!).also(::validateRemoteModel) }
}

internal fun validateModelRepo(repo: String) {
    require(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}$").matches(repo)) {
        "repo 格式必須是 owner/name"
    }
}

internal fun validModelFileName(name: String): Boolean =
    name.endsWith(".gguf") && '/' !in name && '\\' !in name && ".." !in name

private fun validateRemoteModel(model: RemoteModelFile) {
    validateModelRepo(model.repo)
    require(validModelFileName(model.path)) { "無效的 GGUF 檔名" }
    require(model.size >= 0 && Regex("[a-fA-F0-9]{64}").matches(model.sha256)) { "無效的模型大小或 SHA-256" }
}

internal fun requireModelSpace(size: Long, available: Long) {
    require(size >= 0 && available >= 500_000_000L && size <= available - 500_000_000L) {
        "儲存空間不足，下載模型需額外保留 500 MB"
    }
}

internal fun verifyModelSha256(file: File, expected: String): Boolean {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1024 * 1024)
        var count = input.read(buffer)
        while (count != -1) {
            digest.update(buffer, 0, count)
            count = input.read(buffer)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
}
