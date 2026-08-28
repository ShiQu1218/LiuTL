package tw.luitl.noveltranslator.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.translation.TranslationProvider

class SettingsRepositoryTest {
    @Test
    fun `default uses the actual translation computer wireguard address`() {
        assertEquals("http://10.119.214.6:8787/", DEFAULT_SERVER_BASE_URL)
        assertEquals(DEFAULT_SERVER_BASE_URL, AppSettings().serverBaseUrl)
    }

    @Test
    fun `legacy assumed gateway is migrated once but an explicit gateway is preserved`() {
        assertEquals(
            DEFAULT_SERVER_BASE_URL,
            migrateStoredServerBaseUrl("http://10.6.0.1:8787/", explicitlyConfigured = null),
        )
        assertEquals(
            "http://10.6.0.1:8787/",
            migrateStoredServerBaseUrl("http://10.6.0.1:8787/", explicitlyConfigured = true),
        )
        assertEquals(
            "http://10.119.214.6:8787/",
            migrateStoredServerBaseUrl(
                "http://10.119.214.6:8787/",
                explicitlyConfigured = null,
            ),
        )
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
    fun `normalizes private HTTP base URL`() {
        assertEquals(
            "http://10.6.0.1:8787/",
            normalizeBaseUrl(" http://10.6.0.1:8787 "),
        )
        assertEquals(
            "http://server.local:8787/api/",
            normalizeBaseUrl("http://server.local:8787/api"),
        )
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
        assertTrue(error?.message.orEmpty().contains("翻譯主機"))
        assertTrue(error?.message.orEmpty().contains("8787"))
    }

    @Test
    fun `recognizes VPN LAN and CGNAT addresses`() {
        assertTrue(isPrivateHttpHost("10.6.0.1"))
        assertTrue(isPrivateHttpHost("192.168.50.10"))
        assertTrue(isPrivateHttpHost("172.31.1.2"))
        assertTrue(isPrivateHttpHost("100.64.0.8"))
        assertTrue(!isPrivateHttpHost("fcevil.com"))
    }

    @Test
    fun `saved server and token survive repository recreation`() = runTest {
        val store = MemorySettingsStore()
        val firstRepository = SettingsRepository(store)
        firstRepository.save("http://192.168.50.12:8787", " test-token ")

        val recreatedRepository = SettingsRepository(store)
        val reloaded = recreatedRepository.settings.first()

        assertEquals("http://192.168.50.12:8787/", reloaded.serverBaseUrl)
        assertEquals("test-token", reloaded.apiToken)
    }

    @Test
    fun `legacy settings receive browser translation defaults`() {
        val legacy = AppSettings(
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
        val store = MemorySettingsStore()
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
        assertTrue(error?.message.orEmpty().contains("翻譯主機"))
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
                translationModel = "custom-model",
                sourceLanguage = "en",
                targetLanguage = "zh-TW",
                displayMode = TranslationDisplayPreference.TRANSLATION,
            ),
        )
        val repository = SettingsRepository(store)

        repository.save("http://192.168.1.20:8787", " token ")

        assertEquals(
            AppSettings(
                serverBaseUrl = "http://192.168.1.20:8787/",
                apiToken = "token",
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

    override suspend fun write(settings: AppSettings) {
        state.value = settings
    }
}
