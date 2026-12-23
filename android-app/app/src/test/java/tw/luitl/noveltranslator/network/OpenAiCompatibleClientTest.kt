package tw.luitl.noveltranslator.network

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import tw.luitl.noveltranslator.translation.FailureKind
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.translation.classifyTranslationFailure

class OpenAiCompatibleClientTest {
    private lateinit var server: MockWebServer
    private val client = TranslationApiClient(OkHttpClient())

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun request(vararg items: Pair<String, String>) = TranslationRequest(
        chapterKey = "c",
        sourceLanguage = "auto",
        targetLanguage = "zh-Hant-TW",
        items = items.map { TranslationRequestItem(it.first, it.second) },
        model = "default",
        provider = TranslationProvider.OPENAI_COMPATIBLE.wireName,
    )

    private fun completion(content: String, finish: String = "stop") = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(
            """{"choices":[{"finish_reason":"$finish","message":{"role":"assistant",""" +
                """"content":${JsonPrimitive(content)},""" +
                """"reasoning_content":"{\"translations\":[{\"id\":\"wrong\",\"text\":\"x\"}]}"}}]}""",
        )

    @Test
    fun `api root accepts urls with or without v1 and trailing slash`() {
        listOf("https://h.example/v1", "https://h.example/v1/", "https://h.example", "https://h.example/").forEach {
            assertEquals("https://h.example/v1", openAiApiRoot(it).toString())
        }
        assertEquals("https://h.example/api/v1", openAiApiRoot("https://h.example/api/").toString())
    }

    @Test
    fun `translate posts server equivalent chat completion and ignores reasoning content`() = runTest {
        server.enqueue(completion("""{"translations":[{"id":"p1","text":"騎士拔出劍。"}]}"""))

        val response = client.translate(
            server.url("/v1/").toString(),
            "secret-key",
            request("p1" to "The knight drew his sword."),
        )

        val recorded = server.takeRequest()
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer secret-key", recorded.getHeader("Authorization"))
        val body = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("default", body.getValue("model").jsonPrimitive.content)
        assertEquals(OPENAI_COMPATIBLE_MAX_TOKENS, body.getValue("max_tokens").jsonPrimitive.content.toInt())
        assertEquals("true", body.getValue("stream").jsonPrimitive.content)
        assertEquals(
            "json_schema",
            body.getValue("response_format").jsonObject.getValue("type").jsonPrimitive.content,
        )
        assertEquals("騎士拔出劍。", response.translations.single().text)
        assertEquals("default", response.model)
        assertTrue(response.cacheNamespace.matches(Regex("^sha256:[0-9a-f]{64}$")))
    }

    private fun sse(vararg events: String) =
        events.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"

