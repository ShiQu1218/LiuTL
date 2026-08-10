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
