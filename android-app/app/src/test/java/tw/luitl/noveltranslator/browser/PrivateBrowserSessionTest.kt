package tw.luitl.noveltranslator.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateBrowserSessionTest {
    @Test
    fun `private session starts empty and creates only memory tabs`() {
        val ids = ArrayDeque(listOf("one", "two"))
        val controller = PrivateBrowserSessionController { ids.removeFirst() }

        assertTrue(controller.session.tabs.isEmpty())

        controller.ensureTab()
        controller.createTab(" https://example.com/private ", "私密頁面")

        assertEquals(listOf("private-one", "private-two"), controller.session.tabs.map { it.id })
        assertEquals("private-two", controller.session.activeTabId)
        assertEquals("https://example.com/private", controller.session.activeTab?.url)
    }

    @Test
    fun `private tabs switch update and close without replacement`() {
        val ids = ArrayDeque(listOf("one", "two"))
        val controller = PrivateBrowserSessionController { ids.removeFirst() }
        controller.createTab()
        controller.createTab()

        controller.switchTab("private-one")
        controller.updateTab("private-one", "", " https://example.com/secret ")
        assertEquals("https://example.com/secret", controller.session.activeTab?.title)

        controller.closeTab("private-one")
        assertEquals("private-two", controller.session.activeTabId)
        controller.closeTab("private-two")

        assertTrue(controller.session.tabs.isEmpty())
        assertEquals("", controller.session.activeTabId)
        assertNull(controller.session.activeTab)
    }

    @Test
    fun `clearing private session removes every in-memory tab`() {
        val controller = PrivateBrowserSessionController { "one" }
        controller.createTab("https://example.com", "Example")

        controller.clear()

        assertEquals(PrivateBrowserSession(), controller.session)
    }
}
