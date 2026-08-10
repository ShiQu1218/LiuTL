package tw.luitl.noveltranslator.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRepositoryTest {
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
        assertTrue(legacy.showOriginal)
    }

    @Test
    fun `translation settings survive repository recreation`() = runTest {
        val store = MemorySettingsStore()
        val firstRepository = SettingsRepository(store)

        firstRepository.saveTranslationSettings(
            translationModel = "local-model",
            sourceLanguage = "ja",
            targetLanguage = "zh-Hant-TW",
            showOriginal = false,
        )

        val reloaded = SettingsRepository(store).settings.first()
        assertEquals("local-model", reloaded.translationModel)
        assertEquals("ja", reloaded.sourceLanguage)
        assertEquals("zh-Hant-TW", reloaded.targetLanguage)
        assertTrue(!reloaded.showOriginal)
    }

    @Test
    fun `legacy connection save preserves translation settings`() = runTest {
        val store = MemorySettingsStore(
            AppSettings(
                translationModel = "custom-model",
                sourceLanguage = "en",
                targetLanguage = "zh-TW",
                showOriginal = false,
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
                showOriginal = false,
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
                showOriginal = false,
            ),
        )

        assertEquals(
            AppSettings(
                apiToken = "token",
                showOriginal = false,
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
                showOriginal = false,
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
