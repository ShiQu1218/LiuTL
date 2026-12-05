package tw.luitl.noveltranslator.ui

import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.settings.requestBaseUrl
import tw.luitl.noveltranslator.translation.TranslationProvider

/** Model picker entries: built-in models, then the provider's saved ones, then [extra]. */
internal fun availableModelsFor(
    provider: TranslationProvider,
    savedModelNames: Map<TranslationProvider, List<String>>,
    extra: List<String>,
): List<String> = (provider.builtInModels + savedModelNames[provider].orEmpty() + extra).distinct()

/** Loads persisted settings into the settings draft; other fields are the caller's. */
internal fun NovelUiState.withSavedSettings(settings: AppSettings): NovelUiState = copy(
    serverBaseUrl = settings.serverBaseUrl,
    apiToken = settings.apiToken,
    directApiBaseUrl = settings.directApiBaseUrl,
    directApiKey = settings.directApiKey,
    translationProvider = settings.translationProvider,
    modelName = settings.translationModel,
    savedModelNames = settings.savedModelNames,
    isModelNameManuallyEntered = false,
    availableModels = availableModelsFor(
        settings.translationProvider,
        settings.savedModelNames,
        listOf(settings.translationModel),
    ),
    sourceLanguage = settings.sourceLanguage,
    targetLanguage = settings.targetLanguage,
    novelTerminologyMemoryEnabled = settings.novelTerminologyMemoryEnabled,
)

internal fun NovelUiState.withProviderSelected(provider: TranslationProvider): NovelUiState {
    val model = if (translationProvider == provider) modelName else provider.defaultModel
    return copy(
        translationProvider = provider,
        modelName = model,
        availableModels = availableModelsFor(provider, savedModelNames, listOf(model)),
        providerApiKeyDraft = "",
        isModelNameManuallyEntered = false,
        isModelListLoading = false,
        failure = null,
        translationSettingsError = null,
    )
}

internal fun NovelUiState.withSavedModelRemoved(value: String): NovelUiState {
    val model = value.trim()
    if (model.isEmpty()) return this
    val provider = translationProvider
    val remaining = savedModelNames[provider].orEmpty().filterNot { it.equals(model, ignoreCase = true) }
    val updated = if (remaining.isEmpty()) savedModelNames - provider else savedModelNames + (provider to remaining)
    return copy(
        savedModelNames = updated,
        availableModels = availableModelsFor(provider, updated, listOf(modelName)),
        translationSettingsError = null,
    )
}

/** True when saved settings change what a cached or in-flight translation means. */
internal fun translationIdentityChanged(previous: AppSettings, saved: AppSettings): Boolean =
    previous.translationProvider != saved.translationProvider ||
        previous.requestBaseUrl != saved.requestBaseUrl ||
        previous.translationModel != saved.translationModel ||
        previous.sourceLanguage != saved.sourceLanguage ||
        previous.targetLanguage != saved.targetLanguage ||
        previous.novelTerminologyMemoryEnabled != saved.novelTerminologyMemoryEnabled
