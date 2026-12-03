package tw.luitl.noveltranslator.translation

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tw.luitl.noveltranslator.cache.CachedTranslationEntity
import tw.luitl.noveltranslator.cache.TranslationCache
import tw.luitl.noveltranslator.local.LocalTranslator
import tw.luitl.noveltranslator.network.TranslationRequest
import tw.luitl.noveltranslator.network.TranslationResponse
import tw.luitl.noveltranslator.network.TranslationResponseItem
import tw.luitl.noveltranslator.network.TranslationApiClient

class TranslationEngineTest {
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
    fun `on device translates and restores with local namespace without network calls`() = runTest {
        var namespace = "on-device:first:1"
        val requests = mutableListOf<TranslationRequest>()
        val local = object : LocalTranslator {
            override suspend fun cacheNamespace() = namespace
            override suspend fun translate(request: TranslationRequest): TranslationResponse {
                requests += request
                return TranslationResponse(
                    request.items.map { TranslationResponseItem(it.id, "translated:${it.text}", false) },
                    "test.gguf", namespace,
                )
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network call") }.build()
        val engine = TranslationEngine(TranslationApiClient(client), MemoryTranslationCache(), localTranslator = local)
        val options = TranslationOptions(provider = TranslationProvider.ON_DEVICE)
        val snapshot = PageSnapshot(
            1, "https://example.com/chapter", "Chapter",
            (0 until 20).map { PageParagraph("p$it", "$it".padEnd(100, 'x'), it, isVisible = it < 6) },
        )
        val result = engine.translateViewport(snapshot, "", "", render = { true }, options = options)
        assertEquals(8, result.translatedCount)
        assertEquals(listOf(4, 4), requests.map { it.items.size })
        assertTrue(requests.all { it.provider == "on_device" })
        val restore = engine.restoreCached(snapshot, "https://changed.example/", options = options, render = { true })
        assertEquals(8, restore.restoredCount)
        namespace = "on-device:second:1"
        assertEquals(0, engine.restoreCached(snapshot, "", options = options, render = { true }).restoredCount)
        assertTrue(engine.fetchModelCatalog("", provider = TranslationProvider.ON_DEVICE).models.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `on device limits characters and isolates ephemeral cache when model changes`() = runTest {
        var namespace = "on-device:first:1"
        val sizes = mutableListOf<Int>()
        val local = object : LocalTranslator {
            override suspend fun cacheNamespace() = namespace
            override suspend fun translate(request: TranslationRequest): TranslationResponse {
                sizes += request.items.sumOf { it.text.length }
                return TranslationResponse(
                    request.items.map { TranslationResponseItem(it.id, "translated", false) },
                    "test.gguf", namespace,
                )
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network call") }.build()
        val engine = TranslationEngine(TranslationApiClient(client), MemoryTranslationCache(), localTranslator = local)
        val options = TranslationOptions(provider = TranslationProvider.ON_DEVICE, cacheMode = TranslationCacheMode.EPHEMERAL)
        val snapshot = PageSnapshot(
            1, "https://example.com/chapter", "Chapter",
            (0 until 4).map { PageParagraph("p$it", "$it".padEnd(1100, 'x'), it, isVisible = true) },
        )
        assertEquals(4, engine.translateViewport(snapshot, "", "", render = { true }, options = options).translatedCount)
        assertEquals(listOf(2200, 2200), sizes)
        assertEquals(0, engine.translateViewport(snapshot, "", "", render = { true }, options = options).translatedCount)
        namespace = "on-device:second:1"
        assertEquals(4, engine.translateViewport(snapshot, "", "", render = { true }, options = options).translatedCount)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `translates visible first and restores by source hash with new DOM IDs`() = runTest {
        val namespace = "sha256:${"a".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"status":"ok","model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"old-1","text":"譯文一","cached":false},{"id":"old-2","text":"譯文二","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val cache = MemoryTranslationCache()
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
            batchSize = 8,
            prefetchCount = 1,
            clock = { 123L },
        )
        val original = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/chapter/1",
            title = "Chapter 1",
            paragraphs = listOf(
                PageParagraph("old-1", "first source", 0, isVisible = true),
                PageParagraph("old-2", "second source", 1, isVisible = false),
                PageParagraph("old-3", "third source", 2, isVisible = false),
            ),
        )
        val firstRender = mutableListOf<RenderedTranslation>()

        val translated = engine.translateViewport(
            snapshot = original,
            baseUrl = server.url("/").toString(),
            apiToken = "",
            render = { items -> firstRender += items; true },
        )

        assertEquals(2, translated.translatedCount)
        assertEquals(listOf("old-1", "old-2"), firstRender.map { it.paragraphId })
        assertEquals(2, cache.entries.size)

        val reopened = original.copy(
            generation = 2,
            paragraphs = listOf(
                PageParagraph("new-8", "first source", 8, isVisible = true),
                PageParagraph("new-9", "second source", 9, isVisible = true),
            ),
        )
        val restoredItems = mutableListOf<RenderedTranslation>()
        server.enqueue(MockResponse().setResponseCode(503))
        val reopenedEngine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
            clock = { 456L },
        )
        val restored = reopenedEngine.restoreCached(
            reopened,
            server.url("/").toString(),
        ) { items ->
            restoredItems += items
            true
        }

        assertEquals(2, restored.restoredCount)
        assertEquals(listOf("new-8", "new-9"), restoredItems.map { it.paragraphId })
        assertEquals(listOf("譯文一", "譯文二"), restoredItems.map { it.translatedText })
    }

    @Test
    fun `novel context accepts the authoritative post namespace without a health retry`() = runTest {
        val namespace = "sha256:${"c".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(),
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/books/skyline/chapter/1",
            title = "Skyline — Chapter 1",
            paragraphs = listOf(PageParagraph("p1", "source", 0, isVisible = true)),
        )

        val result = engine.translateViewport(
            snapshot,
            server.url("/").toString(),
            "",
            { true },
        )

        assertEquals(1, result.translatedCount)
        assertEquals("/v1/translate", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `disabled novel terminology memory preserves automatic novel detection with session retention`() = runTest {
        val namespace = "sha256:${"f".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val result = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(),
        ).translateViewport(
            snapshot = PageSnapshot(
                generation = 1,
                pageUrl = "https://novel.example/books/skyline/chapter/1",
                title = "Skyline — Chapter 1",
                paragraphs = listOf(PageParagraph("p1", "source", 0, isVisible = true)),
            ),
            baseUrl = server.url("/").toString(),
            apiToken = "",
            options = TranslationOptions(
                contentType = "auto",
                retention = "scope",
                novelTerminologyMemoryEnabled = false,
            ),
            render = { true },
        )

        assertEquals(1, result.translatedCount)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"contentType\":\"auto\""))
        assertTrue(body.contains("\"retention\":\"session\""))
    }

    @Test
    fun `disabled novel terminology memory leaves non novel retention unchanged`() = runTest {
        val namespace = "sha256:${"e".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(),
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://reader:secret@docs.example/reference/install?access_token=private#part-2",
            title = "T".repeat(700),
            paragraphs = listOf(PageParagraph("p1", "source", 0, isVisible = true)),
        )

        val result = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = server.url("/").toString(),
            apiToken = "",
            options = TranslationOptions(
                contentType = "technical",
                scopeId = "docs-v1",
                retention = "scope",
                novelTerminologyMemoryEnabled = false,
                author = "A".repeat(300),
            ),
            render = { true },
        )

        assertEquals(1, result.translatedCount)
        assertEquals(1, server.requestCount)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"contentType\":\"technical\""))
        assertTrue(body.contains("\"scopeId\":\"docs-v1\""))
        assertTrue(body.contains("\"retention\":\"scope\""))
        assertTrue(body.contains("\"sourceUrl\":\"https://docs.example/reference/install\""))
        assertTrue(!body.contains("\"title\""))
        assertTrue(!body.contains("\"author\""))
        assertTrue(!body.contains("reader:secret"))
        assertTrue(!body.contains("access_token"))
    }

    @Test
    fun `ephemeral translations bypass Room cache and force session retention`() = runTest {
        val namespace = "sha256:${"e".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"即時譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val baseUrl = server.url("/").toString()
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/books/private/chapter/1",
            title = "Private — Chapter 1",
            paragraphs = listOf(PageParagraph("p1", "source", 0, isVisible = true)),
        )
        val cache = MemoryTranslationCache().apply {
            entries += CachedTranslationEntity(
                serverBaseKey = serverBaseKeyFor(baseUrl),
                serverNamespace = namespace,
                chapterKey = snapshot.chapterKey,
                sourceHash = sha256("source"),
                targetLanguage = TARGET_LANGUAGE,
                translatedText = "舊快取譯文",
                updatedAtEpochMillis = 1L,
            )
        }
        val rendered = mutableListOf<RenderedTranslation>()

        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
        )
        val result = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = baseUrl,
            apiToken = "",
            options = TranslationOptions(
                contentType = "technical",
                retention = "scope",
                cacheMode = TranslationCacheMode.EPHEMERAL,
            ),
            render = { translations ->
                rendered += translations
                true
            },
        )

        assertEquals(1, result.translatedCount)
        assertEquals(listOf("即時譯文"), rendered.map { it.translatedText })
        assertEquals(listOf("舊快取譯文"), cache.entries.map { it.translatedText })
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"cacheMode\":\"ephemeral\""))
        assertTrue(body.contains("\"retention\":\"session\""))

        val restored = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = baseUrl,
            apiToken = "",
            options = TranslationOptions(
                contentType = "technical",
                retention = "scope",
                cacheMode = TranslationCacheMode.EPHEMERAL,
            ),
            render = { translations ->
                rendered += translations
                true
            },
        )

        assertEquals(1, restored.restoredCount)
        assertEquals(0, restored.translatedCount)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `falls back when an older server rejects the optional context field`() = runTest {
        val namespace = "sha256:${"d".repeat(64)}"
        server.enqueue(
            MockResponse()
                .setResponseCode(422)
                .setBody(
                    """{"detail":[{"type":"extra_forbidden","loc":["body","context"],"msg":"Extra inputs are not permitted"}]}""",
                ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"舊伺服器譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(),
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/books/skyline/chapter/1",
            title = "Skyline — Chapter 1",
            paragraphs = listOf(PageParagraph("p1", "source", 0, isVisible = true)),
        )

        val result = engine.translateViewport(
            snapshot,
            server.url("/").toString(),
            "",
            { true },
        )

        assertEquals(1, result.translatedCount)
        val firstRequest = server.takeRequest().body.readUtf8()
        val secondRequest = server.takeRequest().body.readUtf8()
        assertTrue(firstRequest.contains("\"context\""))
        assertTrue(!secondRequest.contains("\"context\""))
    }

    @Test
    fun `namespace mismatch is discarded and retried automatically`() = runTest {
        val namespaceA = "sha256:${"a".repeat(64)}"
        val namespaceB = "sha256:${"b".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"model":"qwen3.5-9b","cacheNamespace":"$namespaceA"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespaceB"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespaceB"}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(),
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/chapter/retry",
            title = "Retry",
            paragraphs = listOf(PageParagraph("p1", "source", 0, isVisible = true)),
        )

        val retried = engine.translateViewport(
            snapshot,
            server.url("/").toString(),
            "",
            { true },
        )
        assertEquals(1, retried.translatedCount)
    }

    @Test
    fun `offline fallback namespace is not mixed with authoritative post namespace`() = runTest {
        val namespaceA = "sha256:${"a".repeat(64)}"
        val namespaceB = "sha256:${"b".repeat(64)}"
        val cache = MemoryTranslationCache().apply {
            namespaces[
                namespaceStateKeyFor(
                    serverBaseKeyFor(server.url("/").toString()),
                    DEFAULT_TRANSLATION_MODEL,
                )
            ] = namespaceA
            entries += CachedTranslationEntity(
                serverBaseKey = serverBaseKeyFor(server.url("/").toString()),
                serverNamespace = namespaceA,
                chapterKey = chapterKeyFor("https://novel.example/chapter/fallback"),
                sourceHash = sha256("cached source"),
                targetLanguage = TARGET_LANGUAGE,
                translatedText = "舊命名空間譯文",
                updatedAtEpochMillis = 1L,
            )
        }
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p2","text":"新譯文二","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespaceB"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"新譯文一","cached":false},{"id":"p2","text":"新譯文二","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespaceB"}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/chapter/fallback",
            title = "Fallback",
            paragraphs = listOf(
                PageParagraph("p1", "cached source", 0, isVisible = true),
                PageParagraph("p2", "new source", 1, isVisible = true),
            ),
        )
        val firstRender = mutableListOf<RenderedTranslation>()

        val retry = engine.translateViewport(
            snapshot,
            server.url("/").toString(),
            "",
            { translations -> firstRender += translations; true },
        )

        assertEquals(2, retry.translatedCount)
        assertEquals(
            listOf("舊命名空間譯文", "新譯文一", "新譯文二"),
            firstRender.map { it.translatedText },
        )
        assertEquals(2, cache.entries.count { it.serverNamespace == namespaceB })
    }

    @Test
    fun `confirmed namespace survives engine recreation even without translations in it`() = runTest {
        val namespaceA = "sha256:${"a".repeat(64)}"
        val namespaceB = "sha256:${"b".repeat(64)}"
        val baseUrl = server.url("/").toString()
        val pageUrl = "https://novel.example/chapter/namespace-state"
        val cache = MemoryTranslationCache().apply {
            entries += CachedTranslationEntity(
                serverBaseKey = serverBaseKeyFor(baseUrl),
                serverNamespace = namespaceA,
                chapterKey = chapterKeyFor(pageUrl),
                sourceHash = sha256("source"),
                targetLanguage = TARGET_LANGUAGE,
                translatedText = "舊譯文",
                updatedAtEpochMillis = 1L,
            )
        }
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = pageUrl,
            title = "Namespace state",
            paragraphs = listOf(PageParagraph("p1", "source", 0, isVisible = true)),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"model":"qwen3.5-9b","cacheNamespace":"$namespaceB"}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(503))

        val onlineEngine = TranslationEngine(
            TranslationApiClient(OkHttpClient()),
            cache,
            clock = { 100L },
        )
        assertEquals(0, onlineEngine.restoreCached(snapshot, baseUrl) { true }.restoredCount)
        assertEquals(
            namespaceB,
            cache.namespaces[
                namespaceStateKeyFor(serverBaseKeyFor(baseUrl), DEFAULT_TRANSLATION_MODEL)
            ],
        )

        val offlineRender = mutableListOf<RenderedTranslation>()
        val recreatedEngine = TranslationEngine(
            TranslationApiClient(OkHttpClient()),
            cache,
            clock = { 200L },
        )
        val offline = recreatedEngine.restoreCached(snapshot, baseUrl) { translations ->
            offlineRender += translations
            true
        }

        assertEquals(0, offline.restoredCount)
        assertTrue(offlineRender.isEmpty())
    }

    @Test
    fun `custom model and language use catalog namespace and isolated cache key`() = runTest {
        val namespace = "sha256:${"c".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"defaultModel":"qwen3.5-9b","models":[{"id":"qwen3.5-9b","cacheNamespace":"sha256:${"d".repeat(64)}"},{"id":"local-model","cacheNamespace":"$namespace"}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"Translated","cached":false}],"model":"local-model","cacheNamespace":"$namespace"}""",
            ),
        )
        val cache = MemoryTranslationCache()
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/chapter/custom",
            title = "Custom",
            paragraphs = listOf(PageParagraph("p1", "來源", 0, isVisible = true)),
        )

        val result = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = server.url("/").toString(),
            apiToken = "",
            render = { true },
            options = TranslationOptions(
                model = "local-model",
                sourceLanguage = "ja",
                targetLanguage = "en",
            ),
        )

        assertEquals(1, result.translatedCount)
        assertEquals("/v1/models", server.takeRequest().path)
        val translateRequest = server.takeRequest()
        assertTrue(translateRequest.body.readUtf8().contains("\"model\":\"local-model\""))
        assertEquals("source:ja|target:en", cache.entries.single().targetLanguage)
    }

    @Test
    fun `selected default-named model never restores server default model namespace`() = runTest {
        val serverDefaultNamespace = "sha256:${"a".repeat(64)}"
        val selectedNamespace = "sha256:${"b".repeat(64)}"
        val baseUrl = server.url("/").toString()
        val pageUrl = "https://novel.example/chapter/model-scope"
        val cache = MemoryTranslationCache().apply {
            entries += CachedTranslationEntity(
                serverBaseKey = serverBaseKeyFor(baseUrl),
                serverNamespace = serverDefaultNamespace,
                chapterKey = chapterKeyFor(pageUrl),
                sourceHash = sha256("source"),
                targetLanguage = TARGET_LANGUAGE,
                translatedText = "錯誤模型譯文",
                updatedAtEpochMillis = 1L,
            )
        }
        server.enqueue(
            MockResponse().setBody(
                """{"model":"other-model","cacheNamespace":"$serverDefaultNamespace"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"defaultModel":"other-model","models":[{"id":"other-model","cacheNamespace":"$serverDefaultNamespace"},{"id":"qwen3.5-9b","cacheNamespace":"$selectedNamespace"}]}""",
            ),
        )
        val restored = mutableListOf<RenderedTranslation>()

        val result = TranslationEngine(
            TranslationApiClient(OkHttpClient()),
            cache,
        ).restoreCached(
            snapshot = PageSnapshot(
                generation = 1,
                pageUrl = pageUrl,
                title = "Model scope",
                paragraphs = listOf(PageParagraph("p1", "source", 0, true)),
            ),
            baseUrl = baseUrl,
        ) { translations ->
            restored += translations
            true
        }

        assertEquals(0, result.restoredCount)
        assertTrue(restored.isEmpty())
    }

    @Test
    fun `legacy health without model cannot authorize unscoped cache`() = runTest {
        val namespace = "sha256:${"a".repeat(64)}"
        val baseUrl = server.url("/").toString()
        val pageUrl = "https://novel.example/chapter/legacy-health"
        val cache = MemoryTranslationCache().apply {
            entries += CachedTranslationEntity(
                serverBaseKey = serverBaseKeyFor(baseUrl),
                serverNamespace = namespace,
                chapterKey = chapterKeyFor(pageUrl),
                sourceHash = sha256("source"),
                targetLanguage = TARGET_LANGUAGE,
                translatedText = "未驗證模型譯文",
                updatedAtEpochMillis = 1L,
            )
        }
        server.enqueue(MockResponse().setBody("""{"cacheNamespace":"$namespace"}"""))
        server.enqueue(MockResponse().setResponseCode(404))

        val result = TranslationEngine(
            TranslationApiClient(OkHttpClient()),
            cache,
        ).restoreCached(
            PageSnapshot(
                generation = 1,
                pageUrl = pageUrl,
                title = "Legacy",
                paragraphs = listOf(PageParagraph("p1", "source", 0, true)),
            ),
            baseUrl,
        ) { true }

        assertEquals(0, result.restoredCount)
    }

    @Test
    fun `offline persisted namespace is remembered for later restores`() = runTest {
        val namespace = "sha256:${"c".repeat(64)}"
        val baseUrl = server.url("/").toString()
        val pageUrl = "https://novel.example/chapter/offline-memory"
        val cache = MemoryTranslationCache().apply {
            namespaces[
                namespaceStateKeyFor(serverBaseKeyFor(baseUrl), DEFAULT_TRANSLATION_MODEL)
            ] = namespace
            entries += CachedTranslationEntity(
                serverBaseKey = serverBaseKeyFor(baseUrl),
                serverNamespace = namespace,
                chapterKey = chapterKeyFor(pageUrl),
                sourceHash = sha256("source"),
                targetLanguage = TARGET_LANGUAGE,
                translatedText = "離線譯文",
                updatedAtEpochMillis = 1L,
            )
        }
        server.enqueue(MockResponse().setResponseCode(503))
        val engine = TranslationEngine(
            TranslationApiClient(OkHttpClient()),
            cache,
            clock = { 100L },
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = pageUrl,
            title = "Offline",
            paragraphs = listOf(PageParagraph("p1", "source", 0, true)),
        )

        assertEquals(1, engine.restoreCached(snapshot, baseUrl) { true }.restoredCount)
        assertEquals(1, engine.restoreCached(snapshot, baseUrl) { true }.restoredCount)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `successful response is rendered even when local cache save fails`() = runTest {
        val namespace = "sha256:${"e".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val cache = MemoryTranslationCache(saveFailure = NullPointerException())
        val rendered = mutableListOf<RenderedTranslation>()
        val result = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
            prefetchCount = 1,
        ).translateViewport(
            snapshot = PageSnapshot(
                generation = 1,
                pageUrl = "https://novel.example/chapter/cache-warning",
                title = "Cache warning",
                paragraphs = listOf(PageParagraph("p1", "source", 0, true)),
            ),
            baseUrl = server.url("/").toString(),
            apiToken = "",
            render = { translations ->
                rendered += translations
                true
            },
        )

        assertEquals(1, result.translatedCount)
        assertEquals(listOf("譯文"), rendered.map(RenderedTranslation::translatedText))
        assertEquals("本機翻譯快取寫入失敗（NullPointerException）", result.cacheWarning)
        assertTrue(cache.entries.isEmpty())
    }

    @Test
    fun `identical source paragraphs are sent once and rendered for every DOM id`() = runTest {
        val namespace = "sha256:${"b".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"共同譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val cache = MemoryTranslationCache()
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
            prefetchCount = 2,
        )
        val rendered = mutableListOf<RenderedTranslation>()

        val result = engine.translateViewport(
            snapshot = PageSnapshot(
                generation = 1,
                pageUrl = "https://novel.example/books/shared/chapter/1",
                title = "Shared — Chapter 1",
                paragraphs = listOf(
                    PageParagraph("p1", "same source", 0, true),
                    PageParagraph("p2", "same source", 1, true),
                ),
            ),
            baseUrl = server.url("/").toString(),
            apiToken = "",
            render = { translations ->
                rendered += translations
                true
            },
        )

        assertEquals(2, result.translatedCount)
        assertEquals(listOf("p1", "p2"), rendered.map(RenderedTranslation::paragraphId))
        assertEquals(1, cache.entries.size)
        val requestBody = server.takeRequest().body.readUtf8()
        assertTrue(requestBody.contains("\"id\":\"p1\""))
        assertTrue(!requestBody.contains("\"id\":\"p2\""))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `recent successful translation prevents another post when Room save fails`() = runTest {
        val namespace = "sha256:${"c".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"近期譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(saveFailure = IllegalStateException()),
            prefetchCount = 1,
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/books/recent/chapter/1",
            title = "Recent — Chapter 1",
            paragraphs = listOf(PageParagraph("p1", "source", 0, true)),
        )

        val first = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = server.url("/").toString(),
            apiToken = "",
            render = { true },
        )
        val secondRender = mutableListOf<RenderedTranslation>()
        val second = engine.translateViewport(
            snapshot = snapshot.copy(generation = 2),
            baseUrl = server.url("/").toString(),
            apiToken = "",
            render = { translations ->
                secondRender += translations
                true
            },
        )

        assertEquals(1, first.translatedCount)
        assertEquals(1, second.restoredCount)
        assertEquals(0, second.translatedCount)
        assertEquals(listOf("近期譯文"), secondRender.map(RenderedTranslation::translatedText))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `render deferred response is cached for a stable document without another post`() = runTest {
        val namespace = "sha256:${"f".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"譯文","cached":false}],"model":"qwen3.5-9b","cacheNamespace":"$namespace"}""",
            ),
        )
        val cache = MemoryTranslationCache()
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
            prefetchCount = 1,
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/chapter/deferred-render",
            title = "Deferred render",
            paragraphs = listOf(PageParagraph("p1", "source", 0, true)),
        )

        val first = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = server.url("/").toString(),
            apiToken = "",
            render = { false },
        )
        val restored = mutableListOf<RenderedTranslation>()
        val second = engine.restoreCached(
            snapshot = snapshot.copy(generation = 2),
            baseUrl = server.url("/").toString(),
        ) { translations ->
            restored += translations
            true
        }

        assertEquals(0, first.translatedCount)
        assertEquals(1, first.deferredRenderCount)
        assertEquals(1, second.restoredCount)
        assertEquals(listOf("譯文"), restored.map(RenderedTranslation::translatedText))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `cloud API translation stays behind the translation server and restores`() = runTest {
        val namespace = "sha256:${"a".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"defaultModel":"gpt-5.6-luna","models":[{"id":"gpt-5.6-luna","cacheNamespace":"$namespace"}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p1","text":"雲端譯文","cached":false}],"model":"gpt-5.6-luna","cacheNamespace":"$namespace"}""",
            ),
        )
        val cache = MemoryTranslationCache()
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/direct",
            title = "Direct",
            paragraphs = listOf(PageParagraph("p1", "source", 0, isVisible = true)),
        )
        val options = TranslationOptions(
            provider = TranslationProvider.OPENAI,
            model = "gpt-5.6-luna",
        )

        val translated = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            options = options,
            render = { true },
        )
        val restoredItems = mutableListOf<RenderedTranslation>()
        val restored = engine.restoreCached(
            snapshot = snapshot.copy(generation = 2),
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            options = options,
        ) { items ->
            restoredItems += items
            true
        }

        assertEquals(1, translated.translatedCount)
        assertEquals(1, restored.restoredCount)
        assertEquals("雲端譯文", restoredItems.single().translatedText)
        assertEquals(serverBaseKeyFor(server.url("/").toString()), cache.entries.single().serverBaseKey)
        assertEquals(namespace, cache.entries.single().serverNamespace)
        val modelRequest = server.takeRequest()
        assertEquals("/v1/models?provider=openai", modelRequest.path)
        assertEquals("Bearer gateway-token", modelRequest.getHeader("Authorization"))
        val translationRequest = server.takeRequest()
        assertEquals("/v1/translate", translationRequest.path)
        assertEquals("Bearer gateway-token", translationRequest.getHeader("Authorization"))
        assertTrue(translationRequest.body.readUtf8().contains("\"provider\":\"openai\""))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `cloud translation uses progressive batching and prefetches six paragraphs`() = runTest {
        val namespace = "sha256:${"d".repeat(64)}"
        val model = "anthropic/claude-sonnet-4.6"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p0","text":"譯文 0","cached":false},{"id":"p1","text":"譯文 1","cached":false},{"id":"p2","text":"譯文 2","cached":false}],"model":"$model","cacheNamespace":"$namespace"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p3","text":"譯文 3","cached":false},{"id":"p4","text":"譯文 4","cached":false},{"id":"p5","text":"譯文 5","cached":false},{"id":"p6","text":"譯文 6","cached":false}],"model":"$model","cacheNamespace":"$namespace"}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(),
        )
        val rendered = mutableListOf<RenderedTranslation>()

        val result = engine.translateViewport(
            snapshot = PageSnapshot(
                generation = 1,
                pageUrl = "https://novel.example/chapter/cloud-batch",
                title = "Cloud batch",
                paragraphs = (0..7).map { index ->
                    PageParagraph(
                        id = "p$index",
                        text = "source $index",
                        index = index,
                        isVisible = index == 0,
                    )
                },
            ),
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            options = TranslationOptions(
                provider = TranslationProvider.OPENROUTER,
                model = model,
            ),
            render = { translations ->
                rendered += translations
                true
            },
        )

        assertEquals(7, result.candidateCount)
        assertEquals(7, result.translatedCount)
        assertEquals((0..6).map { "p$it" }, rendered.map(RenderedTranslation::paragraphId))
        val firstRequest = server.takeRequest().body.readUtf8()
        val secondRequest = server.takeRequest().body.readUtf8()
        assertTrue(firstRequest.contains("\"id\":\"p0\""))
        assertTrue(firstRequest.contains("\"id\":\"p1\""))
        assertTrue(firstRequest.contains("\"id\":\"p2\""))
        assertFalse(firstRequest.contains("\"id\":\"p3\""))
        assertTrue(secondRequest.contains("\"id\":\"p3\""))
        assertTrue(secondRequest.contains("\"id\":\"p6\""))
        assertFalse(secondRequest.contains("\"id\":\"p7\""))
        assertEquals(2, server.requestCount)
    }

    private val cloudModel = "anthropic/claude-sonnet-4.6"
    private val cloudNamespace = "sha256:${"e".repeat(64)}"

    /** Answers every translate POST with one translation per requested id; records the ids. */
    private fun answerTranslationsByRequestedIds(
        requested: MutableList<List<String>>,
        failingIds: Set<String> = emptySet(),
        serverErrorIds: Set<String> = emptySet(),
        linkPreservingIds: Set<String> = emptySet(),
    ) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path.orEmpty().contains("health")) {
                    return MockResponse().setBody(
                        """{"status":"ok","model":"qwen3.5-9b","cacheNamespace":"$cloudNamespace"}""",
                    )
                }
                val body = request.body.readUtf8()
                val model = Regex("\"model\":\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                val ids = Regex("\"id\":\"(p\\d+)\"")
                    .findAll(body)
                    .map { it.groupValues[1] }
                    .toList()
                requested += ids
                if (ids.any { it in serverErrorIds }) {
                    return MockResponse().setResponseCode(500).setBody("{}")
                }
                val items = ids.joinToString(",") { id ->
                    if (id in failingIds) {
                        """{"id":"$id","text":null,"cached":false,""" +
                            """"error":{"code":"invalid_cloud_provider_response","message":"bad output"}}"""
                    } else if (id in linkPreservingIds) {
                        """{"id":"$id","text":"$LINKED_TRANSLATION","cached":false}"""
                    } else {
                        """{"id":"$id","text":"譯文 $id","cached":false}"""
                    }
                }
                return MockResponse().setBody(
                    """{"translations":[$items],"model":"$model","cacheNamespace":"$cloudNamespace"}""",
                )
            }
        }
    }

    private fun aheadSnapshot(count: Int) = PageSnapshot(
        generation = 1,
        pageUrl = "https://novel.example/chapter/ahead",
        title = "Ahead",
        paragraphs = (0 until count).map { index ->
            PageParagraph("p$index", "source $index", index, isVisible = index == 0)
        },
    )

    private suspend fun TranslationEngine.translateAhead(
        snapshot: PageSnapshot,
        provider: TranslationProvider = TranslationProvider.OPENROUTER,
        render: suspend (List<RenderedTranslation>) -> Boolean = { true },
    ) = translateViewport(
        snapshot = snapshot,
        baseUrl = server.url("/").toString(),
        apiToken = "gateway-token",
        options = if (provider == TranslationProvider.LOCAL_SERVER) {
            TranslationOptions()
        } else {
            TranslationOptions(provider = provider, model = cloudModel)
        },
        render = render,
    )

    @Test
    fun `failed segments keep the rest of the batch and are retried only on request`() = runTest {
        val requested = mutableListOf<List<String>>()
        val failing = mutableSetOf("p1")
        answerTranslationsByRequestedIds(requested, failing)
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), MemoryTranslationCache())
        val snapshot = aheadSnapshot(3)

        val first = engine.translateAhead(snapshot)

        assertEquals(listOf(listOf("p0", "p1", "p2")), requested)
        assertEquals(2, first.translatedCount)
        assertEquals(listOf(listOf("p1")), first.failedSegments.map { it.paragraphIds })
        assertEquals("invalid_cloud_provider_response", first.failedSegments.single().code)

        requested.clear()
        val second = engine.translateAhead(snapshot)
        assertEquals(emptyList<List<String>>(), requested)
        assertEquals(0, second.translatedCount)

        failing.clear()
        engine.retryFailedSegments()
        val third = engine.translateAhead(snapshot)
        assertEquals(listOf(listOf("p1")), requested)
        assertEquals(1, third.translatedCount)
        assertTrue(third.failedSegments.isEmpty())
    }

    @Test
    fun `translation with broken link boundaries is rendered but never cached or paid again`() = runTest {
        val requested = mutableListOf<List<String>>()
        val linkPreserving = mutableSetOf<String>()
        answerTranslationsByRequestedIds(requested, linkPreservingIds = linkPreserving)
        val cache = MemoryTranslationCache()
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), cache)
        val snapshot = linkedSnapshot()
        val rendered = mutableListOf<RenderedTranslation>()

        val first = engine.translateAhead(snapshot, render = { rendered += it; true })

        assertEquals(3, first.translatedCount)
        assertTrue(first.failedSegments.isEmpty())
        assertTrue(RenderedTranslation("p1", "譯文 p1") in rendered)
        assertEquals(null, first.cacheWarning)
        assertEquals(2, cache.entries.size)
        assertFalse(cache.entries.any { it.translatedText == "譯文 p1" })

        // The paid text stays visible for this session; another scan must not bill it again.
        requested.clear()
        rendered.clear()
        engine.translateAhead(snapshot, render = { rendered += it; true })
        assertEquals(emptyList<List<String>>(), requested)
        assertTrue(RenderedTranslation("p1", "譯文 p1") in rendered)

        // Never persisted: a new session asks again and can cache a repaired translation.
        linkPreserving += "p1"
        val restarted = TranslationEngine(TranslationApiClient(OkHttpClient()), cache)
        val retried = restarted.translateAhead(snapshot)
        assertEquals(listOf(listOf("p1")), requested)
        assertEquals(1, retried.translatedCount)
        assertTrue(cache.entries.any { it.translatedText == LINKED_TRANSLATION })
    }

    @Test
    fun `failed segments are sent again after switching provider or model`() = runTest {
        val requested = mutableListOf<List<String>>()
        answerTranslationsByRequestedIds(requested, failingIds = setOf("p1"))
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), MemoryTranslationCache())
        val snapshot = aheadSnapshot(3)
        val translate: suspend (TranslationOptions) -> TranslationRunResult = { options ->
            engine.translateViewport(
                snapshot = snapshot,
                baseUrl = server.url("/").toString(),
                apiToken = "gateway-token",
                options = options,
                render = { true },
            )
        }

        val first = translate(TranslationOptions(provider = TranslationProvider.OPENROUTER, model = cloudModel))
        assertEquals(listOf(listOf("p1")), first.failedSegments.map { it.paragraphIds })
        requested.clear()
        translate(TranslationOptions(provider = TranslationProvider.OPENROUTER, model = cloudModel))
        assertFalse(requested.flatten().contains("p1"))
        requested.clear()
        translate(TranslationOptions(provider = TranslationProvider.OPENROUTER, model = "other/model"))
        assertTrue(requested.flatten().contains("p1"))

        requested.clear()
        translate(TranslationOptions(provider = TranslationProvider.LOCAL_SERVER))
        assertTrue(requested.flatten().contains("p1"))
    }

    @Test
    fun `cached translation with broken link boundaries is ignored and translated again`() = runTest {
        val requested = mutableListOf<List<String>>()
        answerTranslationsByRequestedIds(requested, linkPreservingIds = setOf("p1"))
        val cache = MemoryTranslationCache()
        val snapshot = linkedSnapshot()
        TranslationEngine(TranslationApiClient(OkHttpClient()), cache).translateAhead(snapshot)
        val linkedIndex = cache.entries.indexOfFirst { it.translatedText == LINKED_TRANSLATION }
        cache.entries[linkedIndex] = cache.entries[linkedIndex].copy(translatedText = "broken")
        requested.clear()
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), cache)

        val restored = mutableListOf<RenderedTranslation>()
        engine.restoreCached(
            snapshot = snapshot,
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            options = TranslationOptions(provider = TranslationProvider.OPENROUTER, model = cloudModel),
            render = { restored += it; true },
        )
        assertEquals(listOf("p0", "p2"), restored.map(RenderedTranslation::paragraphId))

        val result = engine.translateAhead(snapshot)
        assertEquals(listOf(listOf("p1")), requested)
        assertEquals(1, result.translatedCount)
    }

    private fun linkedSnapshot() = PageSnapshot(
        generation = 1,
        pageUrl = "https://novel.example/chapter/linked",
        title = "Linked",
        paragraphs = listOf(
            PageParagraph("p0", "source 0", 0, isVisible = true),
            PageParagraph("p1", "see [[NT_LINK_0_START]]here[[NT_LINK_0_END]]", 1, isVisible = false),
            PageParagraph("p2", "source 2", 2, isVisible = false),
        ),
    )

    @Test
    fun `failed segments stay eligible when a later batch of the run throws`() = runTest {
        val requested = mutableListOf<List<String>>()
        val failing = mutableSetOf("p1")
        val serverErrors = mutableSetOf("p3")
        answerTranslationsByRequestedIds(requested, failing, serverErrors)
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), MemoryTranslationCache())
        val snapshot = aheadSnapshot(7)

        val error = runCatching { engine.translateAhead(snapshot) }.exceptionOrNull()
        assertTrue(error != null)

        failing.clear()
        serverErrors.clear()
        requested.clear()
        engine.translateAhead(snapshot)
        assertTrue(requested.flatten().contains("p1"))
    }

    @Test
    fun `cloud run reports remaining paragraphs ahead`() = runTest {
        val requested = mutableListOf<List<String>>()
        answerTranslationsByRequestedIds(requested)
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), MemoryTranslationCache())

        val result = engine.translateAhead(aheadSnapshot(16))

        assertEquals(7, result.translatedCount)
        assertEquals(6, result.remainingAheadCount)
        assertEquals(
            listOf(listOf("p0", "p1", "p2"), listOf("p3", "p4", "p5", "p6")),
            requested,
        )
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `cloud run continues past cached paragraphs`() = runTest {
        val requested = mutableListOf<List<String>>()
        answerTranslationsByRequestedIds(requested)
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), MemoryTranslationCache())
        val snapshot = aheadSnapshot(16)

        engine.translateAhead(snapshot)
        requested.clear()
        val second = engine.translateAhead(snapshot)

        assertEquals(
            listOf(listOf("p7", "p8", "p9"), listOf("p10", "p11", "p12")),
            requested,
        )
        assertEquals(6, second.translatedCount)
        assertEquals(0, second.remainingAheadCount)
    }

    @Test
    fun `cloud run stops at the look-ahead window`() = runTest {
        val requested = mutableListOf<List<String>>()
        answerTranslationsByRequestedIds(requested)
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), MemoryTranslationCache())
        val snapshot = aheadSnapshot(16)

        var total = 0
        var runs = 0
        while (true) {
            val result = engine.translateAhead(snapshot)
            if (result.translatedCount == 0) break
            total += result.translatedCount
            check(++runs < 20) { "look-ahead did not terminate" }
        }

        val sent = requested.flatten().toSet()
        assertFalse(sent.any { it in setOf("p13", "p14", "p15") })
        assertEquals(13, total)
        assertEquals((0..12).map { "p$it" }.toSet(), sent)
    }

    @Test
    fun `chatgpt web uses cloud batch limits`() = runTest {
        val requested = mutableListOf<List<String>>()
        answerTranslationsByRequestedIds(requested)
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), MemoryTranslationCache())

        engine.translateViewport(
            snapshot = aheadSnapshot(20),
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
            options = TranslationOptions(provider = TranslationProvider.CHATGPT_WEB, model = "chatgpt-web"),
            render = { true },
        )

        // The default batch would be 8; cloud limits cap ChatGPT Web at 3 then up to 6.
        assertEquals(listOf(3, 4), requested.filter { it.isNotEmpty() }.map { it.size })
    }

    @Test
    fun `local run keeps its existing look-ahead`() = runTest {
        val requested = mutableListOf<List<String>>()
        answerTranslationsByRequestedIds(requested)
        val engine = TranslationEngine(TranslationApiClient(OkHttpClient()), MemoryTranslationCache())

        val result = engine.translateAhead(aheadSnapshot(20), TranslationProvider.LOCAL_SERVER)

        assertEquals(15, result.candidateCount)
        assertEquals(15, result.translatedCount)
        assertEquals(0, result.remainingAheadCount)
        assertEquals(listOf(8, 7), requested.map { it.size })
    }

    @Test
    fun `attaches up to 3 preceding paragraphs with translations to subsequent batches`() = runTest {
        val capturedRequests = mutableListOf<TranslationRequest>()
        val local = object : LocalTranslator {
            override suspend fun cacheNamespace() = "on-device:ctx:1"
            override suspend fun translate(request: TranslationRequest): TranslationResponse {
                capturedRequests += request
                return TranslationResponse(
                    request.items.map { TranslationResponseItem(it.id, "譯文:${it.text}", false) },
                    "test.gguf",
                    "on-device:ctx:1",
                )
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network call") }.build()
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(client),
            cache = MemoryTranslationCache(),
            batchSize = 4,
            localTranslator = local,
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/books/hero/chapter/1",
            title = "Hero — Chapter 1",
            paragraphs = (0 until 6).map { index ->
                PageParagraph("p$index", "source-$index", index, isVisible = true)
            },
        )

        val result = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = "",
            apiToken = "",
            render = { true },
            options = TranslationOptions(provider = TranslationProvider.ON_DEVICE),
        )

        assertEquals(6, result.translatedCount)
        assertEquals(2, capturedRequests.size)
        assertEquals(null, capturedRequests[0].precedingContext)
        val secondContext = capturedRequests[1].precedingContext
        assertEquals(
            listOf("source-1" to "譯文:source-1", "source-2" to "譯文:source-2", "source-3" to "譯文:source-3"),
            secondContext?.map { it.source to it.translation },
        )
    }

    @Test
    fun `retries without precedingContext when an older server rejects it with 422`() = runTest {
        val namespace = "sha256:${"d".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p0","text":"譯文 0","cached":false},{"id":"p1","text":"譯文 1","cached":false},{"id":"p2","text":"譯文 2","cached":false}],"model":"$cloudModel","cacheNamespace":"$namespace"}""",
            ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(422)
                .setBody(
                    """{"detail":[{"type":"extra_forbidden","loc":["body","precedingContext"],"msg":"Extra inputs are not permitted"}]}""",
                ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p3","text":"譯文 3","cached":false}],"model":"$cloudModel","cacheNamespace":"$namespace"}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(),
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/books/skyline/chapter/1",
            title = "Skyline — Chapter 1",
            paragraphs = (0..3).map { index ->
                PageParagraph("p$index", "source $index", index, isVisible = true)
            },
        )

        val result = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = server.url("/").toString(),
            apiToken = "",
            options = TranslationOptions(provider = TranslationProvider.OPENROUTER, model = cloudModel),
            render = { true },
        )

        assertEquals(4, result.translatedCount)
        assertEquals(3, server.requestCount)
        server.takeRequest()
        val rejectedBody = server.takeRequest().body.readUtf8()
        val fallbackBody = server.takeRequest().body.readUtf8()
        assertTrue(rejectedBody.contains("\"precedingContext\""))
        assertTrue(rejectedBody.contains("\"context\""))
        assertFalse(fallbackBody.contains("\"precedingContext\""))
        assertTrue(fallbackBody.contains("\"context\""))
    }

    @Test
    fun `batchParagraphs isolates an oversized single paragraph instead of crashing`() {
        val paragraphs = listOf(
            PageParagraph("p0", "short", 0, isVisible = true),
            PageParagraph("p1", "x".repeat(5_000), 1, isVisible = true),
            PageParagraph("p2", "tail", 2, isVisible = true),
        )

        val batches = batchParagraphs(paragraphs, maxItems = 4, maxChars = 3_000)

        assertEquals(
            listOf(listOf("p0"), listOf("p1"), listOf("p2")),
            batches.map { batch -> batch.map(PageParagraph::id) },
        )
    }

    @Test
    fun `batchParagraphs supports smaller first batch followed by larger batches`() {
        val paragraphs = (0 until 10).map { index ->
            PageParagraph("p$index", "source $index", index, isVisible = true)
        }

        val batches = batchParagraphs(
            paragraphs = paragraphs,
            maxItems = 6,
            maxChars = 14_000,
            firstBatchMaxItems = 3,
        )

        assertEquals(
            listOf(3, 6, 1),
            batches.map { it.size },
        )
    }

    @Test
    fun `mid-run namespace change adopts the new namespace without discarding the valid batch`() = runTest {
        val namespaceA = "sha256:${"a".repeat(64)}"
        val namespaceB = "sha256:${"b".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p0","text":"譯文 0","cached":false},{"id":"p1","text":"譯文 1","cached":false},{"id":"p2","text":"譯文 2","cached":false}],"model":"$cloudModel","cacheNamespace":"$namespaceA"}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"translations":[{"id":"p3","text":"譯文 3","cached":false}],"model":"$cloudModel","cacheNamespace":"$namespaceB"}""",
            ),
        )
        val cache = MemoryTranslationCache()
        val rendered = mutableListOf<RenderedTranslation>()
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = cache,
        )
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/books/glossary/chapter/1",
            title = "Glossary — Chapter 1",
            paragraphs = (0..3).map { index ->
                PageParagraph("p$index", "source $index", index, isVisible = true)
            },
        )

        val result = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = server.url("/").toString(),
            apiToken = "",
            options = TranslationOptions(provider = TranslationProvider.OPENROUTER, model = cloudModel),
            render = { items -> rendered += items; true },
        )

        assertEquals(4, result.translatedCount)
        assertEquals(2, server.requestCount)
        assertEquals(
            listOf("譯文 0", "譯文 1", "譯文 2", "譯文 3"),
            rendered.map(RenderedTranslation::translatedText),
        )
        assertEquals(1, cache.entries.count { it.serverNamespace == namespaceB })
    }

    @Test
    fun `skips symbol and number only paragraphs without sending them to the translator`() = runTest {
        assertFalse(isTranslatableParagraph("***"))
        assertFalse(isTranslatableParagraph("———"))
        assertFalse(isTranslatableParagraph("◆"))
        assertFalse(isTranslatableParagraph("..."))
        assertFalse(isTranslatableParagraph("2026/01/01"))
        assertFalse(isTranslatableParagraph("[[NT_LINK_0_START]]12345[[NT_LINK_0_END]]"))
        assertTrue(isTranslatableParagraph("Hello world"))
        assertTrue(isTranslatableParagraph("第一章"))
        assertTrue(isTranslatableParagraph("[[NT_LINK_0_START]]Next[[NT_LINK_0_END]]"))

        val requestedIds = mutableListOf<List<String>>()
        val local = object : LocalTranslator {
            override suspend fun cacheNamespace() = "on-device:skip:1"
            override suspend fun translate(request: TranslationRequest): TranslationResponse {
                requestedIds += request.items.map { it.id }
                return TranslationResponse(
                    request.items.map { TranslationResponseItem(it.id, "譯文:${it.text}", false) },
                    "test.gguf",
                    "on-device:skip:1",
                )
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network call") }.build()
        val engine = TranslationEngine(TranslationApiClient(client), MemoryTranslationCache(), localTranslator = local)
        val rendered = mutableListOf<RenderedTranslation>()
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/chapter/symbols",
            title = "Symbols",
            paragraphs = listOf(
                PageParagraph("p0", "***", 0, isVisible = true),
                PageParagraph("p1", "Hello world", 1, isVisible = true),
                PageParagraph("p2", "———", 2, isVisible = true),
                PageParagraph("p3", "2026/01/01", 3, isVisible = true),
                PageParagraph("p4", "[[NT_LINK_0_START]]42[[NT_LINK_0_END]]", 4, isVisible = true),
                PageParagraph("p5", "Second line", 5, isVisible = true),
            ),
        )

        val result = engine.translateViewport(
            snapshot = snapshot,
            baseUrl = "",
            apiToken = "",
            options = TranslationOptions(provider = TranslationProvider.ON_DEVICE),
            render = { items -> rendered += items; true },
        )

        assertEquals(2, result.candidateCount)
        assertEquals(2, result.translatedCount)
        assertEquals(0, result.remainingAheadCount)
        assertEquals(listOf(listOf("p1", "p5")), requestedIds)
        assertEquals(listOf("p1", "p5"), rendered.map(RenderedTranslation::paragraphId))
    }

    @Test
    fun `configuredCloudProviders fetches the provider catalog in a single request`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"providers":[{"provider":"gemini","configured":true},{"provider":"openai","configured":false},{"provider":"grok","configured":true},{"provider":"openrouter","configured":false},{"provider":"local_server","configured":true}]}""",
            ),
        )
        val engine = TranslationEngine(
            apiClient = TranslationApiClient(OkHttpClient()),
            cache = MemoryTranslationCache(),
        )

        val configured = engine.configuredCloudProviders(
            baseUrl = server.url("/").toString(),
            apiToken = "gateway-token",
        )

        assertEquals(
            setOf(TranslationProvider.GEMINI, TranslationProvider.GROK),
            configured,
        )
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("/v1/providers", request.path)
        assertEquals("Bearer gateway-token", request.getHeader("Authorization"))
    }
}

