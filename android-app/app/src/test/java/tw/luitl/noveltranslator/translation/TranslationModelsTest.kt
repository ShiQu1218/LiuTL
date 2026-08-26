package tw.luitl.noveltranslator.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TranslationModelsTest {
    @Test
    fun `display modes report whether original text remains visible`() {
        assertEquals(true, TranslationDisplayMode.ORIGINAL.includesOriginalText())
        assertEquals(true, TranslationDisplayMode.BILINGUAL.includesOriginalText())
        assertEquals(false, TranslationDisplayMode.TRANSLATION.includesOriginalText())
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
}
