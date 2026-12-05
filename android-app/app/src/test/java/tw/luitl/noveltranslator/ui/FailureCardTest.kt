package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import tw.luitl.noveltranslator.R
import tw.luitl.noveltranslator.translation.FailureAction

class FailureCardTest {
    @Test
    fun `action labels`() {
        assertEquals(R.string.failure_retry, failureActionLabel(FailureAction.RETRY))
        assertEquals(R.string.failure_open_settings, failureActionLabel(FailureAction.OPEN_SETTINGS))
    }

    @Test
    fun `retry notice label shows delay and attempt`() {
        assertEquals(UiText(R.string.failure_retry_countdown, 5, 2), retryNoticeLabel(RetryNotice("x", 5, 2)))
    }

    @Test
    fun `page notice lasts four seconds`() {
        assertEquals(4_000L, PAGE_NOTICE_DURATION_MILLIS)
    }
}
