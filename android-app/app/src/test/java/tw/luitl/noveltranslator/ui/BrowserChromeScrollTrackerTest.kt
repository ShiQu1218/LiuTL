package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserChromeScrollTrackerTest {
    @Test
    fun `small downward deltas collapse only after threshold`() {
        val tracker = BrowserChromeScrollTracker()

        assertNull(tracker.onScroll(scrollY = 18, oldScrollY = 10, collapsed = false))
        assertNull(tracker.onScroll(scrollY = 27, oldScrollY = 18, collapsed = false))
        assertEquals(true, tracker.onScroll(scrollY = 39, oldScrollY = 27, collapsed = false))
    }

    @Test
    fun `direction change discards the previous accumulation`() {
        val tracker = BrowserChromeScrollTracker()

        assertNull(tracker.onScroll(scrollY = 30, oldScrollY = 12, collapsed = true))
        assertNull(tracker.onScroll(scrollY = 19, oldScrollY = 30, collapsed = true))
        assertEquals(false, tracker.onScroll(scrollY = 9, oldScrollY = 19, collapsed = true))
    }

    @Test
    fun `top edge expands and resets accumulated movement`() {
        val tracker = BrowserChromeScrollTracker()

        assertNull(tracker.onScroll(scrollY = 30, oldScrollY = 12, collapsed = false))
        assertEquals(false, tracker.onScroll(scrollY = 8, oldScrollY = 30, collapsed = true))
        assertNull(tracker.onScroll(scrollY = 18, oldScrollY = 8, collapsed = false))
    }

    @Test
    fun `thresholds scale with display density`() {
        val tracker = BrowserChromeScrollTracker(density = 2.5f)

        assertNull(tracker.onScroll(scrollY = 45, oldScrollY = 10, collapsed = false))
        assertEquals(true, tracker.onScroll(scrollY = 85, oldScrollY = 45, collapsed = false))
    }

    @Test
    fun `single frame spike does not toggle chrome`() {
        val tracker = BrowserChromeScrollTracker()

        assertNull(tracker.onScroll(scrollY = 80, oldScrollY = 10, collapsed = false))
        assertNull(tracker.onScroll(scrollY = 120, oldScrollY = 80, collapsed = true))
    }
}
