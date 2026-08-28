package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserChromeScrollTrackerTest {
    @Test
    fun `small downward deltas collapse only after threshold`() {
        val tracker = BrowserChromeScrollTracker()

        assertNull(tracker.onScroll(scrollY = 18, oldScrollY = 10))
        assertNull(tracker.onScroll(scrollY = 27, oldScrollY = 18))
        assertEquals(true, tracker.onScroll(scrollY = 39, oldScrollY = 27))
    }

    @Test
    fun `direction change discards the previous accumulation`() {
        val tracker = BrowserChromeScrollTracker()

        assertNull(tracker.onScroll(scrollY = 30, oldScrollY = 12))
        assertNull(tracker.onScroll(scrollY = 19, oldScrollY = 30))
        assertEquals(false, tracker.onScroll(scrollY = 9, oldScrollY = 19))
    }

    @Test
    fun `top edge expands and resets accumulated movement`() {
        val tracker = BrowserChromeScrollTracker()

        assertNull(tracker.onScroll(scrollY = 30, oldScrollY = 12))
        assertEquals(false, tracker.onScroll(scrollY = 8, oldScrollY = 30))
        assertNull(tracker.onScroll(scrollY = 18, oldScrollY = 8))
    }
}
