package tw.luitl.noveltranslator.network

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.BufferedSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import tw.luitl.noveltranslator.translation.TranslationProvider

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
        assertTrue(body.contains("\"provider\":\"local_server\""))
        assertFalse(body.contains("\"cacheMode\""))
        assertEquals("繁中譯文", response.translations.single().text)
        assertTrue(response.translations.single().cached)
        assertEquals("qwen3.5-9b", response.model)
    }

    @Test
    fun `accepts per item failures next to successful translations`() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"translations":[{"id":"p1","text":"譯文","cached":false,"error":null},""" +
                        """{"id":"p2","text":null,"cached":false,"error":{"code":"invalid_cloud_provider_response","message":"bad"}}],""" +
                        """"model":"qwen3.5-9b","cacheNamespace":"sha256:${"a".repeat(64)}"}""",
                ),
        )

        val response = TranslationApiClient(OkHttpClient()).translate(
            baseUrl = server.url("/").toString(),
            apiToken = "",
            payload = TranslationRequest(
                chapterKey = "sha256:chapter",
                sourceLanguage = "auto",
                targetLanguage = "zh-Hant-TW",
                items = listOf(
                    TranslationRequestItem("p1", "one"),
                    TranslationRequestItem("p2", "two"),
                ),
            ),
        )

        assertEquals("譯文", response.translations[0].text)
        assertEquals(null, response.translations[0].error)
        assertEquals(null, response.translations[1].text)
        assertEquals("invalid_cloud_provider_response", response.translations[1].error?.code)
    }

    @Test
    fun `rejects an item that has neither text nor error`() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"translations":[{"id":"p1","text":null,"cached":false}],""" +
                        """"model":"qwen3.5-9b","cacheNamespace":"sha256:${"a".repeat(64)}"}""",
                ),
        )

        val error = runCatching {
            TranslationApiClient(OkHttpClient()).translate(
                baseUrl = server.url("/").toString(),
                apiToken = "",
                payload = TranslationRequest(
                    chapterKey = "sha256:chapter",
                    sourceLanguage = "auto",
                    targetLanguage = "zh-Hant-TW",
                    items = listOf(TranslationRequestItem("p1", "one")),
                ),
            )
        }.exceptionOrNull()

        assertTrue(error is TranslationApiException)
    }

    @Test
    fun `posts page metadata as an optional translation context`() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"sha256:${"b".repeat(64)}"}""",
                ),
        )

        TranslationApiClient(OkHttpClient()).translate(
            baseUrl = server.url("/").toString(),
            apiToken = "",
            payload = TranslationRequest(
                chapterKey = "sha256:chapter",
                sourceLanguage = "ja",
                targetLanguage = "zh-Hant-TW",
                items = listOf(TranslationRequestItem("p1", "source text")),
                context = TranslationRequestContext(
                    sourceUrl = "https://novel.example/book/1/chapter/2",
                    title = "作品名稱 - 第 2 章",
                ),
            ),
        )

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"context\":{\"contentType\":\"auto\""))
        assertTrue(body.contains("\"sourceUrl\":\"https://novel.example/book/1/chapter/2\""))
        assertTrue(body.contains("\"title\":\"作品名稱 - 第 2 章\""))
        assertFalse(body.contains("\"precedingContext\""))
    }

    @Test
    fun `serializes precedingContext when provided and detects 422 extra_forbidden`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(422)
                .setBody(
                    """{"detail":[{"type":"extra_forbidden","loc":["body","precedingContext"],"msg":"Extra inputs are not permitted"}]}""",
                ),
        )

        val error = runCatching {
            TranslationApiClient(OkHttpClient()).translate(
                baseUrl = server.url("/").toString(),
                apiToken = "",
                payload = TranslationRequest(
                    chapterKey = "sha256:chapter",
                    sourceLanguage = "ja",
                    targetLanguage = "zh-Hant-TW",
                    items = listOf(TranslationRequestItem("p1", "source text")),
                    precedingContext = listOf(
                        PrecedingContextItem(source = "prev source", translation = "前文譯文"),
                    ),
                ),
            )
        }.exceptionOrNull()

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"precedingContext\":[{\"source\":\"prev source\",\"translation\":\"前文譯文\"}]"))
        assertTrue(error is TranslationApiException)
        assertEquals("preceding_context_unsupported", (error as TranslationApiException).apiErrorCode)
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

    @Test
    fun `loads cloud model catalog from the translation server with its token`() = runTest {
        val namespace = "sha256:${"a".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"defaultModel":"gpt-5.6-luna","models":[{"id":"gpt-5.6-luna","cacheNamespace":"$namespace"}]}""",
            ),
        )

        val catalog = TranslationApiClient(OkHttpClient()).fetchModelCatalog(
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            provider = tw.luitl.noveltranslator.translation.TranslationProvider.OPENAI,
        )

        val request = server.takeRequest()
        assertEquals("/v1/models?provider=openai", request.path)
        assertEquals("Bearer gateway-token", request.getHeader("Authorization"))
        assertEquals("gpt-5.6-luna", catalog.defaultModel)
    }

    @Test
    fun `loads ChatGPT Web model catalog through the existing gateway`() = runTest {
        val namespace = "sha256:${"c".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"defaultModel":"chatgpt-web","models":[{"id":"chatgpt-web","cacheNamespace":"$namespace"}]}""",
            ),
        )

        val catalog = TranslationApiClient(OkHttpClient()).fetchModelCatalog(
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            provider = tw.luitl.noveltranslator.translation.TranslationProvider.CHATGPT_WEB,
        )

        val request = server.takeRequest()
        assertEquals("/v1/models?provider=chatgpt_web", request.path)
        assertEquals("Bearer gateway-token", request.getHeader("Authorization"))
        assertEquals("chatgpt-web", catalog.defaultModel)
    }

    @Test
    fun `sends a cloud credential only to the translation server`() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"provider":"gemini","configured":true}"""),
        )

        TranslationApiClient(OkHttpClient()).saveProviderCredential(
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            provider = tw.luitl.noveltranslator.translation.TranslationProvider.GEMINI,
            apiKey = "gemini-key",
        )

        val request = server.takeRequest()
        assertEquals("/v1/providers/gemini/credential", request.path)
        assertEquals("PUT", request.method)
        assertEquals("Bearer gateway-token", request.getHeader("Authorization"))
        assertEquals("{\"apiKey\":\"gemini-key\"}", request.body.readUtf8())
    }

    @Test
    fun `sends an OpenRouter credential only to the translation server`() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"provider":"openrouter","configured":true}"""),
        )

        TranslationApiClient(OkHttpClient()).saveProviderCredential(
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            provider = tw.luitl.noveltranslator.translation.TranslationProvider.OPENROUTER,
            apiKey = "openrouter-key",
        )

        val request = server.takeRequest()
        assertEquals("/v1/providers/openrouter/credential", request.path)
        assertEquals("Bearer gateway-token", request.getHeader("Authorization"))
        assertEquals("{\"apiKey\":\"openrouter-key\"}", request.body.readUtf8())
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

    @Test
    fun `cloud timeout identifies the selected provider`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(504)
                .setBody(
                    """{"error":{"code":"cloud_provider_timeout","message":"timed out"}}""",
                ),
        )

        val error = runCatching {
            TranslationApiClient(OkHttpClient()).translate(
                baseUrl = server.url("/").toString(),
                apiToken = "gateway-token",
                payload = TranslationRequest(
                    chapterKey = "chapter",
                    sourceLanguage = "auto",
                    targetLanguage = "zh-Hant-TW",
                    items = listOf(TranslationRequestItem("p1", "source")),
                    model = "anthropic/claude-sonnet-4.6",
                    provider = TranslationProvider.OPENROUTER.wireName,
                ),
            )
        }.exceptionOrNull()

        assertTrue(error is TranslationApiException)
        assertTrue(error?.message.orEmpty().contains("OpenRouter API 翻譯逾時"))
    }

    @Test
    fun `timeout message identifies Tailscale Serve checks`() {
        val error = describeConnectionFailure(
            "https://luis.tail640157.ts.net/v1/translate".toHttpUrl(),
            SocketTimeoutException("timeout"),
        )

        assertTrue(error.message.orEmpty().contains("連線逾時"))
        assertTrue(error.message.orEmpty().contains("https://luis.tail640157.ts.net/"))
        assertTrue(error.message.orEmpty().contains("Tailscale Serve"))
        assertTrue(error.message.orEmpty().contains("TCP 443"))
    }

    @Test
    fun `refused connection keeps the original cause`() {
        val cause = ConnectException("refused")
        val error = describeConnectionFailure(
            "http://192.168.0.26:8787/health".toHttpUrl(),
            cause,
        )

        assertTrue(error.message.orEmpty().contains("連線遭拒"))
        assertEquals(cause, error.cause)
    }

    @Test
    fun `dns and missing route failures have distinct guidance`() {
        val endpoint = "https://luis.tail640157.ts.net/health".toHttpUrl()

        val dns = describeConnectionFailure(endpoint, UnknownHostException("unknown"))
        val route = describeConnectionFailure(endpoint, NoRouteToHostException("no route"))

        assertTrue(dns.message.orEmpty().contains("找不到主機"))
        assertTrue(route.message.orEmpty().contains("沒有通往該主機的路由"))
    }

    @Test
    fun `empty server URL fails before opening a socket`() = runTest {
        val error = runCatching {
            TranslationApiClient(OkHttpClient()).fetchHealth("   ")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message.orEmpty().contains("尚未設定翻譯伺服器 URL"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `connection failure is flagged`() {
        val error = describeConnectionFailure(
            "http://192.168.0.26:8787/health".toHttpUrl(),
            ConnectException("refused"),
        )

        assertTrue(error.isConnectionFailure)
    }

    @Test
    fun `invalid base url throws InvalidServerUrlException`() = runTest {
        val error = runCatching {
            TranslationApiClient(OkHttpClient()).fetchHealth("not a url")
        }.exceptionOrNull()

        assertTrue(error is InvalidServerUrlException)
    }

    @Test
    fun `503 hint names the selected provider`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody("""{"error":{"code":"cloud_provider_unavailable","message":"x"}}"""),
        )

        val error = runCatching {
            TranslationApiClient(OkHttpClient()).translate(
                baseUrl = server.url("/").toString(),
                apiToken = "gateway-token",
                payload = TranslationRequest(
                    chapterKey = "chapter",
                    sourceLanguage = "auto",
                    targetLanguage = "zh-Hant-TW",
                    items = listOf(TranslationRequestItem("p1", "source")),
                    model = "gemini-3.7-flash",
                    provider = TranslationProvider.GEMINI.wireName,
                ),
            )
        }.exceptionOrNull()

        assertTrue(error is TranslationApiException)
        assertTrue(error?.message.orEmpty().contains("Gemini目前未就緒"))
        assertFalse(error?.message.orEmpty().contains("本地 LLM"))
    }

    @Test
    fun `reads response body off the caller dispatcher`() = runTest {
        val body = ThreadRecordingResponseBody(
            """{"model":"qwen3.5-9b","cacheNamespace":"sha256:${"a".repeat(64)}"}""",
        )
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()
        val callerDispatcher = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "translation-ui-test")
        }.asCoroutineDispatcher()

        try {
            withContext(callerDispatcher) {
                TranslationApiClient(client).fetchHealth("http://translation.fixture/")
            }

            assertTrue(body.sourceThreads.isNotEmpty())
            assertFalse(body.sourceThreads.any { it == "translation-ui-test" })
        } finally {
            callerDispatcher.close()
            client.dispatcher.executorService.shutdown()
        }
    }
}

private class ThreadRecordingResponseBody(
    private val content: String,
) : ResponseBody() {
    val sourceThreads = CopyOnWriteArrayList<String>()

    override fun contentType(): MediaType = "application/json".toMediaType()

    override fun contentLength(): Long = content.toByteArray(Charsets.UTF_8).size.toLong()

    override fun source(): BufferedSource {
        sourceThreads += Thread.currentThread().name
        return Buffer().writeUtf8(content)
    }
}