private const val LINKED_TRANSLATION = "看[[NT_LINK_0_START]]這裡[[NT_LINK_0_END]]"

private class MemoryTranslationCache(
    private val saveFailure: Throwable? = null,
) : TranslationCache {
    val entries = mutableListOf<CachedTranslationEntity>()
    val namespaces = mutableMapOf<String, String>()

    override suspend fun loadChapter(
        serverBaseKey: String,
        serverNamespace: String,
        chapterKey: String,
        targetLanguage: String,
    ): List<CachedTranslationEntity> = entries.filter {
        it.serverBaseKey == serverBaseKey &&
            it.serverNamespace == serverNamespace &&
            it.chapterKey == chapterKey && it.targetLanguage == targetLanguage
    }

    override suspend fun confirmedNamespace(serverBaseKey: String): String? =
        namespaces[serverBaseKey]

    override suspend fun saveConfirmedNamespace(
        serverBaseKey: String,
        serverNamespace: String,
        confirmedAtEpochMillis: Long,
    ) {
        namespaces[serverBaseKey] = serverNamespace
    }

    override suspend fun save(entries: List<CachedTranslationEntity>) {
        saveFailure?.let { throw it }
        entries.forEach { newEntry ->
            this.entries.removeAll {
                it.serverBaseKey == newEntry.serverBaseKey &&
                    it.serverNamespace == newEntry.serverNamespace &&
                    it.chapterKey == newEntry.chapterKey &&
                    it.sourceHash == newEntry.sourceHash &&
                    it.targetLanguage == newEntry.targetLanguage
            }
            this.entries += newEntry
        }
    }

    override suspend fun clear() {
        entries.clear()
        namespaces.clear()
    }
}
