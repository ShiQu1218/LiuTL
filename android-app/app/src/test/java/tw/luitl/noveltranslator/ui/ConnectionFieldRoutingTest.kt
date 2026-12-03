package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import tw.luitl.noveltranslator.translation.TranslationProvider

class ConnectionFieldRoutingTest {
    private val stored = NovelUiState(
        serverBaseUrl = "https://translate.example.com/",
        apiToken = "server-token",
        directApiBaseUrl = "https://api.vendor.example/v1/",
        directApiKey = "vendor-key",
    )

    @Test
    fun `editing in direct mode never touches the server slot`() {
        val edited = stored.copy(translationProvider = TranslationProvider.OPENAI_COMPATIBLE)
            .withRequestBaseUrl("https://other.vendor.example/v1")
            .withRequestApiToken("new-vendor-key")

        assertEquals("https://translate.example.com/", edited.serverBaseUrl)
        assertEquals("server-token", edited.apiToken)
        assertEquals("https://other.vendor.example/v1", edited.requestBaseUrl)
        assertEquals("new-vendor-key", edited.requestApiToken)
    }

    @Test
    fun `editing in server mode never touches the direct slot`() {
        val edited = stored.copy(translationProvider = TranslationProvider.CHATGPT_WEB)
            .withRequestBaseUrl("https://other.example.com/")
            .withRequestApiToken("new-server-token")

        assertEquals("https://api.vendor.example/v1/", edited.directApiBaseUrl)
        assertEquals("vendor-key", edited.directApiKey)
        assertEquals("new-server-token", edited.requestApiToken)
    }

    @Test
    fun `switching provider shows the other slot instead of the typed token`() {
        val server = stored.copy(translationProvider = TranslationProvider.LOCAL_SERVER)

        assertEquals("server-token", server.requestApiToken)
        assertEquals(
            "vendor-key",
            server.copy(translationProvider = TranslationProvider.OPENAI_COMPATIBLE).requestApiToken,
        )
    }
}
