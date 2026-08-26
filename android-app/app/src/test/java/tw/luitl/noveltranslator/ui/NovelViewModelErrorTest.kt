package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NovelViewModelErrorTest {
    @Test
    fun `null message includes exception type instead of generic fallback`() {
        assertEquals(
            "操作失敗（NullPointerException）",
            userFacingErrorMessage(NullPointerException()),
        )
    }

    @Test
    fun `meaningful exception message is preserved`() {
        assertEquals(
            "本機翻譯快取寫入失敗",
            userFacingErrorMessage(IllegalStateException("  本機翻譯快取寫入失敗  ")),
        )
    }
}
