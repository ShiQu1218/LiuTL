package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.translation.FailureAction
import tw.luitl.noveltranslator.translation.FailureKind
import tw.luitl.noveltranslator.translation.TranslationFailure
import tw.luitl.noveltranslator.translation.TranslationProvider

class TranslationSettingsDraftTest {
    private val gemini = TranslationProvider.GEMINI

    @Test
    fun `available models list built-in, then saved, then extras, without duplicates`() {
        val models = availableModelsFor(
            gemini,
            mapOf(gemini to listOf("custom-a"), TranslationProvider.LOCAL_SERVER to listOf("other")),
            listOf("custom-a", "custom-b"),
        )

        assertEquals(gemini.builtInModels + listOf("custom-a", "custom-b"), models)
    }

    @Test
    fun `saved settings replace the draft and clear the manual-entry flag`() {
        val settings = AppSettings(
            serverBaseUrl = "https://server.example/",
            apiToken = "token",
            translationProvider = gemini,
            translationModel = "custom-a",
            sourceLanguage = "ja",
            targetLanguage = "zh-CN",
            novelTerminologyMemoryEnabled = false,
            savedModelNames = mapOf(gemini to listOf("custom-a")),
            directApiBaseUrl = "https://direct.example/v1",
            directApiKey = "key",
        )

        val state = NovelUiState(isModelNameManuallyEntered = true, providerApiKeyDraft = "draft")
            .withSavedSettings(settings)

        assertEquals("https://server.example/", state.serverBaseUrl)
        assertEquals("token", state.apiToken)
        assertEquals("https://direct.example/v1", state.directApiBaseUrl)
        assertEquals("key", state.directApiKey)
        assertEquals(gemini, state.translationProvider)
        assertEquals("custom-a", state.modelName)
        assertEquals(mapOf(gemini to listOf("custom-a")), state.savedModelNames)
        assertFalse(state.isModelNameManuallyEntered)
        assertEquals(gemini.builtInModels + "custom-a", state.availableModels)
        assertEquals("ja", state.sourceLanguage)
        assertEquals("zh-CN", state.targetLanguage)
        assertFalse(state.novelTerminologyMemoryEnabled)
        // Fields outside the saved settings are left to the caller.
        assertEquals("draft", state.providerApiKeyDraft)
    }

    @Test
    fun `switching provider resets the model to its default and clears drafts`() {
        val state = NovelUiState(
            translationProvider = TranslationProvider.LOCAL_SERVER,
            modelName = "local-model",
            providerApiKeyDraft = "draft",
            isModelNameManuallyEntered = true,
            isModelListLoading = true,
            translationSettingsError = "error",
            failure = TranslationFailure(FailureKind.UNREACHABLE, "t", "h", "d", FailureAction.RETRY),
            savedModelNames = mapOf(gemini to listOf("custom-a")),
        ).withProviderSelected(gemini)

        assertEquals(gemini, state.translationProvider)
        assertEquals(gemini.defaultModel, state.modelName)
        assertEquals((gemini.builtInModels + "custom-a" + gemini.defaultModel).distinct(), state.availableModels)
        assertEquals("", state.providerApiKeyDraft)
        assertFalse(state.isModelNameManuallyEntered)
        assertFalse(state.isModelListLoading)
        assertEquals(null, state.translationSettingsError)
        assertEquals(null, state.failure)
    }

    @Test
    fun `reselecting the same provider keeps the chosen model`() {
        val state = NovelUiState(translationProvider = gemini, modelName = "custom-a")
            .withProviderSelected(gemini)

        assertEquals("custom-a", state.modelName)
    }

    @Test
    fun `removing a saved model ignores case and drops an emptied provider entry`() {
        val state = NovelUiState(
            translationProvider = gemini,
            modelName = gemini.defaultModel,
            savedModelNames = mapOf(gemini to listOf("Custom-A"), TranslationProvider.LOCAL_SERVER to listOf("x")),
        ).withSavedModelRemoved(" custom-a ")

        assertEquals(mapOf(TranslationProvider.LOCAL_SERVER to listOf("x")), state.savedModelNames)
        assertEquals((gemini.builtInModels + gemini.defaultModel).distinct(), state.availableModels)
    }

    @Test
    fun `removing one of several saved models keeps the rest in order`() {
        val state = NovelUiState(
            translationProvider = gemini,
            modelName = "custom-c",
            savedModelNames = mapOf(gemini to listOf("custom-a", "custom-b", "custom-c")),
        ).withSavedModelRemoved("custom-b")

        assertEquals(mapOf(gemini to listOf("custom-a", "custom-c")), state.savedModelNames)
        assertEquals(gemini.builtInModels + listOf("custom-a", "custom-c"), state.availableModels)
    }

    @Test
    fun `removing a blank model name changes nothing`() {
        val before = NovelUiState(savedModelNames = mapOf(gemini to listOf("a")))

        assertEquals(before, before.withSavedModelRemoved("  "))
    }

    @Test
    fun `translation identity changes with provider, endpoint, model, languages or memory`() {
        val base = AppSettings(translationProvider = gemini, translationModel = "m")

        assertFalse(translationIdentityChanged(base, base.copy(displayMode = base.displayMode)))
        assertFalse(translationIdentityChanged(base, base.copy(directApiKey = "rotated")))
        listOf(
            base.copy(translationProvider = TranslationProvider.LOCAL_SERVER),
            base.copy(serverBaseUrl = "https://elsewhere.example/"),
            base.copy(translationModel = "n"),
            base.copy(sourceLanguage = "ko"),
            base.copy(targetLanguage = "en"),
            base.copy(novelTerminologyMemoryEnabled = !base.novelTerminologyMemoryEnabled),
        ).forEach { saved -> assertTrue(saved.toString(), translationIdentityChanged(base, saved)) }

        val direct = AppSettings(translationProvider = TranslationProvider.OPENAI_COMPATIBLE, translationModel = "m")
        assertTrue(translationIdentityChanged(direct, direct.copy(directApiBaseUrl = "https://other.example/v1")))
        assertFalse(translationIdentityChanged(direct, direct.copy(serverBaseUrl = "https://elsewhere.example/")))
    }
}
