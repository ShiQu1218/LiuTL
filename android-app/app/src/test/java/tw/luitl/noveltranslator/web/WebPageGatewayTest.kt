package tw.luitl.noveltranslator.web

import org.junit.Assert.assertEquals
import org.junit.Test

class WebPageGatewayTest {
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
