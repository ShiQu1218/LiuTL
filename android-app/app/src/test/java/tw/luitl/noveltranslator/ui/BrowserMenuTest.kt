package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserMenuTest {
    private fun entry(
        action: BrowserMenuAction,
        tabCount: Int = 1,
        canGoForward: Boolean = false,
        privateBrowsing: Boolean = false,
        hasPage: Boolean = true,
    ) = browserMenuEntries(tabCount, canGoForward, privateBrowsing, hasPage)
        .single { it.action == action }

    @Test
    fun `entries are in display order`() {
        assertEquals(
            listOf(
                BrowserMenuAction.TABS,
                BrowserMenuAction.BOOKMARKS,
                BrowserMenuAction.DOWNLOADS,
                BrowserMenuAction.FORWARD,
                BrowserMenuAction.NEW_TAB,
                BrowserMenuAction.COOKIES,
            ),
            browserMenuEntries(1, false, false, true).map { it.action },
        )
    }

    @Test
    fun `tab count appears in the label`() {
        assertEquals("分頁（3）", browserMenuEntries(3, false, false, true)[0].label)
    }

    @Test
    fun `forward follows navigation state`() {
        assertTrue(entry(BrowserMenuAction.FORWARD, canGoForward = true).enabled)
        assertFalse(entry(BrowserMenuAction.FORWARD, canGoForward = false).enabled)
    }

    @Test
    fun `private browsing disables bookmarks with an explanation`() {
        val private = entry(BrowserMenuAction.BOOKMARKS, privateBrowsing = true)
        assertEquals("隱密瀏覽不保存書籤", private.label)
        assertFalse(private.enabled)
        val normal = entry(BrowserMenuAction.BOOKMARKS)
        assertEquals("書籤", normal.label)
        assertTrue(normal.enabled)
    }

    @Test
    fun `cookies need a page`() {
        assertTrue(entry(BrowserMenuAction.COOKIES, hasPage = true).enabled)
        assertFalse(entry(BrowserMenuAction.COOKIES, hasPage = false).enabled)
    }

    @Test
    fun `tabs downloads and new tab are always enabled`() {
        for (canGoForward in listOf(false, true)) {
            for (privateBrowsing in listOf(false, true)) {
                for (hasPage in listOf(false, true)) {
                    val entries = browserMenuEntries(2, canGoForward, privateBrowsing, hasPage)
                    listOf(
                        BrowserMenuAction.TABS,
                        BrowserMenuAction.DOWNLOADS,
                        BrowserMenuAction.NEW_TAB,
                    ).forEach { action ->
                        assertTrue(entries.single { it.action == action }.enabled)
                    }
                }
            }
        }
    }
}
