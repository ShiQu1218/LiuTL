package tw.luitl.noveltranslator.ui

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.luitl.noveltranslator.local.InstalledModel
import tw.luitl.noveltranslator.local.LlamaStats
import tw.luitl.noveltranslator.local.LocalModelSettings
import tw.luitl.noveltranslator.local.ModelDownloadProgress
import tw.luitl.noveltranslator.local.ModelDownloadStatus
import tw.luitl.noveltranslator.local.ModelDownloads
import tw.luitl.noveltranslator.local.ModelRepository
import tw.luitl.noveltranslator.local.PendingModelDownload
import tw.luitl.noveltranslator.local.RemoteModelFile
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.settings.AppUpdateSettings
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.settings.SettingsStore

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LocalModelViewModelTest {
    @get:Rule val temporary = TemporaryFolder()
    private val store = MemoryStore()
    private val settings = SettingsRepository(store)
    private val model = RemoteModelFile("owner/model", "test.gguf", 3, "a".repeat(64))
    private val queries = AtomicInteger()
    private val stats = MutableStateFlow<LlamaStats?>(null)
    private var unloads = 0
    private val removed = mutableListOf<Long>()

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun viewModel() = LocalModelViewModel(
        ModelRepository(temporary.root, settings, OkHttpClient(), object : ModelDownloads {
            override fun enqueue(model: RemoteModelFile, target: File) = 42L
            override fun query(pending: PendingModelDownload): ModelDownloadProgress {
                queries.incrementAndGet()
                return ModelDownloadProgress(pending.downloadId, model, 1, 3, ModelDownloadStatus.RUNNING)
            }
            override fun remove(id: Long) { removed += id }
        }, { Long.MAX_VALUE }, { unloads++ }),
        settings,
        stats = { stats },
    )

    @Test
    fun `polling requires pending download and stops when section leaves composition`() = runBlocking {
        val vm = viewModel()
        val observer = launch { vm.observeVisible() }
        await { vm.uiState.value.settings == store.localModels.value }
        delay(50)
        assertEquals(0, queries.get())
        vm.download(model)
        await { vm.uiState.value.progress.isNotEmpty() }
        assertEquals(42L, vm.uiState.value.settings.pending.single().downloadId)
        assertEquals(1, queries.get())
        observer.cancelAndJoin()
        delay(1_100)
        assertEquals(1, queries.get())
        vm.cancelDownload(42)
        await { !vm.uiState.value.busy }
        assertTrue(store.localModels.value.pending.isEmpty())
        assertEquals(listOf(42L), removed)
    }

    @Test
    fun `last run stats update while visible without polling downloads`() = runBlocking {
        val vm = viewModel()
        val observer = launch { vm.observeVisible() }
        stats.value = LlamaStats(10, 20.0, 30, 40.0)
        await { vm.uiState.value.stats == stats.value }
        assertEquals(0, queries.get())
        observer.cancelAndJoin()
    }

    @Test
    fun `delete requires confirmation and GPU preference persists independently`() = runBlocking {
        val target = File(temporary.root, "owner__model/test.gguf")
        target.parentFile!!.mkdirs()
        target.writeText("abc")
        val installed = InstalledModel(model, target.absolutePath)
        store.localModels.value = LocalModelSettings(installed = listOf(installed))
        val vm = viewModel()
        vm.activate(installed)
        await { !vm.uiState.value.busy }
        assertEquals(installed.path, store.localModels.value.activePath)
        vm.setUseGpu(true)
        await { !vm.uiState.value.busy }
        assertTrue(store.localModels.value.useGpu)
        vm.requestDelete(installed)
        assertTrue(target.exists())
        vm.requestDelete(null)
        vm.confirmDelete()
        assertTrue(target.exists())
        vm.requestDelete(installed)
        vm.confirmDelete()
        await { !vm.uiState.value.busy }
        assertFalse(target.exists())
        assertNull(store.localModels.value.activePath)
        assertNull(vm.uiState.value.deleteConfirmation)
        assertEquals(2, unloads)
    }

    @Test
    fun `repository validation errors are inline and failed downloads can be dismissed`() = runBlocking {
        val vm = viewModel()
        vm.onRepoChanged("invalid")
        vm.listFiles()
        await { !vm.uiState.value.busy }
        assertEquals("repo 格式必須是 owner/name", vm.uiState.value.error)
        store.localModels.value = LocalModelSettings(pending = listOf(PendingModelDownload(42, model, "Verification failed")))
        val observer = launch { vm.observeVisible() }
        await { vm.uiState.value.settings.pending.isNotEmpty() }
        assertEquals(0, queries.get())
        vm.cancelDownload(42)
        await { vm.uiState.value.settings.pending.isEmpty() && !vm.uiState.value.busy }
        assertNull(vm.uiState.value.error)
        observer.cancelAndJoin()
    }

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(5_000) { while (!condition()) delay(10) }
    }

    private class MemoryStore : SettingsStore {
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
}
