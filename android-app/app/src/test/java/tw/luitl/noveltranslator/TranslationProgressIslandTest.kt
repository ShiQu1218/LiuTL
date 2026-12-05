package tw.luitl.noveltranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.ui.UiText
import tw.luitl.noveltranslator.local.LlamaStats
import tw.luitl.noveltranslator.translation.FailureAction
import tw.luitl.noveltranslator.translation.FailureKind
import tw.luitl.noveltranslator.translation.TranslationFailure
import tw.luitl.noveltranslator.ui.NovelUiState
import tw.luitl.noveltranslator.ui.PageNotice
import tw.luitl.noveltranslator.ui.RetryNotice

class TranslationProgressIslandTest {
    @Test
    fun `local speed label shows reading before tokens and rate afterwards`() {
        assertNull(localSpeedLabel(null))
        assertEquals(UiText(R.string.translation_island_loading), localSpeedLabel(LlamaStats(470, 116.0, 0, 0.0)))
        assertEquals(UiText(R.string.translation_speed_tokens, "11.2"), localSpeedLabel(LlamaStats(470, 116.0, 96, 11.24)))
    }

    @Test
    fun `island hides after active translation completes while automatic translation remains enabled`() {
        assertFalse(
            shouldShowTranslationProgressIsland(
                NovelUiState(translationEnabled = true, isTranslating = false),
            ),
        )
    }

    @Test
    fun `island is visible for active work and hidden after cancellation`() {
        assertTrue(
            shouldShowTranslationProgressIsland(
                NovelUiState(translationEnabled = false, isTranslating = true),
            ),
        )
        assertFalse(shouldShowTranslationProgressIsland(NovelUiState()))
    }

    @Test
    fun `error banner takes precedence over translation island`() {
        assertFalse(
            shouldShowTranslationProgressIsland(
                NovelUiState(
                    translationEnabled = true,
                    isTranslating = true,
                    failure = TranslationFailure(FailureKind.INTERNAL, "t", "h", "d", FailureAction.RETRY),
                ),
            ),
        )
    }

    @Test
    fun `island stays visible while waiting to retry`() {
        assertTrue(
            shouldShowTranslationProgressIsland(
                NovelUiState(
                    translationEnabled = true,
                    isTranslating = true,
                    retryNotice = RetryNotice("連不到翻譯主機", 5, 2),
                ),
            ),
        )
    }

    @Test
    fun `page notice does not hide the island`() {
        assertTrue(
            shouldShowTranslationProgressIsland(
                NovelUiState(isTranslating = true, pageNotice = PageNotice(1, "x")),
            ),
        )
    }
}
