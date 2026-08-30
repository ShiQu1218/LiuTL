package tw.luitl.noveltranslator

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.ui.NovelUiState

class TranslationProgressIslandTest {
    @Test
    fun `island stays visible while automatic translation remains enabled`() {
        assertTrue(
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
}
