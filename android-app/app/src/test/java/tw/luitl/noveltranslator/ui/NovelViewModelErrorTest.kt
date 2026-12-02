package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.translation.TranslationCacheMode
import tw.luitl.noveltranslator.translation.TranslationProvider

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
    fun `cloud providers use a short pause between look-ahead runs`() {
        listOf(
            TranslationProvider.GEMINI,
            TranslationProvider.OPENAI,
            TranslationProvider.GROK,
            TranslationProvider.OPENROUTER,
        ).forEach { provider ->
            assertEquals(300L, chainPauseMillisFor(provider))
        }
    }

    @Test
    fun `ChatGPT Web pauses between look-ahead runs while local providers chain immediately`() {
        assertEquals(1_500L, chainPauseMillisFor(TranslationProvider.CHATGPT_WEB))
        assertEquals(0L, chainPauseMillisFor(TranslationProvider.LOCAL_SERVER))
        assertEquals(0L, chainPauseMillisFor(TranslationProvider.ON_DEVICE))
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
