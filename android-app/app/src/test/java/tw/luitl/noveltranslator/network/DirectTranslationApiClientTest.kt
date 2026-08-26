package tw.luitl.noveltranslator.network

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.translation.directCacheNamespace

class DirectTranslationApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: DirectTranslationApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = DirectTranslationApiClient(
            client = OkHttpClient(),
            endpoints = DirectApiEndpoints(
                gemini = server.url("/v1beta/"),
                openAi = server.url("/v1/"),
                grok = server.url("/v1/"),
            ),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `loads Gemini generate-content models and keeps current built-ins`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{
                    "models":[
                        {
                            "name":"models/gemini-3.8-flash",
                            "supportedGenerationMethods":["generateContent"]
                        },
                        {
                            "name":"models/gemini-3.8-live",
                            "supportedGenerationMethods":["generateContent"]
                        },
                        {
                            "name":"models/gemini-embedding-2",
                            "supportedGenerationMethods":["embedContent"]
                        }
                    ]
                }""".trimIndent(),
            ),
        )

        val catalog = client.fetchModelCatalog(TranslationProvider.GEMINI, "gemini-key")

        assertEquals("gemini-3.7-flash", catalog.defaultModel)
        assertTrue("gemini-3.8-flash" in catalog.models.map { it.id })
        assertFalse("gemini-3.8-live" in catalog.models.map { it.id })
        val request = server.takeRequest()
        assertEquals("/v1beta/models?pageSize=1000", request.path)
        assertEquals("gemini-key", request.getHeader("x-goog-api-key"))
    }

    @Test
    fun `loads account GPT models while excluding specialized endpoints`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{
                    "data":[
                        {"id":"gpt-6-luna"},
                        {"id":"gpt-realtime-2"},
                        {"id":"text-embedding-3-small"}
                    ]
                }""".trimIndent(),
            ),
        )

        val catalog = client.fetchModelCatalog(TranslationProvider.OPENAI, "openai-key")

        assertTrue("gpt-5.6-sol" in catalog.models.map { it.id })
        assertTrue("gpt-6-luna" in catalog.models.map { it.id })
        assertFalse("gpt-realtime-2" in catalog.models.map { it.id })
        val request = server.takeRequest()
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer openai-key", request.getHeader("Authorization"))
    }

    @Test
    fun `translates with OpenAI Responses structured output`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{
                    "output":[{
                        "type":"message",
                        "content":[{
                            "type":"output_text",
                            "text":"{\"translations\":[{\"id\":\"p1\",\"text\":\"繁中譯文\"}]}"
                        }]
                    }]
                }""".trimIndent(),
            ),
        )

        val response = client.translate(
            provider = TranslationProvider.OPENAI,
            apiKey = "openai-key",
            payload = requestPayload("gpt-5.6-luna"),
        )

        assertEquals("繁中譯文", response.translations.single().text)
        assertEquals(
            directCacheNamespace(TranslationProvider.OPENAI, "gpt-5.6-luna"),
            response.cacheNamespace,
        )
        val request = server.takeRequest()
        assertEquals("/v1/responses", request.path)
        assertEquals("Bearer openai-key", request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"store\":false"))
        assertTrue(body.contains("\"json_schema\""))
        assertTrue(body.contains("\"gpt-5.6-luna\""))
    }

    @Test
    fun `translates with Gemini generateContent JSON schema`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{
                    "candidates":[{
                        "finishReason":"STOP",
                        "content":{"parts":[{
                            "text":"{\"translations\":[{\"id\":\"p1\",\"text\":\"Gemini 譯文\"}]}"
                        }]}
                    }]
                }""".trimIndent(),
            ),
        )

        val response = client.translate(
            provider = TranslationProvider.GEMINI,
            apiKey = "gemini-key",
            payload = requestPayload("gemini-3.7-flash"),
        )

        assertEquals("Gemini 譯文", response.translations.single().text)
        val request = server.takeRequest()
        assertEquals("/v1beta/models/gemini-3.7-flash:generateContent", request.path)
        assertEquals("gemini-key", request.getHeader("x-goog-api-key"))
        assertTrue(request.body.readUtf8().contains("\"responseMimeType\":\"application/json\""))
    }

    @Test
    fun `translates with Grok chat-completions structured output`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{
                    "choices":[{
                        "message":{
                            "content":"{\"translations\":[{\"id\":\"p1\",\"text\":\"Grok 譯文\"}]}"
                        }
                    }]
                }""".trimIndent(),
            ),
        )

        val response = client.translate(
            provider = TranslationProvider.GROK,
            apiKey = "grok-key",
            payload = requestPayload("grok-4.6"),
        )

        assertEquals("Grok 譯文", response.translations.single().text)
        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer grok-key", request.getHeader("Authorization"))
        assertTrue(request.body.readUtf8().contains("\"response_format\""))
    }

    private fun requestPayload(model: String): TranslationRequest = TranslationRequest(
        chapterKey = "sha256:${"a".repeat(64)}",
        sourceLanguage = "auto",
        targetLanguage = "zh-Hant-TW",
        items = listOf(TranslationRequestItem("p1", "source text")),
        model = model,
    )
}
