package tw.luitl.noveltranslator.local

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.settings.AppUpdateSettings
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.settings.SettingsStore

class ModelRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private val model = RemoteModelFile("owner/model", "test.gguf", 3, ABC_SHA256)
    private val store = MemoryModelStore()
    private val settings = SettingsRepository(store)
    private val downloads = FakeDownloads()
    private var unloads = 0

    private fun repository(
        client: OkHttpClient = OkHttpClient(),
        space: Long = Long.MAX_VALUE,
        verify: (File, String) -> Boolean = ::verifyModelSha256,
    ) = ModelRepository(temporary.root, settings, client, downloads, { space }, { unloads++ }, verify)

    private fun install(file: RemoteModelFile = model): InstalledModel {
        val target = File(File(temporary.root, file.repo.replace("/", "__")), file.path)
        target.parentFile!!.mkdirs()
        target.writeText("abc")
        return InstalledModel(file, target.absolutePath)
    }

    @Test
    fun `real tree response uses LFS digest and skips non model entries`() {
        val files = parseModelTree("AtomicChat/LFM3-1.7B-Uncensored-GGUF", REAL_TREE)
        assertEquals(2, files.size)
        assertEquals("LFM3-1.7B-Uncensored-AD-Q4_K_M.gguf", files[0].path)
        assertEquals(1132208000L, files[0].size)
        assertEquals("b22df65673b54ed326f18f74826d76f3b65dadc237ffd6306cd52be04544827d", files[0].sha256)
        assertEquals(1587969920L, files[1].size)
        val ignored = """[{"type":"directory","path":"dir.gguf"},{"type":"file","path":"nested/test.gguf"},{"type":"file","path":"no-lfs.gguf"},{"type":"file","path":"null-lfs.gguf","lfs":{}}]"""
        assertTrue(parseModelTree(model.repo, ignored).isEmpty())
    }

    @Test
    fun `repo and file validation follow specified boundaries`() {
        listOf("a/b", "AtomicChat/LFM3-1.7B-Uncensored-GGUF", "a".repeat(96) + "/b").forEach(::validateModelRepo)
        listOf("", "owner", "/name", "a/b/c", "../name", "-a/b", "a/ b", "a".repeat(97) + "/b").forEach {
            assertThrows(IllegalArgumentException::class.java) { validateModelRepo(it) }
        }
        assertTrue(validModelFileName("model-Q4_K_M.gguf"))
        listOf("model.GGUF", "../model.gguf", "a/model.gguf", "a\\model.gguf", "a..gguf", "model.bin").forEach {
            assertFalse(it, validModelFileName(it))
        }
    }

    @Test
    fun `space check includes 500 MB and cannot overflow`() {
        requireModelSpace(3, 500_000_003)
        assertThrows(IllegalArgumentException::class.java) { requireModelSpace(3, 500_000_002) }
        assertThrows(IllegalArgumentException::class.java) { requireModelSpace(Long.MAX_VALUE, Long.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { requireModelSpace(-1, Long.MAX_VALUE) }
    }

    @Test
    fun `sha256 streams a temporary file and detects mismatch`() {
        val file = temporary.newFile()
        file.writeText("abc")
        assertTrue(verifyModelSha256(file, ABC_SHA256))
        assertTrue(verifyModelSha256(file, ABC_SHA256.uppercase()))
        file.appendText("d")
        assertFalse(verifyModelSha256(file, ABC_SHA256))
    }

    @Test
    fun `listing requests exact endpoint and maps authorization errors`() = runBlocking {
        for (code in listOf(200, 401, 403, 404, 500)) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                assertEquals("https://huggingface.co/api/models/owner/model/tree/main", chain.request().url.toString())
                assertEquals("GET", chain.request().method)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code)
                    .message("Test response").body(REAL_TREE.toResponseBody("application/json".toMediaType())).build()
            }.build()
            if (code == 200) {
                assertEquals(2, repository(client).listRepoFiles(model.repo).size)
            } else {
                val error = assertThrows(IOException::class.java) { runBlocking { repository(client).listRepoFiles(model.repo) } }
                assertEquals(if (code == 500) "無法取得模型清單（HTTP 500）" else "repo 不存在或需要授權", error.message)
            }
        }
    }

    @Test
    fun `download persists pending record and rejects duplicate or insufficient space`() = runBlocking {
        val repo = repository()
        assertEquals(1L, repo.download(model))
        assertEquals(listOf(PendingModelDownload(1, model)), settings.localModels.first().pending)
        assertEquals(File(temporary.root, "owner__model/test.gguf"), downloads.target)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.download(model) } }
        settings.updateLocalModels { LocalModelSettings() }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository(space = 500_000_002).download(model) } }
        assertEquals(1, downloads.enqueues)
    }

    @Test
    fun `polling installs only after successful verification and survives repository recreation`() = runBlocking {
        repository().download(model)
        downloads.status = ModelDownloadStatus.RUNNING
        assertEquals(ModelDownloadStatus.RUNNING, repository().queryProgress().single().status)
        assertTrue(repository().installed().isEmpty())
        val installed = install()
        downloads.status = ModelDownloadStatus.COMPLETE
        assertEquals(ModelDownloadStatus.COMPLETE, repository().queryProgress().single().status)
        assertEquals(listOf(installed), repository().installed())
        assertTrue(settings.localModels.first().pending.isEmpty())
        assertTrue(downloads.removed.isEmpty())
        assertTrue(repository().queryProgress().isEmpty())
    }

    @Test
    fun `first verified model becomes active`() = runBlocking {
        repository().download(model)
        val installed = install()
        downloads.status = ModelDownloadStatus.COMPLETE
        repository().queryProgress()
        assertEquals(installed.path, settings.localModels.first().activePath)
    }

    @Test
    fun `cancelling a failed download allows downloading it again`() = runBlocking {
        val repo = repository()
        repo.download(model)
        val partial = install()
        downloads.status = ModelDownloadStatus.FAILED
        repo.queryProgress()
        install()
        repo.cancelDownload(1L)
        assertFalse(File(partial.path).exists())
        assertTrue(settings.localModels.first().pending.isEmpty())
        assertEquals(2L, repo.download(model))
    }

    @Test
    fun `sha256 verification does not block the active model lookup`() = runBlocking {
        val active = install(RemoteModelFile("owner/model", "active.gguf", 3, ABC_SHA256))
        settings.updateLocalModels { it.copy(installed = listOf(active), activePath = active.path) }
        repository().download(model)
        install()
        downloads.status = ModelDownloadStatus.COMPLETE
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val repo = repository(verify = { file, expected ->
            started.countDown()
            release.await()
            verifyModelSha256(file, expected)
        })
        val poll = async(Dispatchers.IO) { repo.queryProgress() }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertEquals(active.path, withTimeout(2_000) { repo.activeModel() }?.path)
        } finally {
            release.countDown()
        }
        assertEquals(ModelDownloadStatus.COMPLETE, poll.await().single().status)
    }

    @Test
    fun `download cancelled during verification is not installed`() = runBlocking {
        repository().download(model)
        install()
        downloads.status = ModelDownloadStatus.COMPLETE
        val repo = repository(verify = { file, expected ->
            runBlocking { store.updateLocalModels { it.copy(pending = emptyList()) } }
            verifyModelSha256(file, expected)
        })
        repo.queryProgress()
        assertTrue(settings.localModels.first().installed.isEmpty())
        assertNull(settings.localModels.first().activePath)
    }

    @Test
    fun `error recorded by an overlapping poll during verification is kept`() = runBlocking {
        repository().download(model)
        install()
        downloads.status = ModelDownloadStatus.COMPLETE
        val repo = repository(verify = { _, _ ->
            runBlocking { store.updateLocalModels { it.copy(pending = it.pending.map { p -> p.copy(error = "earlier") }) } }
            true
        })
        assertEquals("earlier", repo.queryProgress().single().error)
        assertTrue(settings.localModels.first().installed.isEmpty())
    }

    @Test
    fun `hash mismatch deletes file and keeps a persistent error`() = runBlocking {
        repository().download(model)
        val installed = install()
        File(installed.path).writeText("corrupt")
        downloads.status = ModelDownloadStatus.COMPLETE
        val progress = repository().queryProgress().single()
        assertEquals(ModelDownloadStatus.FAILED, progress.status)
        assertEquals("模型 SHA-256 驗證失敗", progress.error)
        assertFalse(File(installed.path).exists())
        assertTrue(repository().installed().isEmpty())
        assertEquals(progress, repository().queryProgress().single())
        assertEquals(listOf(1L), downloads.removed)
    }

    @Test
    fun `missing or failed downloads persist readable errors`() = runBlocking {
        repository().download(model)
        downloads.missing = true
        assertEquals("下載紀錄已移除", repository().queryProgress().single().error)
        settings.updateLocalModels { LocalModelSettings() }
        downloads.missing = false
        downloads.status = ModelDownloadStatus.FAILED
        repository().download(model)
        assertEquals(ModelDownloadStatus.FAILED, repository().queryProgress().single().status)
        assertTrue(settings.localModels.first().pending.single().error != null)
    }

    @Test
    fun `installed drops stale records and clears stale active path`() = runBlocking {
        val installed = install()
        settings.updateLocalModels { it.copy(installed = listOf(installed), activePath = installed.path) }
        assertEquals(listOf(installed), repository().installed())
        File(installed.path).delete()
        assertTrue(repository().installed().isEmpty())
        assertTrue(settings.localModels.first().installed.isEmpty())
        assertNull(settings.localModels.first().activePath)
        assertNull(repository().activeModel())
    }

    @Test
    fun `activation unloads and exposes stored path digest and GPU setting`(): Unit = runBlocking {
        val installed = install()
        settings.updateLocalModels { it.copy(installed = listOf(installed), useGpu = true) }
        repository().activate(installed)
        assertEquals(1, unloads)
        assertEquals(ActiveLocalModel(installed.path, ABC_SHA256, true), repository().activeModel())
        settings.updateLocalModels { it.copy(useGpu = false) }
        assertEquals(false, repository().activeModel()!!.useGpu)
        File(installed.path).delete()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository().activate(installed) } }
    }

    @Test
    fun `delete active unloads and clears active before deleting and cancels matching pending`() = runBlocking {
        val installed = install()
        val other = install(model.copy(path = "other.gguf"))
        settings.updateLocalModels {
            it.copy(
                installed = listOf(installed, other), activePath = installed.path,
                pending = listOf(PendingModelDownload(7, model), PendingModelDownload(8, other.model)),
            )
        }
        val repo = ModelRepository(temporary.root, settings, OkHttpClient(), downloads, { Long.MAX_VALUE }, unload = {
            assertEquals(installed.path, settings.localModels.first().activePath)
            assertTrue(File(installed.path).exists())
            unloads++
        })
        downloads.onRemove = {
            assertNull(settings.localModels.first().activePath)
            assertTrue(File(installed.path).exists())
        }
        repo.delete(installed)
        assertEquals(1, unloads)
        assertNull(settings.localModels.first().activePath)
        assertFalse(File(installed.path).exists())
        assertEquals(listOf(other), repo.installed())
        assertEquals(listOf(8L), settings.localModels.first().pending.map { it.downloadId })
        assertEquals(listOf(7L), downloads.removed)
        downloads.onRemove = {}
        repo.delete(other)
        assertEquals(1, unloads)
    }

    @Test
    fun `delete rejects paths outside model directory`() = runBlocking {
        val outside = temporary.newFile("unrelated.gguf")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repository().delete(InstalledModel(model, outside.absolutePath)) }
        }
        assertTrue(outside.exists())
    }

    private class MemoryModelStore : SettingsStore {
        override val settings = MutableStateFlow(AppSettings())
        override val localModels = MutableStateFlow(LocalModelSettings())
        override val updateSettings = MutableStateFlow(AppUpdateSettings())
        override suspend fun write(settings: AppSettings) { this.settings.value = settings }
        override suspend fun updateLocalModels(transform: (LocalModelSettings) -> LocalModelSettings) {
            localModels.value = transform(localModels.value)
        }
        override suspend fun updateAppUpdateSettings(transform: (AppUpdateSettings) -> AppUpdateSettings) {
            updateSettings.value = transform(updateSettings.value)
        }
    }

    private class FakeDownloads : ModelDownloads {
        var target: File? = null
        var enqueues = 0
        var status = ModelDownloadStatus.PENDING
        var missing = false
        var onRemove: suspend () -> Unit = {}
        val removed = mutableListOf<Long>()
        override fun enqueue(model: RemoteModelFile, target: File): Long {
            this.target = target
            return (++enqueues).toLong()
        }
        override fun query(pending: PendingModelDownload) = if (missing) null else ModelDownloadProgress(
            pending.downloadId, pending.model, 1, pending.model.size, status,
        )
        override fun remove(id: Long) {
            runBlocking { onRemove() }
            removed += id
        }
    }

    companion object {
        private const val ABC_SHA256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        private const val REAL_TREE = """[{"type":"file","oid":"d8354922c4e6cb4950f1e677f6085bae3968d020","size":1893,"path":".gitattributes"},{"type":"file","oid":"6112182d21580ee48ff694433fcff2b56bdb4bca","size":1132208000,"lfs":{"oid":"b22df65673b54ed326f18f74826d76f3b65dadc237ffd6306cd52be04544827d","size":1132208000,"pointerSize":135},"xetHash":"37e963978259453b705016428f910fd7f59b4f09611e0be1e04cff45118d751e","path":"LFM3-1.7B-Uncensored-AD-Q4_K_M.gguf"},{"type":"file","oid":"1cc5c07719cb64cf0f190be3b9477aaca0de706f","size":1587969920,"lfs":{"oid":"4a7d91c094b9a0f8ed094093f3a0eb3cfeeb46b9bd491e33115689fc5d658b22","size":1587969920,"pointerSize":135},"xetHash":"182f01bd6349668ccc1f97207089dddef5792ce2284d498c3dacaffe2bb9314f","path":"LFM3-1.7B-Uncensored-AD-Q6_K.gguf"},{"type":"file","oid":"25e731c697c4fe4c52ee654cedf7106a827748d2","size":10574,"path":"LICENSE"},{"type":"file","oid":"eec9d037587179141edb82b1e88cc4ffe9c01fb5","size":2840,"path":"README.md"}]"""
    }
}
