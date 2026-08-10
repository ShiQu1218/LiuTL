package tw.luitl.noveltranslator.network

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TranslationApiClientTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `posts expected contract and accepts cache metadata`() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"translations":[{"id":"p1","text":"繁中譯文","cached":true}],"model":"qwen3.5-9b","cacheNamespace":"sha256:${"a".repeat(64)}"}""",
                ),
        )
        val client = TranslationApiClient(OkHttpClient())

        val response = client.translate(
            baseUrl = server.url("/").toString(),
            apiToken = "secret-token",
            payload = TranslationRequest(
                chapterKey = "sha256:chapter",
                sourceLanguage = "auto",
                targetLanguage = "zh-Hant-TW",
                items = listOf(TranslationRequestItem("p1", "source text")),
            ),
        )

        val request = server.takeRequest()
        assertEquals("/v1/translate", request.path)
        assertEquals("Bearer secret-token", request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"targetLanguage\":\"zh-Hant-TW\""))
        assertTrue(body.contains("\"chapterKey\":\"sha256:chapter\""))
        assertTrue(body.contains("\"model\":\"qwen3.5-9b\""))
        assertEquals("繁中譯文", response.translations.single().text)
        assertTrue(response.translations.single().cached)
        assertEquals("qwen3.5-9b", response.model)
    }

    @Test
    fun `loads and validates selectable model catalog`() = runTest {
        val namespaceA = "sha256:${"a".repeat(64)}"
        val namespaceB = "sha256:${"b".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"defaultModel":"qwen3.5-9b","models":[{"id":"qwen3.5-9b","cacheNamespace":"$namespaceA"},{"id":"gemma-local","cacheNamespace":"$namespaceB"}]}""",
            ),
        )

        val catalog = TranslationApiClient(OkHttpClient())
            .fetchModelCatalog(server.url("/").toString())

        assertEquals("/v1/models", server.takeRequest().path)
        assertEquals("qwen3.5-9b", catalog.defaultModel)
        assertEquals(listOf("qwen3.5-9b", "gemma-local"), catalog.models.map { it.id })
    }

    @Test(expected = TranslationApiException::class)
    fun `rejects response from a different model`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"other-model","cacheNamespace":"sha256:${"a".repeat(64)}"}""",
            ),
        )

        TranslationApiClient(OkHttpClient()).translate(
            baseUrl = server.url("/").toString(),
            apiToken = "",
            payload = TranslationRequest(
                chapterKey = "chapter",
                sourceLanguage = "auto",
                targetLanguage = "zh-Hant-TW",
                items = listOf(TranslationRequestItem("p1", "source")),
                model = "qwen3.5-9b",
            ),
        )
    }

    @Test(expected = TranslationApiException::class)
    fun `rejects mismatched response IDs`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"wrong","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"sha256:${"a".repeat(64)}"}""",
            ),
        )

        TranslationApiClient(OkHttpClient()).translate(
            baseUrl = server.url("/").toString(),
            apiToken = "",
            payload = TranslationRequest(
                chapterKey = "chapter",
                sourceLanguage = "auto",
                targetLanguage = "zh-Hant-TW",
                items = listOf(TranslationRequestItem("expected", "source")),
            ),
        )
    }

    @Test
    fun `rejects duplicate request IDs before network call`() = runTest {
        val error = runCatching {
            TranslationApiClient(OkHttpClient()).translate(
                baseUrl = server.url("/").toString(),
                apiToken = "",
                payload = TranslationRequest(
                    chapterKey = "chapter",
                    sourceLanguage = "auto",
                    targetLanguage = "zh-Hant-TW",
                    items = listOf(
                        TranslationRequestItem("duplicate", "first"),
                        TranslationRequestItem("duplicate", "second"),
                    ),
                ),
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertEquals(0, server.requestCount)
    }
}
