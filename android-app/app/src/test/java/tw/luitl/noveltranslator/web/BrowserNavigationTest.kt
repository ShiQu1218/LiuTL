package tw.luitl.noveltranslator.web

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserNavigationTest {
    @Test
    fun `keeps explicit web URL`() {
        assertEquals(
            "http://192.168.1.8:8080/chapter",
            browserInputToUrl(" http://192.168.1.8:8080/chapter "),
        )
    }

    @Test
    fun `adds https to hostname`() {
        assertEquals(
            "https://novel.example/chapter/1",
            browserInputToUrl("novel.example/chapter/1"),
        )
    }

    @Test
    fun `turns plain text into encoded search URL`() {
        assertEquals(
            "https://www.google.com/search?q=%E5%B0%8F%E8%AA%AA+%E6%90%9C%E5%B0%8B",
            browserInputToUrl("小說 搜尋"),
        )
    }
}
