package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.translation.TranslationCacheMode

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

    @Test
    fun `translation options inherit novel terminology memory setting`() {
        val options = translationOptionsFor(
            AppSettings(novelTerminologyMemoryEnabled = false),
        )

        assertEquals(false, options.novelTerminologyMemoryEnabled)
    }

    @Test
    fun `ephemeral translation options disable terminology memory`() {
        val options = translationOptionsFor(
            settings = AppSettings(novelTerminologyMemoryEnabled = true),
            cacheMode = TranslationCacheMode.EPHEMERAL,
        )

        assertEquals(TranslationCacheMode.EPHEMERAL, options.cacheMode)
        assertEquals(false, options.novelTerminologyMemoryEnabled)
    }

    @Test
    fun `initial browser session activates even when restored tab keeps default id`() {
        assertTrue(
            shouldActivateBrowserSession(
                initialSession = true,
                previousActiveId = "initial-tab",
                activeTabId = "initial-tab",
            ),
        )
        assertFalse(
            shouldActivateBrowserSession(
                initialSession = false,
                previousActiveId = "initial-tab",
                activeTabId = "initial-tab",
            ),
        )
    }
}