    @Test
    fun `streamed deltas are joined as utf8 across one byte chunks and reasoning is ignored`() = runTest {
        val answer = """{"translations":[{"id":"p1","text":"騎士拔出劍。"}]}"""
        val deltas = answer.chunked(5).map { """{"choices":[{"delta":{"content":${JsonPrimitive(it)}}}]}""" }
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setChunkedBody(
                    sse(
                        """{"choices":[{"delta":{"reasoning_content":"思考{\"translations\":[]}"}}]}""",
                        *deltas.toTypedArray(),
                        """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
                    ),
                    1,
                ),
        )

        val response = client.translate(server.url("/").toString(), "k", request("p1" to "The knight drew his sword."))

        assertEquals("騎士拔出劍。", response.translations.single().text)
        assertEquals("text/event-stream, application/json", server.takeRequest().getHeader("Accept"))
    }

    @Test
    fun `non json bodies and stream error events become clear errors`() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody("error code: 524"))
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(sse("""{"error":{"message":"model crashed"}}""")),
        )
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(sse("""{"choices":[{"delta":{"content":"{"}}]}""", """{"choices":[{"delta":{},"finish_reason":"length"}]}""")),
        )
        val base = server.url("/").toString()

        val nonJson = failureOf { client.translate(base, "k", request("p" to "x")) }
        assertTrue(nonJson.message.orEmpty().contains("error code: 524"))
        val streamError = failureOf { client.translate(base, "k", request("p" to "x")) }
        assertTrue(streamError.message.orEmpty().contains("model crashed"))
        val length = failureOf { client.translate(base, "k", request("p" to "x")) }
        assertEquals("incomplete_model_response", length.apiErrorCode)
    }

    @Test
    fun `incomplete batch is split in half like the server`() = runTest {
        server.enqueue(completion("", finish = "length"))
        server.enqueue(completion("""{"translations":[{"id":"a","text":"甲"}]}"""))
        server.enqueue(completion("""{"translations":[{"id":"b","text":"乙"}]}"""))

        val response = client.translate(server.url("/").toString(), "k", request("a" to "A", "b" to "B"))

        assertEquals(listOf("甲", "乙"), response.translations.map { it.text })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `split retry stops at the per batch call budget and keeps translated segments`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ids = Regex("seg[0-9]").findAll(request.body.readUtf8()).map { it.value }.toSet()
                // Multi-item batches always run out of tokens; single items succeed.
                return if (ids.size > 1) {
                    completion("", finish = "length")
                } else {
                    completion("""{"translations":[{"id":"${ids.single()}","text":"T"}]}""")
                }
            }
        }

        // Unbounded, halving 6 items down to singles would cost 11 calls.
        val response = client.translate(
            server.url("/").toString(),
            "k",
            request(*Array(6) { "seg$it" to "source $it" }),
        )

        assertEquals(OPENAI_COMPATIBLE_MAX_CALLS_PER_BATCH, server.requestCount)
        assertEquals(listOf("T", "T", "T", null, null, null), response.translations.map { it.text })
        assertEquals(
            listOf(null, null, null, "retry_budget_exhausted", "retry_budget_exhausted", "retry_budget_exhausted"),
            response.translations.map { it.error?.code },
        )
    }

    @Test
    fun `one segment with unusable output fails alone while the paid rest is kept`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ids = Regex("seg[0-9]").findAll(request.body.readUtf8()).map { it.value }.toList()
                if ("seg1" in ids) return completion("not json at all")
                return completion(
                    ids.joinToString(",", """{"translations":[""", "]}") { """{"id":"$it","text":"T$it"}""" },
                )
            }
        }

        val response = client.translate(
            server.url("/").toString(),
            "k",
            request("seg0" to "a", "seg1" to "b", "seg2" to "c"),
        )

        assertEquals(listOf("Tseg0", null, "Tseg2"), response.translations.map { it.text })
        assertEquals("invalid_model_response", response.translations[1].error?.code)
    }

    @Test
    fun `batch wide error stops further calls and fails the untried segments`() = runTest {
        server.enqueue(completion("", finish = "length"))
        server.enqueue(completion("", finish = "length"))
        server.enqueue(completion("""{"translations":[{"id":"a","text":"甲"}]}"""))
        server.enqueue(MockResponse().setResponseCode(429))

        val response = client.translate(
            server.url("/").toString(),
            "k",
            request("a" to "A", "b" to "B", "c" to "C"),
        )

        assertEquals(4, server.requestCount)
        assertEquals(listOf("甲", null, null), response.translations.map { it.text })
        assertEquals(
            listOf(null, "openai_compatible_error", "openai_compatible_error"),
            response.translations.map { it.error?.code },
        )
    }

    @Test
    fun `only errors that fail every later call are batch wide`() {
        val root = "https://example.com/v1/".toHttpUrl()
        val batchWide = listOf(401, 403, 402, 404, 429).map { openAiHttpError(it, root) } +
            describeOpenAiConnectionFailure(root, SocketTimeoutException()) +
            describeOpenAiConnectionFailure(root, ConnectException()) +
            TranslationApiException("budget", apiErrorCode = "retry_budget_exhausted")
        val partOnly = listOf(400, 408, 413, 500, 502, 503, 504, 524).map { openAiHttpError(it, root) } +
            TranslationApiException("bad", apiErrorCode = "invalid_model_response")

        assertEquals(List(batchWide.size) { true }, batchWide.map { it.isBatchWide() })
        assertEquals(List(partOnly.size) { false }, partOnly.map { it.isBatchWide() })
    }

    @Test
    fun `error specific to one part fails only that part and the rest is still sent`() = runTest {
        // Like the server's cloud policy: a gateway error (e.g. a long part hitting the node's
        // request limit) is not batch-wide, so the sibling part is still translated.
        server.enqueue(completion("", finish = "length"))
        server.enqueue(completion("", finish = "length"))
        server.enqueue(completion("""{"translations":[{"id":"a","text":"甲"}]}"""))
        server.enqueue(MockResponse().setResponseCode(524))
        server.enqueue(completion("""{"translations":[{"id":"c","text":"丙"}]}"""))

        val response = client.translate(
            server.url("/").toString(),
            "k",
            request("a" to "A", "b" to "B", "c" to "C"),
        )

        assertEquals(5, server.requestCount)
        assertEquals(listOf("甲", null, "丙"), response.translations.map { it.text })
        assertEquals("openai_compatible_upstream_error", response.translations[1].error?.code)
    }

    @Test
    fun `batch with no translated segment still fails as a whole`() = runTest {
        server.enqueue(completion("not json"))
        server.enqueue(completion("not json"))
        server.enqueue(completion("not json"))

        val failure = failureOf {
            client.translate(server.url("/").toString(), "k", request("a" to "A", "b" to "B"))
        }

        assertEquals("invalid_model_response", failure.apiErrorCode)
    }

    @Test
    fun `model list comes from GET models`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"object":"list","data":[{"id":"default"},{"id":"lfm3-1.7b"}]}""",
            ),
        )
        val catalog = client.fetchModelCatalog(
            server.url("/v1").toString(),
            "k",
            TranslationProvider.OPENAI_COMPATIBLE,
        )
        assertEquals("/v1/models", server.takeRequest().path)
        assertEquals("default", catalog.defaultModel)
        assertEquals(listOf("default", "lfm3-1.7b"), catalog.models.map { it.id })
    }

    @Test
    fun `401 404 and timeouts map to clear failures`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(404))
        val provider = TranslationProvider.OPENAI_COMPATIBLE
        val base = server.url("/").toString()

        val unauthorized = failureOf { client.translate(base, "bad", request("p" to "x")) }
        assertEquals(FailureKind.UNAUTHORIZED, classifyTranslationFailure(unauthorized, provider).kind)
        assertEquals("API 金鑰不正確", classifyTranslationFailure(unauthorized, provider).title)

        val notFound = failureOf { client.translate(base, "k", request("p" to "x")) }
        assertEquals(FailureKind.MISCONFIGURED, classifyTranslationFailure(notFound, provider).kind)
        assertTrue(notFound.message.orEmpty().contains("/v1/chat/completions"))

        server.enqueue(MockResponse().setResponseCode(502).setBody("error code: 502"))
        val upstream = failureOf { client.translate(base, "k", request("p" to "x")) }
        assertEquals(FailureKind.REJECTED, classifyTranslationFailure(upstream, provider).kind)
        assertTrue(upstream.message.orEmpty().contains("上游模型節點"))

        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val slowClient = TranslationApiClient(OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).build())
        val timeout = failureOf { slowClient.translate(base, "k", request("p" to "x")) }
        assertEquals(FailureKind.TIMEOUT, classifyTranslationFailure(timeout, provider).kind)
    }

    @Test
    fun `parser ports server fallbacks`() {
        val expected = mapOf("a" to "A", "b" to "B")
        assertEquals(
            expected.mapValues { "譯" + it.value },
            parseOpenAiTranslations(
                "<think>{\"translations\":[]}</think>```json\n{\"items\":[{\"id\":\"a\",\"translation\":\"譯A\"},{\"id\":\"b\",\"text\":\"譯B\"}]}\n```",
                expected,
            ),
        )
        assertEquals(
            mapOf("a" to "甲", "b" to "乙"),
            parseOpenAiTranslations("Sure! {\"a\":\"甲\",\"b\":\"乙\"} done", expected),
        )
        assertEquals(
            mapOf("a" to "甲", "b" to "乙"),
            parseOpenAiTranslations("a: 翻譯：甲\nb: \"乙\"", expected),
        )
        assertEquals("正文", cleanTranslationText("正文\n\n譯註：補充", "Body"))
        val skill = "技能：火球\n說明：燒傷敵人"
        assertEquals(skill, cleanTranslationText(skill, "Skill: Fireball\nDescription: burns"))
        assertEquals("翻譯：你好", cleanTranslationText("翻譯：你好", "通訳：こんにちは"))
        assertFalse(runCatching { parseOpenAiTranslations("{\"a\":\"甲\"}", expected) }.isSuccess)
    }

    @Test
    fun `chat completion request applies target language Cantonese rules for zh-CN and zh-Hant-TW`() {
        val twRequest = chatCompletionRequest(
            request("p1" to "佢唔係喺呢度。").copy(
                targetLanguage = "zh-Hant-TW",
                context = TranslationRequestContext(contentType = "auto", title = "Story - Chapter 1"),
            ),
        )
        val twSystem = twRequest.getValue("messages").let { it as kotlinx.serialization.json.JsonArray }[0]
            .jsonObject.getValue("content").jsonPrimitive.content
        assertTrue(twSystem.contains("繁體中文／台灣正體書面語"))
        assertTrue(twSystem.contains("唔、係、嘅、咗、佢、喺"))
        assertTrue(twSystem.contains("This is fiction."))

        val cnRequest = chatCompletionRequest(
            request("p1" to "佢唔係喺呢度。").copy(targetLanguage = "zh-CN"),
        )
        val cnSystem = cnRequest.getValue("messages").let { it as kotlinx.serialization.json.JsonArray }[0]
            .jsonObject.getValue("content").jsonPrimitive.content
        assertTrue(cnSystem.contains("简体中文书面语"))
        assertTrue(cnSystem.contains("唔、係、嘅、咗、佢、喺"))
        assertTrue(cnSystem.contains("Never use Traditional Chinese characters."))
    }

    private suspend fun failureOf(block: suspend () -> Unit): TranslationApiException {
        try {
            block()
        } catch (error: TranslationApiException) {
            return error
        }
        fail("expected TranslationApiException")
        error("unreachable")
    }
}
