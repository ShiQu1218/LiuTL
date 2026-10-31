package tw.luitl.noveltranslator.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.local.LocalModelSettings
import tw.luitl.noveltranslator.local.InstalledModel
import tw.luitl.noveltranslator.local.PendingModelDownload
import tw.luitl.noveltranslator.local.RemoteModelFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class SettingsRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `local model records persist independently of translation settings`() = runBlocking {
        val file = temporary.root.resolve("settings.preferences_pb")
        val model = RemoteModelFile("owner/model", "model.gguf", 3, "a".repeat(64))
        val records = LocalModelSettings(
            installed = listOf(InstalledModel(model, "/models/owner__model/model.gguf")),
            pending = listOf(PendingModelDownload(42, model, "Verification failed")),
            activePath = "/models/owner__model/model.gguf",
            useGpu = true,
        )
        val firstJob = Job()
        val firstStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + firstJob)) { file }
        val first = SettingsRepository(DataStoreSettingsStore(firstStore))
        assertEquals(LocalModelSettings(), first.localModels.first())
        first.updateLocalModels { records }
        first.save(AppSettings())
        assertEquals(records, first.localModels.first())
        firstJob.cancel()
        firstJob.join()
        val secondJob = Job()
        try {
            val secondStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + secondJob)) { file }
            val second = SettingsRepository(DataStoreSettingsStore(secondStore))
            assertEquals(records, second.localModels.first())
            second.reset()
            assertEquals(records, second.localModels.first())
        } finally {
            secondJob.cancel()
            secondJob.join()
        }
    }

    @Test
    fun `on device accepts unused blank or invalid server URL without token`() {
        val repository = SettingsRepository(MemorySettingsStore())
        listOf("", "http://remote.example/").forEach { url ->
            val settings = AppSettings(serverBaseUrl = url, apiToken = "", translationProvider = TranslationProvider.ON_DEVICE)
            assertEquals(url, repository.normalize(settings).serverBaseUrl)
        }
    }

    @Test
    fun `fresh settings use on device without gateway credentials`() = runTest {
        val repository = SettingsRepository(MemorySettingsStore())
        val settings = repository.settings.first()
        assertEquals(TranslationProvider.ON_DEVICE, settings.translationProvider)
        assertEquals("", settings.translationModel)
        assertEquals(settings, repository.save(settings))
        assertEquals(TranslationProvider.ON_DEVICE, TranslationProvider.fromStored(null))
        TranslationProvider.entries.forEach {
            assertEquals(it, TranslationProvider.fromStored(it.name))
        }
        assertEquals(TranslationProvider.LOCAL_SERVER, TranslationProvider.fromStored("unknown"))
        assertTrue(!settings.translationProvider.usesCloudProvider)
        assertTrue(!settings.translationProvider.usesGatewayProvider)
    }

    @Test
    fun `default uses the deployed Tailscale Serve endpoint`() {
        assertEquals("https://luis.tail640157.ts.net/", DEFAULT_SERVER_BASE_URL)
        assertEquals(DEFAULT_SERVER_BASE_URL, AppSettings().serverBaseUrl)
    }

    @Test
    fun `all known PiVPN era endpoints migrate to Tailscale Serve`() {
        assertEquals(
            DEFAULT_SERVER_BASE_URL,
            migrateStoredServerBaseUrl("http://10.6.0.1:8787/", explicitlyConfigured = null),
        )
        assertEquals(
            DEFAULT_SERVER_BASE_URL,
            migrateStoredServerBaseUrl("http://10.6.0.1:8787/", explicitlyConfigured = true),
        )
        assertEquals(
            DEFAULT_SERVER_BASE_URL,
            migrateStoredServerBaseUrl(
                "http://10.119.214.6:8787/",
                explicitlyConfigured = null,
            ),
        )
        assertEquals(
            DEFAULT_SERVER_BASE_URL,
            migrateStoredServerBaseUrl(
                "https://luistl.duckdns.org/",
                explicitlyConfigured = true,
            ),
        )
        assertEquals(
            DEFAULT_SERVER_BASE_URL,
            migrateStoredServerBaseUrl(
                "HTTPS://LUISTL.DUCKDNS.ORG",
                explicitlyConfigured = true,
            ),
        )
        assertEquals(
            "https://other-tailnet-host.ts.net/",
            migrateStoredServerBaseUrl(
                "https://other-tailnet-host.ts.net/",
                explicitlyConfigured = true,
            ),
        )
        assertTrue(requiresStoredServerBaseUrlMigration(" https://luistl.duckdns.org/ "))
        assertTrue(requiresStoredServerBaseUrlMigration("HTTPS://LUISTL.DUCKDNS.ORG"))
        assertTrue(requiresStoredServerBaseUrlMigration("http://10.6.0.1:8787"))
        assertTrue(!requiresStoredServerBaseUrlMigration("https://other-tailnet-host.ts.net/"))
    }

    @Test
    fun `display mode migrates from legacy boolean and preserves all new modes`() {
        assertEquals(
            TranslationDisplayPreference.BILINGUAL,
            migrateDisplayMode(storedValue = null, legacyShowOriginal = true),
        )
        assertEquals(
            TranslationDisplayPreference.TRANSLATION,
            migrateDisplayMode(storedValue = null, legacyShowOriginal = false),
        )
        assertEquals(
            TranslationDisplayPreference.ORIGINAL,
            migrateDisplayMode(storedValue = "original", legacyShowOriginal = false),
        )
    }

    @Test
    fun `allows HTTP base URL only on loopback`() {
        assertEquals(
            "http://127.0.0.1:8787/",
            normalizeBaseUrl(" http://127.0.0.1:8787 "),
        )
        assertEquals("http://[::1]:8787/", normalizeBaseUrl("http://[::1]:8787"))

        val error = runCatching {
            normalizeBaseUrl("http://192.168.50.10:8787")
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `accepts public server only over HTTPS`() {
        assertEquals(
            "https://translate.example.com/",
            normalizeBaseUrl("https://translate.example.com"),
        )

        val error = runCatching {
            normalizeBaseUrl("http://translate.example.com:8787")
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `rejects an empty server address with an actionable message`() {
        val error = runCatching { normalizeBaseUrl("   ") }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("翻譯伺服器"))
        assertTrue(error?.message.orEmpty().contains("HTTPS"))
    }

    @Test
    fun `recognizes only loopback addresses for HTTP`() {
        assertTrue(isLoopbackHttpHost("localhost"))
        assertTrue(isLoopbackHttpHost("127.0.0.1"))
        assertTrue(isLoopbackHttpHost("[::1]"))
        assertTrue(!isLoopbackHttpHost("10.6.0.1"))
        assertTrue(!isLoopbackHttpHost("server.local"))
    }

    @Test
    fun `saved server and token survive repository recreation`() = runTest {
        val store = MemorySettingsStore()
        val firstRepository = SettingsRepository(store)
        firstRepository.save("https://translate.example.com", " test-token ")

        val recreatedRepository = SettingsRepository(store)
        val reloaded = recreatedRepository.settings.first()

        assertEquals("https://translate.example.com/", reloaded.serverBaseUrl)
        assertEquals("test-token", reloaded.apiToken)
    }

    @Test
    fun `legacy settings receive browser translation defaults`() {
        val legacy = AppSettings(
            translationProvider = TranslationProvider.LOCAL_SERVER,
            translationModel = DEFAULT_TRANSLATION_MODEL,
            serverBaseUrl = "https://translate.example.com/",
            apiToken = "legacy-token",
        )

        assertEquals(DEFAULT_TRANSLATION_MODEL, legacy.translationModel)
        assertEquals(DEFAULT_SOURCE_LANGUAGE, legacy.sourceLanguage)
        assertEquals(DEFAULT_TARGET_LANGUAGE, legacy.targetLanguage)
        assertEquals(TranslationDisplayPreference.BILINGUAL, legacy.displayMode)
        assertTrue(legacy.novelTerminologyMemoryEnabled)
    }

    @Test
    fun `translation settings survive repository recreation`() = runTest {
        val store = MemorySettingsStore(AppSettings(translationProvider = TranslationProvider.LOCAL_SERVER))
        val firstRepository = SettingsRepository(store)

        firstRepository.saveTranslationSettings(
            translationModel = "local-model",
            sourceLanguage = "ja",
            targetLanguage = "zh-Hant-TW",
            displayMode = TranslationDisplayPreference.ORIGINAL,
        )

        val reloaded = SettingsRepository(store).settings.first()
        assertEquals("local-model", reloaded.translationModel)
        assertEquals("ja", reloaded.sourceLanguage)
        assertEquals("zh-Hant-TW", reloaded.targetLanguage)
        assertEquals(TranslationDisplayPreference.ORIGINAL, reloaded.displayMode)
    }

    @Test
    fun `novel terminology memory setting survives repository recreation`() = runTest {
        val store = MemorySettingsStore()
        SettingsRepository(store).save(
            AppSettings(
                serverBaseUrl = "https://translate.example.com/",
                novelTerminologyMemoryEnabled = false,
            ),
        )

        assertEquals(false, SettingsRepository(store).settings.first().novelTerminologyMemoryEnabled)
    }

    @Test
    fun `cloud provider model and gateway token survive repository recreation`() = runTest {
        val store = MemorySettingsStore()
        val firstRepository = SettingsRepository(store)

        firstRepository.save(
            AppSettings(
                serverBaseUrl = "https://translate.example.com/",
                apiToken = " gateway-token ",
                translationProvider = TranslationProvider.GEMINI,
                translationModel = "gemini-3.7-flash",
            ),
        )

        val reloaded = SettingsRepository(store).settings.first()
        assertEquals(TranslationProvider.GEMINI, reloaded.translationProvider)
        assertEquals("gemini-3.7-flash", reloaded.translationModel)
        assertEquals("gateway-token", reloaded.apiToken)
    }

    @Test
    fun `manually entered cloud models persist per provider and can be removed`() = runTest {
        val store = MemorySettingsStore()
        val repository = SettingsRepository(store)
        val savedModelNames = savedModelNamesWith(
            savedModelNames = mapOf(
                TranslationProvider.GROK to listOf("grok-4.6"),
            ),
            provider = TranslationProvider.OPENROUTER,
            modelName = " anthropic/claude-sonnet-4.6 ",
        )

        repository.save(
            AppSettings(
                apiToken = "gateway-token",
                translationProvider = TranslationProvider.OPENROUTER,
                translationModel = "anthropic/claude-sonnet-4.6",
                savedModelNames = savedModelNames,
            ),
        )

        val reloaded = SettingsRepository(store).settings.first()
        assertEquals(
            listOf("anthropic/claude-sonnet-4.6"),
            reloaded.savedModelNames[TranslationProvider.OPENROUTER],
        )
        assertEquals(
            listOf("grok-4.6"),
            reloaded.savedModelNames[TranslationProvider.GROK],
        )

        repository.save(
            reloaded.copy(
                savedModelNames = reloaded.savedModelNames - TranslationProvider.OPENROUTER,
            ),
        )

        assertEquals(
            null,
            SettingsRepository(store).settings.first()
                .savedModelNames[TranslationProvider.OPENROUTER],
        )
    }

    @Test
    fun `selected cloud API provider requires a gateway token`() = runTest {
        val repository = SettingsRepository(MemorySettingsStore())

        val error = runCatching {
            repository.save(
                AppSettings(
                    translationProvider = TranslationProvider.OPENAI,
                    translationModel = "gpt-5.6-luna",
                ),
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("伺服器 Token"))
    }

    @Test
    fun `ChatGPT Web provider persists with gateway token and no API key`() = runTest {
        val store = MemorySettingsStore()
        val repository = SettingsRepository(store)

        repository.save(
            AppSettings(
                serverBaseUrl = "https://translate.example.com/",
                apiToken = " gateway-token ",
                translationProvider = TranslationProvider.CHATGPT_WEB,
                translationModel = "chatgpt-web",
            ),
        )

        val reloaded = SettingsRepository(store).settings.first()
        assertEquals(TranslationProvider.CHATGPT_WEB, reloaded.translationProvider)
        assertEquals("chatgpt-web", reloaded.translationModel)
        assertEquals("gateway-token", reloaded.apiToken)
        assertTrue(reloaded.translationProvider.usesGatewayProvider)
        assertTrue(!reloaded.translationProvider.usesCloudProvider)
    }

    @Test
    fun `cloud API save requires an explicit valid server URL`() = runTest {
        val repository = SettingsRepository(MemorySettingsStore())

        val error = runCatching {
            repository.save(
            AppSettings(
                serverBaseUrl = "",
                apiToken = "gateway-token",
                translationProvider = TranslationProvider.OPENAI,
                translationModel = "gpt-5.6-luna",
            ),
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("翻譯伺服器"))
    }

    @Test
    fun `invalid stored cloud model falls back to provider default`() = runTest {
        val store = MemorySettingsStore(
            AppSettings(
                translationProvider = TranslationProvider.GROK,
                translationModel = "qwen-local",
            ),
        )

        val settings = SettingsRepository(store).settings.first()

        assertEquals("grok-4.6", settings.translationModel)
    }

    @Test
    fun `legacy connection save preserves translation settings`() = runTest {
        val store = MemorySettingsStore(
            AppSettings(
                translationProvider = TranslationProvider.LOCAL_SERVER,
                translationModel = "custom-model",
                sourceLanguage = "en",
                targetLanguage = "zh-TW",
                displayMode = TranslationDisplayPreference.TRANSLATION,
            ),
        )
        val repository = SettingsRepository(store)

        repository.save("https://translate.example.com", " token ")

        assertEquals(
            AppSettings(
                serverBaseUrl = "https://translate.example.com/",
                apiToken = "token",
                translationProvider = TranslationProvider.LOCAL_SERVER,
                translationModel = "custom-model",
                sourceLanguage = "en",
                targetLanguage = "zh-TW",
                displayMode = TranslationDisplayPreference.TRANSLATION,
            ),
            repository.settings.first(),
        )
    }

    @Test
    fun `invalid persisted fields fall back without overwriting valid flags`() = runTest {
        val store = MemorySettingsStore(
            AppSettings(
                serverBaseUrl = "not a URL",
                apiToken = " token ",
                translationModel = " ",
                sourceLanguage = "",
                targetLanguage = "   ",
                displayMode = TranslationDisplayPreference.TRANSLATION,
            ),
        )

        assertEquals(
            AppSettings(
                apiToken = "token",
                displayMode = TranslationDisplayPreference.TRANSLATION,
            ),
            SettingsRepository(store).settings.first(),
        )
    }

    @Test
    fun `reset restores every default`() = runTest {
        val store = MemorySettingsStore(
            AppSettings(
                serverBaseUrl = "https://translate.example.com/",
                apiToken = "token",
                translationProvider = TranslationProvider.LOCAL_SERVER,
                translationModel = "custom-model",
                sourceLanguage = "en",
                targetLanguage = "zh-TW",
                displayMode = TranslationDisplayPreference.TRANSLATION,
            ),
        )
        val repository = SettingsRepository(store)

        assertEquals(AppSettings(), repository.reset())
        assertEquals(AppSettings(), repository.settings.first())
    }

    @Test
    fun `observing defaults does not overwrite stored settings`() = runTest {
        val store = MemorySettingsStore(
            AppSettings("https://translate.example.com/", "persisted-token"),
        )

        val repository = SettingsRepository(store)

        assertEquals(
            AppSettings("https://translate.example.com/", "persisted-token"),
            repository.settings.first(),
        )
    }
}

private class MemorySettingsStore(initial: AppSettings = AppSettings()) : SettingsStore {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state
    private val models = MutableStateFlow(LocalModelSettings())
    override val localModels: Flow<LocalModelSettings> = models

    override suspend fun updateLocalModels(transform: (LocalModelSettings) -> LocalModelSettings) {
        models.value = transform(models.value)
    }

    override suspend fun write(settings: AppSettings) {
        state.value = settings
    }
}
