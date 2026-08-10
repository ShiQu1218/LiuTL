package tw.luitl.noveltranslator.translation

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tw.luitl.noveltranslator.cache.CachedTranslationEntity
import tw.luitl.noveltranslator.cache.TranslationCache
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
    fun `translates visible first and restores by source hash with new DOM IDs`() = runTest {
        val namespace = "sha256:${"a".repeat(64)}"
        server.enqueue(
            MockResponse().setBody(
                """{"status":"ok","cacheNamespace":"$namespace"}""",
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
    fun `namespace mismatch is discarded and retried automatically`() = runTest {
        val namespaceA = "sha256:${"a".repeat(64)}"
        val namespaceB = "sha256:${"b".repeat(64)}"
        server.enqueue(MockResponse().setBody("""{"cacheNamespace":"$namespaceA"}"""))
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
            namespaces[serverBaseKeyFor(server.url("/").toString())] = namespaceA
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
            namespaces[serverBaseKeyFor(baseUrl)] = namespaceA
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
        server.enqueue(MockResponse().setBody("""{"cacheNamespace":"$namespaceB"}"""))
        server.enqueue(MockResponse().setResponseCode(503))

        val onlineEngine = TranslationEngine(
            TranslationApiClient(OkHttpClient()),
            cache,
            clock = { 100L },
        )
        assertEquals(0, onlineEngine.restoreCached(snapshot, baseUrl) { true }.restoredCount)
        assertEquals(namespaceB, cache.namespaces[serverBaseKeyFor(baseUrl)])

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
}

private class MemoryTranslationCache : TranslationCache {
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
