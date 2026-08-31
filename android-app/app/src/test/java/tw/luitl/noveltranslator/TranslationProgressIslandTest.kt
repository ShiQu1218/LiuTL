package tw.luitl.noveltranslator

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.ui.NovelUiState

class TranslationProgressIslandTest {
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
                    errorMessage = "網頁載入失敗",
                ),
            ),
        )
    }
}
