package tw.luitl.noveltranslator.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.translation.PageSnapshot

class WebPageGatewayTest {
    @Test
    fun `javascript render count accepts a non-negative integer only`() {
        assertEquals(3, javascriptAppliedCount("3"))
        assertEquals(0, javascriptAppliedCount("0"))
        assertNull(javascriptAppliedCount("-1"))
        assertNull(javascriptAppliedCount("null"))
        assertNull(javascriptAppliedCount("not-json"))
    }

    @Test
    fun `same URL main frame reload always advances generation`() {
        val gateway = WebPageGateway()

        gateway.beginMainFrameNavigation("https://novel.example/chapter/1")
        val firstDocument = gateway.generationForTesting
        gateway.markNavigation("https://novel.example/chapter/1")
        gateway.beginMainFrameNavigation("https://novel.example/chapter/1")

        assertEquals(firstDocument + 1, gateway.generationForTesting)
    }

    @Test
    fun `finish callback for current document does not advance generation twice`() {
        val gateway = WebPageGateway()

        gateway.beginMainFrameNavigation("https://novel.example/chapter/2")
        val startedGeneration = gateway.generationForTesting
        gateway.markNavigation("https://novel.example/chapter/2")

        assertEquals(startedGeneration, gateway.generationForTesting)
    }

    @Test
    fun `a replaced URL keeps the document and its snapshots current`() {
        val gateway = WebPageGateway()
        gateway.beginMainFrameNavigation("https://novel.example/chapter/3")
        val snapshot = PageSnapshot(
            generation = gateway.generationForTesting,
            pageUrl = "https://novel.example/chapter/3",
            title = "",
            paragraphs = emptyList(),
        )

        gateway.markUrlReplaced("https://novel.example/chapter/3/page/2")
        gateway.markNavigation("https://novel.example/chapter/3/page/2")

        assertEquals(snapshot.generation, gateway.generationForTesting)
        assertTrue(gateway.isSnapshotCurrent(snapshot, "https://novel.example/chapter/3/page/2"))

        gateway.markNavigation("https://novel.example/chapter/4")
        assertFalse(gateway.isSnapshotCurrent(snapshot, "https://novel.example/chapter/4"))
    }

    @Test
    fun `failed marks and translations apply only to the page the snapshot was taken from`() {
        val gateway = WebPageGateway()
        gateway.beginMainFrameNavigation("https://novel.example/chapter/3")
        val snapshot = PageSnapshot(
            generation = gateway.generationForTesting,
            pageUrl = "https://novel.example/chapter/3",
            title = "",
            paragraphs = emptyList(),
        )

        assertTrue(gateway.isSnapshotCurrent(snapshot, "https://novel.example/chapter/3#top"))
        assertFalse(gateway.isSnapshotCurrent(snapshot, "https://novel.example/chapter/4"))
        assertFalse(gateway.isSnapshotCurrent(snapshot, null))
        assertFalse(gateway.isSnapshotCurrent(snapshot, "about:blank"))

        gateway.beginMainFrameNavigation("https://novel.example/chapter/3")
        assertFalse(gateway.isSnapshotCurrent(snapshot, "https://novel.example/chapter/3"))
    }
}
