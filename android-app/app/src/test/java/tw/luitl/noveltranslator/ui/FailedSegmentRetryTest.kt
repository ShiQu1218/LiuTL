package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FailedSegmentRetryTest {
    @Test
    fun `a tap on the active page with failures retries`() {
        assertTrue(failedSegmentRetryAllowed(isActiveBrowser = true, isClearingCache = false, hasPageFailures = true))
    }

    @Test
    fun `a tap without failures on the page does not start translating`() {
        // The retry URL is reachable from page script, so a forged tap must be a no-op.
        assertFalse(failedSegmentRetryAllowed(isActiveBrowser = true, isClearingCache = false, hasPageFailures = false))
    }

    @Test
    fun `a tap from a background tab or a stale browser instance is ignored`() {
        assertFalse(failedSegmentRetryAllowed(isActiveBrowser = false, isClearingCache = false, hasPageFailures = true))
    }

    @Test
    fun `a tap while the cache is being cleared is ignored`() {
        assertFalse(failedSegmentRetryAllowed(isActiveBrowser = true, isClearingCache = true, hasPageFailures = true))
    }
}
