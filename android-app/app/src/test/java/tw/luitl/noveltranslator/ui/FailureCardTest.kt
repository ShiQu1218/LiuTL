package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import tw.luitl.noveltranslator.translation.FailureAction

class FailureCardTest {
    @Test
    fun `action labels`() {
        assertEquals("重試", failureActionLabel(FailureAction.RETRY))
        assertEquals("開啟翻譯設定", failureActionLabel(FailureAction.OPEN_SETTINGS))
    }

    @Test
    fun `retry notice label shows delay and attempt`() {
        assertEquals("5 秒後重試（第 2 次）", retryNoticeLabel(RetryNotice("x", 5, 2)))
    }

    @Test
    fun `page notice lasts four seconds`() {
        assertEquals(4_000L, PAGE_NOTICE_DURATION_MILLIS)
    }
}
