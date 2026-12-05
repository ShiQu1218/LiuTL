package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.R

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
        assertEquals(UiText(R.string.menu_tabs, 3), browserMenuEntries(3, false, false, true)[0].label)
    }

    @Test
    fun `forward follows navigation state`() {
        assertTrue(entry(BrowserMenuAction.FORWARD, canGoForward = true).enabled)
        assertFalse(entry(BrowserMenuAction.FORWARD, canGoForward = false).enabled)
    }

    @Test
    fun `private browsing disables bookmarks with an explanation`() {
        val private = entry(BrowserMenuAction.BOOKMARKS, privateBrowsing = true)
        assertEquals(UiText(R.string.menu_bookmarks_private), private.label)
        assertFalse(private.enabled)
        val normal = entry(BrowserMenuAction.BOOKMARKS)
        assertEquals(UiText(R.string.bookmarks), normal.label)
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
