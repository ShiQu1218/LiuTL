package tw.luitl.noveltranslator.ui

import tw.luitl.noveltranslator.browser.BrowsingMode
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.settings.DEFAULT_SERVER_BASE_URL
import tw.luitl.noveltranslator.settings.requestApiToken
import tw.luitl.noveltranslator.settings.requestBaseUrl
import tw.luitl.noveltranslator.translation.TranslationFailure
import tw.luitl.noveltranslator.translation.TranslationProvider

typealias TranslationDisplayMode =
    tw.luitl.noveltranslator.translation.TranslationDisplayMode

data class BrowserNavigationRequest(
    val id: Long,
    val tabId: String,
    val url: String,
)

data class BrowserTabUi(
    val id: String,
    val title: String,
    val url: String,
)

data class BookmarkUi(
    val id: String,
    val title: String,
    val url: String,
)

data class PrivateProfileClearRequest(
    val id: Long,
    val profileName: String,
)

data class RetryNotice(
    val title: String,
    val delaySeconds: Int,
    val attempt: Int,
)

data class PageNotice(
    val id: Long,
    val text: String,
)

data class NovelUiState(
    val urlInput: String = "",
    val currentUrl: String = "",
    val pageTitle: String = "新分頁",
    val serverBaseUrl: String = DEFAULT_SERVER_BASE_URL,
    val apiToken: String = "",
    val directApiBaseUrl: String = "",
    val directApiKey: String = "",
    val translationProvider: TranslationProvider = AppSettings().translationProvider,
    /** Kept only in memory until the translation server confirms encrypted storage. */
    val providerApiKeyDraft: String = "",
    val configuredCloudProviders: Set<TranslationProvider> = emptySet(),
    val modelName: String = AppSettings().translationModel,
    val savedModelNames: Map<TranslationProvider, List<String>> = emptyMap(),
    /** True only while the settings sheet contains a newly typed cloud model name. */
    val isModelNameManuallyEntered: Boolean = false,
    val sourceLanguage: String = AppSettings().sourceLanguage,
    val targetLanguage: String = AppSettings().targetLanguage,
    val novelTerminologyMemoryEnabled: Boolean = AppSettings().novelTerminologyMemoryEnabled,
    val availableModels: List<String> = AppSettings().translationProvider.builtInModels,
    val isModelListLoading: Boolean = false,
    val translationSettingsError: String? = null,
    val isTranslationSettingsSaving: Boolean = false,
    val translationSettingsSaveId: Long = 0,
    val translationSettingsRequestId: Long = 0,
    val displayMode: TranslationDisplayMode = TranslationDisplayMode.BILINGUAL,
    val tabs: List<BrowserTabUi> = emptyList(),
    val activeTabId: String = "",
    val browsingMode: BrowsingMode = BrowsingMode.OPEN,
    val webViewProfileName: String? = null,
    val privateProfileClearRequest: PrivateProfileClearRequest? = null,
    val bookmarks: List<BookmarkUi> = emptyList(),
    val isCurrentPageBookmarked: Boolean = false,
    val navigationRequest: BrowserNavigationRequest? = null,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val settingsExpanded: Boolean = false,
    val isPageLoading: Boolean = false,
    val pageProgress: Int = 0,
    /** Enables automatic viewport translation; the bottom action toggles it. */
    val translationEnabled: Boolean = false,
    val isTranslating: Boolean = false,
    val completedInRun: Int = 0,
    val totalInRun: Int = 0,
    val statusMessage: String = "輸入網址或搜尋文字",
    val failure: TranslationFailure? = null,
    val retryNotice: RetryNotice? = null,
    val pageNotice: PageNotice? = null,
    val browserInstance: Int = 0,
    val showClearCacheConfirmation: Boolean = false,
    val isClearingCache: Boolean = false,
) {
    /** The URL field shown and edited for the selected provider. */
    val requestBaseUrl: String
        get() = if (translationProvider == TranslationProvider.OPENAI_COMPATIBLE) directApiBaseUrl else serverBaseUrl

    /** The credential field shown and edited for the selected provider. */
    val requestApiToken: String
        get() = if (translationProvider == TranslationProvider.OPENAI_COMPATIBLE) directApiKey else apiToken

    /** Edits only the selected provider's URL slot, so the other slot can never be reused. */
    fun withRequestBaseUrl(value: String): NovelUiState =
        if (translationProvider == TranslationProvider.OPENAI_COMPATIBLE) {
            copy(directApiBaseUrl = value)
        } else {
            copy(serverBaseUrl = value)
        }

    /** Edits only the selected provider's credential slot. */
    fun withRequestApiToken(value: String): NovelUiState =
        if (translationProvider == TranslationProvider.OPENAI_COMPATIBLE) {
            copy(directApiKey = value)
        } else {
            copy(apiToken = value)
        }
}
