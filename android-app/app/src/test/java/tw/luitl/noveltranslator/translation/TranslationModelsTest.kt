package tw.luitl.noveltranslator.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TranslationModelsTest {
    @Test
    fun `display modes report whether original text remains visible`() {
        assertEquals(true, TranslationDisplayMode.ORIGINAL.includesOriginalText())
        assertEquals(true, TranslationDisplayMode.BILINGUAL.includesOriginalText())
        assertEquals(false, TranslationDisplayMode.TRANSLATION.includesOriginalText())
    }

    @Test
    fun `novel terminology memory is enabled by default`() {
        assertEquals(true, TranslationOptions().novelTerminologyMemoryEnabled)
    }

    @Test
    fun `ChatGPT Web provider uses gateway without API credential`() {
        assertEquals("chatgpt-web", TranslationProvider.CHATGPT_WEB.defaultModel)
        assertEquals(true, TranslationProvider.CHATGPT_WEB.usesGatewayProvider)
        assertEquals(false, TranslationProvider.CHATGPT_WEB.usesCloudProvider)
        assertEquals(
            true,
            TranslationProvider.CHATGPT_WEB.acceptsModelName("chatgpt-web"),
        )
    }

    @Test
    fun `OpenRouter uses manual model names without fetching its full catalogue`() {
        assertEquals(true, TranslationProvider.OPENROUTER.usesCloudProvider)
        assertEquals(false, TranslationProvider.OPENROUTER.supportsModelCatalog)
        assertEquals(
            true,
            TranslationProvider.OPENROUTER.acceptsModelName(
                "anthropic/claude-sonnet-4.6",
            ),
        )
        assertEquals(
            false,
            TranslationProvider.OPENROUTER.acceptsModelName("claude-sonnet-4.6"),
        )
    }

    @Test
    fun `Grok provider exposes built-in text model choices`() {
        assertEquals(
            listOf(
                "grok-4.6",
                "grok-4.5",
                "grok-4.3",
                "grok-4.20-0309-reasoning",
                "grok-4.20-0309-non-reasoning",
                "grok-4.20-multi-agent-0309",
            ),
            TranslationProvider.GROK.builtInModels,
        )
    }

    @Test
    fun `chapter key ignores fragments but preserves chapter query`() {
        val first = chapterKeyFor("HTTPS://Example.COM/book/../chapter/7?part=1#top")
        val same = chapterKeyFor("https://example.com/chapter/7?part=1#reader-position")
        val other = chapterKeyFor("https://example.com/chapter/7?part=2")

        assertEquals(first, same)
        assertNotEquals(first, other)
    }

    @Test
    fun `sha256 encoder matches the standard vector`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256("abc"),
        )
    }

    @Test
    fun `snapshot memoizes paragraph hashes for cache hot paths`() {
        val snapshot = PageSnapshot(
            generation = 1,
            pageUrl = "https://novel.example/chapter/1",
            title = "Chapter 1",
            paragraphs = listOf(
                PageParagraph("p1", "first", 0, isVisible = true),
                PageParagraph("p2", "second", 1, isVisible = false),
            ),
        )

        val firstAccess = snapshot.sourceHashesByParagraphId

        assertSame(firstAccess, snapshot.sourceHashesByParagraphId)
        assertEquals(sha256("first"), firstAccess.getValue("p1"))
        assertEquals(sha256("second"), firstAccess.getValue("p2"))
    }

    @Test
    fun `novel context key is stable across chapter titles but generic pages stay global`() {
        val first = glossaryContextStateKeyFor(
            "https://novel.example/books/skyline/chapter/1",
            "Skyline — Chapter 1",
        )
        val second = glossaryContextStateKeyFor(
            "https://novel.example/books/skyline/chapter/2",
            "Skyline — Chapter 2",
        )
        val generic = glossaryContextStateKeyFor(
            "https://docs.example/guides/install",
            "Installation guide",
        )

        assertEquals(first, second)
        assertNotEquals("", first)
        assertEquals("", generic)
    }

    @Test
    fun `novel context key normalizes compatibility characters`() {
        val ascii = glossaryContextStateKeyFor(
            "https://novel.example/books/skyline/chapter/1",
            "Skyline — Chapter 1",
        )
        val fullWidth = glossaryContextStateKeyFor(
            "https://novel.example/books/skyline/chapter/2",
            "Ｓｋｙｌｉｎｅ　—　Ｃｈａｐｔｅｒ　２",
        )

        assertEquals(ascii, fullWidth)
    }

    @Test
    fun `context metadata removes private URL parts and stays within server limits`() {
        assertEquals(
            "https://example.com/docs/install",
            contextSourceUrlFor(
                "HTTPS://reader:secret@Example.COM/docs/install?access_token=private#section-2",
            ),
        )
        assertEquals(null, contextSourceUrlFor("https://example.com/${"x".repeat(2_100)}"))
        assertEquals(null, contextTitleFor("x".repeat(700)))
        assertEquals(null, contextAuthorFor("x".repeat(300)))
        assertEquals(null, contextScopeIdFor("x".repeat(257)))
    }

    @Test
    fun `same-title novels on one origin remain isolated by work path`() {
        val first = glossaryContextStateKeyFor(
            "https://novel.example/book/123/chapter/1?reader=1",
            "Untitled — Chapter 1",
        )
        val nextChapter = glossaryContextStateKeyFor(
            "https://novel.example/book/123/chapter/2?reader=2",
            "Untitled — Chapter 2",
        )
        val otherWork = glossaryContextStateKeyFor(
            "https://novel.example/book/456/chapter/1",
            "Untitled — Chapter 1",
        )

        assertEquals(first, nextChapter)
        assertNotEquals(first, otherWork)
    }

    @Test
    fun `same-title technical documents remain isolated without an explicit scope`() {
        val first = glossaryContextStateKeyFor(
            pageUrl = "https://docs.example/reference/install",
            title = "README",
            contentType = "technical",
        )
        val second = glossaryContextStateKeyFor(
            pageUrl = "https://docs.example/reference/upgrade",
            title = "README",
            contentType = "technical",
        )

        assertNotEquals("", first)
        assertNotEquals(first, second)
    }

    @Test
    fun `document context state ignores unstable title but rejects an ambiguous novel URL`() {
        val firstDocumentTitle = glossaryContextStateKeyFor(
            pageUrl = "https://docs.example/reference/install",
            title = "README",
            contentType = "technical",
        )
        val updatedDocumentTitle = glossaryContextStateKeyFor(
            pageUrl = "https://docs.example/reference/install",
            title = "Installation reference",
            contentType = "technical",
        )
        val ambiguousNovel = glossaryContextStateKeyFor(
            pageUrl = "https://novel.example/",
            title = "Skyline — Chapter 1",
        )

        assertEquals(firstDocumentTitle, updatedDocumentTitle)
        assertEquals("profile:novel", ambiguousNovel)
    }

    @Test
    fun `explicit persistent contexts get isolated namespace state keys`() {
        val first = glossaryContextStateKeyFor(
            pageUrl = "https://docs.example/reference/install",
            title = "Installation reference",
            contentType = "technical",
            scopeId = "docs-v1",
            retention = "scope",
        )
        val second = glossaryContextStateKeyFor(
            pageUrl = "https://docs.example/reference/install",
            title = "Installation reference",
            contentType = "technical",
            scopeId = "docs-v2",
            retention = "scope",
        )
        val sessionOnly = glossaryContextStateKeyFor(
            pageUrl = "https://docs.example/reference/install",
            title = "Installation reference",
            contentType = "technical",
            retention = "session",
        )

        assertNotEquals("", first)
        assertNotEquals(first, second)
        assertEquals("profile:technical", sessionOnly)
    }

    @Test
    fun `visible paragraphs precede following prefetch paragraphs`() {
        val paragraphs = (0..6).map { index ->
            PageParagraph(
                id = "p$index",
                text = "text $index",
                index = index,
                isVisible = index in 2..3,
            )
        }

        val selected = ParagraphPrioritizer.select(paragraphs, prefetchCount = 2)

        assertEquals(listOf("p2", "p3", "p4", "p5"), selected.map { it.id })
    }

    @Test
    fun `paragraph prioritizer preserves index order for unsorted input`() {
        val paragraphs = listOf(
            PageParagraph("p4", "text 4", 4, isVisible = false),
            PageParagraph("p2", "text 2", 2, isVisible = true),
            PageParagraph("p3", "text 3", 3, isVisible = false),
            PageParagraph("p1", "text 1", 1, isVisible = true),
        )

        val selected = ParagraphPrioritizer.select(paragraphs, prefetchCount = 2)

        assertEquals(listOf("p1", "p2", "p3", "p4"), selected.map { it.id })
    }

    @Test
    fun `top paragraphs are prefetched when viewport detection is empty`() {
        val paragraphs = (0..4).map { index ->
            PageParagraph("p$index", "text $index", index, isVisible = false)
        }

        assertEquals(
            listOf("p0", "p1", "p2"),
            ParagraphPrioritizer.select(paragraphs, prefetchCount = 3).map { it.id },
        )
    }

    @Test
    fun `batches stay below server character limit`() {
        val paragraphs = (0 until 8).map { index ->
            PageParagraph("p$index", "x".repeat(4_000), index, isVisible = true)
        }

        val batches = batchParagraphs(paragraphs, maxItems = 8, maxChars = 28_000)

        assertEquals(listOf(7, 1), batches.map { it.size })
        batches.forEach { batch ->
            assert(batch.sumOf { it.text.length } <= 28_000)
        }
    }

    private fun nearestParagraphs(visible: IntRange, count: Int = 12) = (0 until count).map { index ->
        PageParagraph("p$index", "text $index", index, isVisible = index in visible)
    }

    private fun nearest(
        paragraphs: List<PageParagraph>,
        translated: Set<String> = emptySet(),
        limit: Int,
        window: Int,
    ) = ParagraphPrioritizer.selectNearestUntranslated(
        paragraphs,
        isTranslated = { it.id in translated },
        aheadLimit = limit,
        aheadWindow = window,
    )

    @Test
    fun `nearest selection takes visible untranslated then the nearest ahead`() {
        val selection = nearest(nearestParagraphs(2..3), limit = 2, window = 8)

        assertEquals(listOf("p2", "p3", "p4", "p5"), selection.candidates.map { it.id })
        assertEquals(6, selection.remainingAheadCount)
    }

    @Test
    fun `nearest selection skips translated paragraphs to reach further`() {
        val selection = nearest(
            nearestParagraphs(2..3),
            translated = setOf("p2", "p3", "p4", "p5"),
            limit = 2,
            window = 8,
        )

        assertEquals(listOf("p6", "p7"), selection.candidates.map { it.id })
        assertEquals(4, selection.remainingAheadCount)
    }

    @Test
    fun `nearest selection stops at the window`() {
        val selection = nearest(
            nearestParagraphs(2..3),
            translated = (2..9).map { "p$it" }.toSet(),
            limit = 2,
            window = 6,
        )

        assertEquals(emptyList<String>(), selection.candidates.map { it.id })
        assertEquals(0, selection.remainingAheadCount)
    }

    @Test
    fun `nearest selection reports zero remaining when the limit covers the window`() {
        val selection = nearest(nearestParagraphs(0..0), limit = 14, window = 14)

        assertEquals(12, selection.candidates.size)
        assertEquals((0..11).map { "p$it" }, selection.candidates.map { it.id })
        assertEquals(0, selection.remainingAheadCount)
    }

    @Test
    fun `nearest selection without visible paragraphs starts from the top`() {
        val selection = nearest(nearestParagraphs(IntRange.EMPTY), limit = 2, window = 8)

        assertEquals(listOf("p0", "p1"), selection.candidates.map { it.id })
        assertEquals(6, selection.remainingAheadCount)
    }

    @Test
    fun `nearest selection keeps page order for unsorted input`() {
        val selection = nearest(
            nearestParagraphs(2..3).reversed(),
            limit = 2,
            window = 8,
        )

        assertEquals(listOf("p2", "p3", "p4", "p5"), selection.candidates.map { it.id })
        assertEquals(6, selection.remainingAheadCount)
    }

    @Test
    fun `nearest selection never selects paragraphs before the viewport`() {
        val selection = nearest(nearestParagraphs(5..5), limit = 2, window = 8)

        assertEquals(listOf("p5", "p6", "p7"), selection.candidates.map { it.id })
    }
}
