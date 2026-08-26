package tw.luitl.noveltranslator.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
}
