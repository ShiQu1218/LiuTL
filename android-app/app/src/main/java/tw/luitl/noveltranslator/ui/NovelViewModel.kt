package tw.luitl.noveltranslator.ui

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.luitl.noveltranslator.NovelTranslatorApplication
import tw.luitl.noveltranslator.browser.Bookmark
import tw.luitl.noveltranslator.browser.BrowsingMode
import tw.luitl.noveltranslator.browser.BrowserRepository
import tw.luitl.noveltranslator.browser.BrowserSession
import tw.luitl.noveltranslator.browser.BrowserTab
import tw.luitl.noveltranslator.browser.DEFAULT_TAB_TITLE
import tw.luitl.noveltranslator.browser.PrivateBrowserSession
import tw.luitl.noveltranslator.browser.PrivateBrowserSessionController
import tw.luitl.noveltranslator.browser.PersistentWebViewStateStore
import tw.luitl.noveltranslator.browser.defaultBrowserSession
import tw.luitl.noveltranslator.network.TranslationApiException
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.settings.DEFAULT_SERVER_BASE_URL
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.settings.TranslationDisplayPreference
import tw.luitl.noveltranslator.settings.requestApiToken
import tw.luitl.noveltranslator.settings.requestBaseUrl
import tw.luitl.noveltranslator.settings.savedModelNamesWith
import tw.luitl.noveltranslator.translation.FailedSegment
import tw.luitl.noveltranslator.translation.TranslationCacheMode
import tw.luitl.noveltranslator.translation.TranslationEngine
import tw.luitl.noveltranslator.translation.TranslationFailure
import tw.luitl.noveltranslator.translation.TranslationOptions
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.translation.classifyTranslationFailure
import tw.luitl.noveltranslator.translation.partialTranslationFailure
import tw.luitl.noveltranslator.translation.settingsErrorMessage
import tw.luitl.noveltranslator.web.WebPageGateway
import tw.luitl.noveltranslator.web.PRIVATE_PROFILE_PREFIX
import tw.luitl.noveltranslator.web.browserInputToUrl
import java.util.UUID

typealias TranslationDisplayMode =
    tw.luitl.noveltranslator.translation.TranslationDisplayMode

internal const val TRANSLATE_INTENT_GRACE_MILLIS = 3_000L

internal const val CLOUD_CHAIN_PAUSE_MILLIS = 300L
internal const val CHATGPT_WEB_CHAIN_PAUSE_MILLIS = 1_500L

/** Pause before the next automatic look-ahead run based on provider rate-limit characteristics. */
internal fun chainPauseMillisFor(provider: TranslationProvider): Long = when {
    provider.usesCloudProvider -> CLOUD_CHAIN_PAUSE_MILLIS
    provider == TranslationProvider.CHATGPT_WEB -> CHATGPT_WEB_CHAIN_PAUSE_MILLIS
    else -> 0L
}

/** A retry tap counts only on the active page, outside cache clearing, when it has failures. */
internal fun failedSegmentRetryAllowed(
    isActiveBrowser: Boolean,
    isClearingCache: Boolean,
    hasPageFailures: Boolean,
): Boolean = isActiveBrowser && !isClearingCache && hasPageFailures

/** True when a page-start that follows a translate tap should keep the user's intent. */
internal fun shouldKeepTranslateIntent(tappedAtMillis: Long?, nowMillis: Long): Boolean =
    tappedAtMillis != null && nowMillis - tappedAtMillis in 0..TRANSLATE_INTENT_GRACE_MILLIS

internal fun translationOptionsFor(
    settings: AppSettings,
    cacheMode: TranslationCacheMode = TranslationCacheMode.PERSISTENT,
): TranslationOptions = TranslationOptions(
    provider = settings.translationProvider,
    model = settings.translationModel,
    sourceLanguage = settings.sourceLanguage,
    targetLanguage = settings.targetLanguage,
    novelTerminologyMemoryEnabled =
        settings.novelTerminologyMemoryEnabled && cacheMode == TranslationCacheMode.PERSISTENT,
    cacheMode = cacheMode,
)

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

class NovelViewModel(
    private val settingsRepository: SettingsRepository,
    private val browserRepository: BrowserRepository,
    private val translationEngine: TranslationEngine,
    private val webViewStateStore: PersistentWebViewStateStore,
) : ViewModel() {
    val pageGateway = WebPageGateway()

    private val _uiState = MutableStateFlow(NovelUiState())
    val uiState: StateFlow<NovelUiState> = _uiState.asStateFlow()

    private val workCoordinator = WorkCoordinator(viewModelScope, ::process)
    private var pageReadyWork: Job? = null
    private var modelCatalogJob: Job? = null
    private var credentialStatusJob: Job? = null
    private var pageEpoch: Long = 0
    private var pageNoticeSequence = 0L
    private val retryTracker = TranslationRetryTracker()
    private var retryJob: Job? = null
    private var chainJob: Job? = null
    private var retryPending = false
    // Segments of the current page that failed while their batch succeeded.
    private var pageFailedSegments: List<FailedSegment> = emptyList()
    private var translateWhenLoaded = false
    private var translateTappedAtMillis: Long? = null
    private var navigationSequence: Long = 0
    private var currentSettings = AppSettings()
    private var openSession = defaultBrowserSession()
    private val privateSessionController = PrivateBrowserSessionController()
    private var privateProfileName: String? = null
    private var privateProfileClearSequence = 0L
    private var settingsLoaded = false
    private var browserSessionLoaded = false
    private val browserViewStates = linkedMapOf<String, Bundle>()
    private val discardedBrowserTabs = linkedSetOf<String>()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collectLatest { settings ->
                val isInitialLoad = !settingsLoaded
                settingsLoaded = true
                currentSettings = settings
                _uiState.update { state ->
                    state.copy(
                        serverBaseUrl = settings.serverBaseUrl,
                        apiToken = settings.apiToken,
                        directApiBaseUrl = settings.directApiBaseUrl,
                        directApiKey = settings.directApiKey,
                        translationProvider = settings.translationProvider,
                        modelName = settings.translationModel,
                        savedModelNames = settings.savedModelNames,
                        isModelNameManuallyEntered = false,
                        sourceLanguage = settings.sourceLanguage,
                        targetLanguage = settings.targetLanguage,
                        novelTerminologyMemoryEnabled = settings.novelTerminologyMemoryEnabled,
                        availableModels = (
                            settings.translationProvider.builtInModels +
                                settings.savedModelNames[settings.translationProvider].orEmpty() +
                                settings.translationModel
                            ).distinct(),
                        displayMode = if (isInitialLoad) {
                            settings.displayMode.toDisplayMode()
                        } else {
                            state.displayMode
                        },
                    )
                }
                if (isInitialLoad && _uiState.value.currentUrl.isNotBlank()) {
                    pageGateway.applyDisplayMode(_uiState.value.displayMode)
                    if (_uiState.value.translationEnabled) {
                        workCoordinator.submit(
                            WorkRequest(pageEpoch, WorkMode.TRANSLATE_VIEWPORT),
                        )
                    } else {
                        scheduleCacheRestore(pageEpoch)
                    }
                }
            }
        }
        viewModelScope.launch {
            browserRepository.session.collectLatest(::applyBrowserSession)
        }
    }

    fun onUrlInputChanged(value: String) {
        _uiState.update { it.copy(urlInput = value, failure = null) }
    }

    fun onNavigateInput() {
        val state = _uiState.value
        runCatching { browserInputToUrl(state.urlInput) }
            .onSuccess { url -> requestNavigation(state.activeTabId, url) }
            .onFailure(::showNotice)
    }

    fun onNavigationRequestConsumed(id: Long) {
        _uiState.update { state ->
            if (state.navigationRequest?.id == id) state.copy(navigationRequest = null) else state
        }
    }

    fun onServerBaseUrlChanged(value: String) {
        credentialStatusJob?.cancel()
        _uiState.update {
            it.withRequestBaseUrl(value).copy(
                configuredCloudProviders = emptySet(),
                failure = null,
                translationSettingsError = null,
            )
        }
    }

    fun onApiTokenChanged(value: String) {
        credentialStatusJob?.cancel()
        _uiState.update {
            it.withRequestApiToken(value).copy(
                configuredCloudProviders = emptySet(),
                failure = null,
                translationSettingsError = null,
            )
        }
    }

    fun onProviderApiKeyChanged(value: String) {
        _uiState.update { state ->
            state.copy(
                providerApiKeyDraft = value,
                failure = null,
                translationSettingsError = null,
            )
        }
    }

    fun onTranslationProviderChanged(provider: TranslationProvider) {
        _uiState.update { state ->
            val model = if (state.translationProvider == provider) {
                state.modelName
            } else {
                provider.defaultModel
            }
            state.copy(
                translationProvider = provider,
                modelName = model,
                availableModels = (
                    provider.builtInModels +
                        state.savedModelNames[provider].orEmpty() +
                        model
                    ).distinct(),
                providerApiKeyDraft = "",
                isModelNameManuallyEntered = false,
                isModelListLoading = false,
                failure = null,
                translationSettingsError = null,
            )
        }
        if (provider.usesCloudProvider) {
            loadProviderCredentialStatuses()
        }
        loadModelCatalog(provider)
    }

    fun onModelNameChanged(value: String) {
        _uiState.update {
            it.copy(
                modelName = value,
                isModelNameManuallyEntered = false,
                translationSettingsError = null,
            )
        }
    }

    fun onManualModelNameChanged(value: String) {
        _uiState.update {
            it.copy(
                modelName = value,
                isModelNameManuallyEntered = true,
                translationSettingsError = null,
            )
        }
    }

    fun onSavedModelNameRemoved(value: String) {
        val model = value.trim()
        if (model.isEmpty()) return
        _uiState.update { state ->
            val provider = state.translationProvider
            val remaining = state.savedModelNames[provider].orEmpty().filterNot {
                it.equals(model, ignoreCase = true)
            }
            val savedModelNames = state.savedModelNames.toMutableMap().apply {
                if (remaining.isEmpty()) {
                    remove(provider)
                } else {
                    put(provider, remaining)
                }
            }
            state.copy(
                savedModelNames = savedModelNames,
                availableModels = (
                    provider.builtInModels + remaining + state.modelName
                    ).distinct(),
                translationSettingsError = null,
            )
        }
    }

    fun onSourceLanguageChanged(value: String) {
        _uiState.update {
            it.copy(
                sourceLanguage = value,
                translationSettingsError = null,
            )
        }
    }

    fun onTargetLanguageChanged(value: String) {
        _uiState.update {
            it.copy(
                targetLanguage = value,
                translationSettingsError = null,
            )
        }
    }

    fun onDisplayModeChanged(mode: TranslationDisplayMode) {
        _uiState.update {
            it.copy(
                displayMode = mode,
                failure = null,
            )
        }
        viewModelScope.launch { pageGateway.applyDisplayMode(mode) }
    }

    fun onNovelTerminologyMemoryEnabledChanged(enabled: Boolean) {
        _uiState.update {
            it.copy(
                novelTerminologyMemoryEnabled = enabled,
                translationSettingsError = null,
            )
        }
    }

    fun onTranslationSettingsRequestHandled() {
        _uiState.update { it.copy(translationSettingsRequestId = 0) }
    }

    fun onTranslationSettingsOpened() {
        if (_uiState.value.translationProvider.usesCloudProvider) {
            loadProviderCredentialStatuses()
        }
        loadModelCatalog(_uiState.value.translationProvider)
    }

    private fun loadModelCatalog(provider: TranslationProvider) {
        modelCatalogJob?.cancel()
        val snapshot = _uiState.value
        if (snapshot.translationProvider != provider) return
        if (!provider.supportsModelCatalog) {
            _uiState.update { state ->
                if (state.translationProvider != provider) {
                    state
                } else {
                    state.copy(
                        availableModels = (
                            provider.builtInModels +
                                state.savedModelNames[provider].orEmpty() +
                                state.modelName
                            ).distinct(),
                        isModelListLoading = false,
                        translationSettingsError = null,
                    )
                }
            }
            return
        }
        val shouldLoad = snapshot.requestBaseUrl.isNotBlank() &&
            (provider == TranslationProvider.LOCAL_SERVER || snapshot.requestApiToken.isNotBlank())
        _uiState.update { state ->
            if (state.translationProvider != provider) {
                state
            } else {
                state.copy(
                    availableModels = (
                        provider.builtInModels +
                            state.savedModelNames[provider].orEmpty() +
                            state.modelName
                        ).distinct(),
                    isModelListLoading = shouldLoad,
                    translationSettingsError = null,
                )
            }
        }
        if (!shouldLoad) return

        modelCatalogJob = viewModelScope.launch {
            runCatching {
                translationEngine.fetchModelCatalog(
                    provider = provider,
                    baseUrl = snapshot.requestBaseUrl,
                    apiToken = snapshot.requestApiToken,
                )
            }.onSuccess { catalog ->
                _uiState.update { state ->
                    if (state.translationProvider != provider) {
                        state
                    } else {
                        state.copy(
                            availableModels = (
                                provider.builtInModels +
                                    state.savedModelNames[provider].orEmpty() +
                                    catalog.models.map { model -> model.id } +
                                    state.modelName
                                ).distinct(),
                            isModelListLoading = false,
                            translationSettingsError = null,
                        )
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update { state ->
                    if (state.translationProvider != provider) {
                        state
                    } else {
                        state.copy(
                            isModelListLoading = false,
                            translationSettingsError =
                            settingsErrorMessage(error, provider, "讀取模型清單失敗"),
                        )
                    }
                }
            }
        }
    }

    private fun loadProviderCredentialStatuses() {
        credentialStatusJob?.cancel()
        val snapshot = _uiState.value
        if (snapshot.apiToken.isBlank()) return
        credentialStatusJob = viewModelScope.launch {
            runCatching {
                translationEngine.configuredCloudProviders(
                    baseUrl = snapshot.serverBaseUrl,
                    apiToken = snapshot.apiToken,
                )
            }.onSuccess { configuredProviders ->
                _uiState.update { state ->
                    state.copy(configuredCloudProviders = configuredProviders)
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                _uiState.update { state ->
                    state.copy(
                        translationSettingsError =
                            settingsErrorMessage(
                                error,
                                snapshot.translationProvider,
                                "讀取雲端 API 金鑰狀態失敗",
                            ),
                    )
                }
            }
        }
    }

    fun onTranslationSettingsDismissed() {
        modelCatalogJob?.cancel()
        credentialStatusJob?.cancel()
        val settings = currentSettings
        val mode = settings.displayMode.toDisplayMode()
        _uiState.update {
            it.copy(
                serverBaseUrl = settings.serverBaseUrl,
                apiToken = settings.apiToken,
                directApiBaseUrl = settings.directApiBaseUrl,
                directApiKey = settings.directApiKey,
                translationProvider = settings.translationProvider,
                providerApiKeyDraft = "",
                modelName = settings.translationModel,
                savedModelNames = settings.savedModelNames,
                isModelNameManuallyEntered = false,
                availableModels = (
                    settings.translationProvider.builtInModels +
                        settings.savedModelNames[settings.translationProvider].orEmpty() +
                        settings.translationModel
                    ).distinct(),
                sourceLanguage = settings.sourceLanguage,
                targetLanguage = settings.targetLanguage,
                novelTerminologyMemoryEnabled = settings.novelTerminologyMemoryEnabled,
                displayMode = mode,
                isModelListLoading = false,
                translationSettingsError = null,
            )
        }
        viewModelScope.launch { pageGateway.applyDisplayMode(mode) }
    }

    fun toggleSettings() {
        _uiState.update { it.copy(settingsExpanded = !it.settingsExpanded) }
    }

    fun saveSettings() {
        modelCatalogJob?.cancel()
        credentialStatusJob?.cancel()
        val draft = _uiState.value
        val previousSettings = currentSettings
        _uiState.update {
            it.copy(isTranslationSettingsSaving = true, translationSettingsError = null)
        }
        viewModelScope.launch {
            runCatching {
                val savedModelNames = if (draft.isModelNameManuallyEntered) {
                    savedModelNamesWith(
                        draft.savedModelNames,
                        draft.translationProvider,
                        draft.modelName,
                    )
                } else {
                    draft.savedModelNames
                }
                val normalized = settingsRepository.normalize(
                    AppSettings(
                        serverBaseUrl = draft.serverBaseUrl,
                        apiToken = draft.apiToken,
                        directApiBaseUrl = draft.directApiBaseUrl,
                        directApiKey = draft.directApiKey,
                        translationProvider = draft.translationProvider,
                        translationModel = draft.modelName,
                        sourceLanguage = draft.sourceLanguage,
                        targetLanguage = draft.targetLanguage,
                        displayMode = draft.displayMode.toPreference(),
                        novelTerminologyMemoryEnabled = draft.novelTerminologyMemoryEnabled,
                        savedModelNames = savedModelNames,
                    ),
                )
                if (normalized.translationProvider.usesCloudProvider) {
                    val apiKey = draft.providerApiKeyDraft.trim()
                    if (apiKey.isNotEmpty()) {
                        translationEngine.saveProviderCredential(
                            provider = normalized.translationProvider,
                            baseUrl = normalized.serverBaseUrl,
                            apiToken = normalized.apiToken,
                            apiKey = apiKey,
                        )
                    } else {
                        require(
                            translationEngine.isProviderCredentialConfigured(
                                provider = normalized.translationProvider,
                                baseUrl = normalized.serverBaseUrl,
                                apiToken = normalized.apiToken,
                            ),
                        ) {
                            "請輸入 ${normalized.translationProvider.wireName} API 金鑰"
                        }
                    }
                }
                settingsRepository.save(normalized)
            }.onSuccess { saved ->
                val translationIdentityChanged =
                    previousSettings.translationProvider != saved.translationProvider ||
                        previousSettings.requestBaseUrl != saved.requestBaseUrl ||
                        previousSettings.translationModel != saved.translationModel ||
                        previousSettings.sourceLanguage != saved.sourceLanguage ||
                        previousSettings.targetLanguage != saved.targetLanguage ||
                        previousSettings.novelTerminologyMemoryEnabled !=
                            saved.novelTerminologyMemoryEnabled
                currentSettings = saved
                if (translationIdentityChanged) cancelPageWork()
                _uiState.update {
                    it.copy(
                        serverBaseUrl = saved.serverBaseUrl,
                        apiToken = saved.apiToken,
                        directApiBaseUrl = saved.directApiBaseUrl,
                        directApiKey = saved.directApiKey,
                        translationProvider = saved.translationProvider,
                        providerApiKeyDraft = "",
                        modelName = saved.translationModel,
                        savedModelNames = saved.savedModelNames,
                        isModelNameManuallyEntered = false,
                        availableModels = (
                            saved.translationProvider.builtInModels +
                                saved.savedModelNames[saved.translationProvider].orEmpty() +
                                saved.translationModel
                            ).distinct(),
                        sourceLanguage = saved.sourceLanguage,
                        targetLanguage = saved.targetLanguage,
                        novelTerminologyMemoryEnabled = saved.novelTerminologyMemoryEnabled,
                        displayMode = saved.displayMode.toDisplayMode(),
                        isModelListLoading = false,
                        settingsExpanded = false,
                        statusMessage = "翻譯設定已儲存",
                        failure = null,
                        translationSettingsError = null,
                        isTranslationSettingsSaving = false,
                        translationSettingsSaveId = it.translationSettingsSaveId + 1,
                        translationEnabled = if (translationIdentityChanged) {
                            false
                        } else {
                            it.translationEnabled
                        },
                    )
                }
                if (translationIdentityChanged) {
                    viewModelScope.launch {
                        pageGateway.clearTranslations()
                        pageGateway.applyDisplayMode(_uiState.value.displayMode)
                    }
                }
                if (saved.translationProvider.usesCloudProvider) {
                    loadProviderCredentialStatuses()
                }
                if (saved.translationProvider.usesGatewayProvider) {
                    loadModelCatalog(saved.translationProvider)
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        translationSettingsError = settingsErrorMessage(error, draft.translationProvider, "設定儲存失敗"),
                        isTranslationSettingsSaving = false,
                    )
                }
            }
        }
    }

    fun onNewTab() {
        if (_uiState.value.browsingMode == BrowsingMode.PRIVATE) {
            applyPrivateSession(privateSessionController.createTab())
        } else {
            launchBrowserMutation { browserRepository.createTab() }
        }
    }

    fun onLinkOpenedInNewTab(url: String) {
        if (_uiState.value.browsingMode == BrowsingMode.PRIVATE) {
            applyPrivateSession(privateSessionController.createTab(url = url, title = url))
        } else {
            launchBrowserMutation { browserRepository.createTab(url = url, title = url) }
        }
    }

    fun onTabSelected(tabId: String) {
        if (tabId == _uiState.value.activeTabId) return
        if (_uiState.value.browsingMode == BrowsingMode.PRIVATE) {
            applyPrivateSession(privateSessionController.switchTab(tabId))
        } else {
            launchBrowserMutation { browserRepository.switchTab(tabId) }
        }
    }

    fun onTabClosed(tabId: String) {
        discardBrowserState(tabId)
        if (_uiState.value.browsingMode == BrowsingMode.PRIVATE) {
            val session = privateSessionController.closeTab(tabId)
            if (session.tabs.isEmpty()) {
                val profileToClear = privateProfileName
                privateProfileName = null
                showOpenSession()
                translationEngine.clearEphemeralCache()
                if (profileToClear != null) {
                    _uiState.update {
                        it.copy(
                            privateProfileClearRequest = PrivateProfileClearRequest(
                                id = ++privateProfileClearSequence,
                                profileName = profileToClear,
                            ),
                        )
                    }
                }
            } else {
                applyPrivateSession(session)
            }
        } else {
            launchBrowserMutation { browserRepository.closeTab(tabId) }
        }
    }

    fun onBrowsingModeSelected(mode: BrowsingMode) {
        if (mode == _uiState.value.browsingMode) return
        when (mode) {
            BrowsingMode.PRIVATE -> {
                if (privateProfileName == null) {
                    privateProfileName = PRIVATE_PROFILE_PREFIX + UUID.randomUUID()
                }
                showPrivateSession(privateSessionController.ensureTab())
            }

            BrowsingMode.OPEN -> showOpenSession()
        }
    }

    fun onPrivateProfileCleared(requestId: Long) {
        _uiState.update { state ->
            if (state.privateProfileClearRequest?.id == requestId) {
                state.copy(privateProfileClearRequest = null)
            } else {
                state
            }
        }
    }

    fun restoreBrowserState(tabId: String): Bundle? {
        if (tabId in discardedBrowserTabs) return null
        browserViewStates.remove(tabId)?.let { return it }
        if (openSession.tabs.none { it.id == tabId }) return null
        return runCatching { webViewStateStore.restore(tabId) }
            .onFailure { error -> Log.w(LOG_TAG, "瀏覽紀錄還原失敗", error) }
            .getOrNull()
    }

    fun saveBrowserState(tabId: String, state: Bundle) {
        if (tabId in discardedBrowserTabs) return
        browserViewStates.remove(tabId)
        browserViewStates[tabId] = Bundle(state)
        while (browserViewStates.size > MAX_RETAINED_BROWSER_STATES) {
            browserViewStates.remove(browserViewStates.keys.first())
        }
        if (openSession.tabs.any { it.id == tabId }) {
            runCatching { webViewStateStore.save(tabId, state) }
                .onFailure { error -> Log.w(LOG_TAG, "瀏覽紀錄儲存失敗", error) }
        }
    }

    fun discardBrowserState(tabId: String) {
        discardedBrowserTabs += tabId
        browserViewStates.remove(tabId)
        runCatching { webViewStateStore.delete(tabId) }
            .onFailure { error -> Log.w(LOG_TAG, "瀏覽紀錄刪除失敗", error) }
        while (discardedBrowserTabs.size > MAX_DISCARDED_BROWSER_MARKERS) {
            discardedBrowserTabs.remove(discardedBrowserTabs.first())
        }
    }

    fun releaseRetainedBrowserStates() {
        browserViewStates.clear()
    }

    fun onBookmarkToggle() {
        val state = _uiState.value
        if (state.browsingMode == BrowsingMode.PRIVATE) {
            showNotice(IllegalStateException("隱密瀏覽不會保存書籤或瀏覽紀錄"))
            return
        }
        if (state.currentUrl.isBlank()) return
        launchBrowserMutation {
            browserRepository.toggleBookmark(state.pageTitle, state.currentUrl)
        }
    }

    fun onBookmarkSelected(bookmarkId: String) {
        if (_uiState.value.browsingMode == BrowsingMode.PRIVATE) return
        val bookmark = openSession.bookmarks.firstOrNull { it.id == bookmarkId } ?: return
        requestNavigation(_uiState.value.activeTabId, bookmark.url)
    }

    fun onBookmarkDeleted(bookmarkId: String) {
        launchBrowserMutation { browserRepository.removeBookmark(bookmarkId) }
    }

    fun requestClearCache() {
        if (_uiState.value.isClearingCache) return
        _uiState.update { it.copy(showClearCacheConfirmation = true) }
    }

    fun dismissClearCache() {
        _uiState.update { it.copy(showClearCacheConfirmation = false) }
    }

    fun confirmClearCache() {
        if (_uiState.value.isClearingCache) return
        cancelPageWork()
        clearTranslateIntent()
        _uiState.update {
            it.copy(
                showClearCacheConfirmation = false,
                isClearingCache = true,
                translationEnabled = false,
                isTranslating = false,
            )
        }
        viewModelScope.launch {
            runCatching {
                workCoordinator.cancelActiveAndJoin()
                translationEngine.clearCache()
                pageGateway.clearTranslations()
            }
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            displayMode = TranslationDisplayMode.ORIGINAL,
                            isClearingCache = false,
                            completedInRun = 0,
                            totalInRun = 0,
                            statusMessage = "本機翻譯快取已清除",
                            failure = null,
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update { it.copy(isClearingCache = false) }
                    showNotice(error)
                }
        }
    }

    fun onPageStarted(tabId: String, instance: Int, url: String) {
        if (!isActiveBrowser(tabId, instance)) return
        // A tap made while loading (or just before this page-start) carries over once.
        val keepIntent = translateWhenLoaded ||
            (
                _uiState.value.translationEnabled &&
                    shouldKeepTranslateIntent(translateTappedAtMillis, SystemClock.elapsedRealtime())
                )
        cancelPageWork()
        translateWhenLoaded = keepIntent
        val title = _uiState.value.pageTitle
        _uiState.update {
            it.copy(
                currentUrl = url,
                urlInput = url,
                isPageLoading = true,
                pageProgress = 0,
                translationEnabled = keepIntent,
                isTranslating = keepIntent,
                completedInRun = 0,
                totalInRun = 0,
                statusMessage = if (keepIntent) "等待網頁載入完成…" else "正在載入網頁…",
                failure = null,
            )
        }
        if (tabId.isNotBlank()) {
            updateActiveTabMetadata(tabId, title, url)
        }
    }

    fun onPageFinished(tabId: String, instance: Int, url: String, title: String) {
        if (!isActiveBrowser(tabId, instance)) return
        val cleanTitle = title.ifBlank { url }
        _uiState.update { state ->
            state.copy(
                currentUrl = url,
                urlInput = url,
                pageTitle = cleanTitle,
                isPageLoading = false,
                pageProgress = 100,
                isCurrentPageBookmarked = state.browsingMode == BrowsingMode.OPEN &&
                    openSession.bookmarks.any { bookmark -> bookmark.url == url },
                statusMessage = if (state.browsingMode == BrowsingMode.PRIVATE) {
                    "隱密瀏覽中；譯文僅暫存於目前分頁，不寫入持久化翻譯快取"
                } else {
                    "網頁已載入；正在檢查翻譯快取"
                },
            )
        }
        if (tabId.isNotBlank()) {
            updateActiveTabMetadata(tabId, cleanTitle, url)
        }
        if (translateWhenLoaded) {
            clearTranslateIntent()
            startTranslation()
            return
        }
        viewModelScope.launch { pageGateway.applyDisplayMode(_uiState.value.displayMode) }
        scheduleCacheRestore(pageEpoch)
    }

    fun onTitleChanged(tabId: String, instance: Int, title: String) {
        if (!isActiveBrowser(tabId, instance) || title.isBlank()) return
        val state = _uiState.value
        _uiState.update { it.copy(pageTitle = title) }
        if (state.currentUrl.isNotBlank()) {
            updateActiveTabMetadata(tabId, title, state.currentUrl)
        }
    }

    fun onUrlChanged(tabId: String, instance: Int, url: String, isReload: Boolean) {
        if (!isActiveBrowser(tabId, instance) || url.isBlank()) return
        val state = _uiState.value
        if (state.currentUrl == url) return
        cancelPageWork()
        // An in-page navigation must not start a translation requested for the previous page.
        if (!isReload) clearTranslateIntent()
        _uiState.update {
            it.copy(
                currentUrl = url,
                urlInput = url,
                translationEnabled = false,
                isTranslating = false,
                completedInRun = 0,
                totalInRun = 0,
                statusMessage = if (isReload) "網頁已重新載入" else "網頁內容已切換",
                failure = null,
                isCurrentPageBookmarked = it.browsingMode == BrowsingMode.OPEN &&
                    openSession.bookmarks.any { bookmark -> bookmark.url == url },
            )
        }
        updateActiveTabMetadata(tabId, state.pageTitle, url)
        viewModelScope.launch {
            pageGateway.clearTranslations()
            pageGateway.applyDisplayMode(_uiState.value.displayMode)
        }
        scheduleCacheRestore(pageEpoch)
    }

    fun onNavigationStateChanged(
        tabId: String,
        instance: Int,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) {
        if (!isActiveBrowser(tabId, instance)) return
        _uiState.update {
            it.copy(canGoBack = canGoBack, canGoForward = canGoForward)
        }
    }

    fun onWebViewReleased(tabId: String, instance: Int) {
        discardedBrowserTabs.remove(tabId)
        if (!isActiveBrowser(tabId, instance)) return
        cancelPageWork()
        _uiState.update { it.copy(isTranslating = false) }
    }

    fun onWebViewStateRestored(tabId: String, instance: Int, url: String) {
        if (!isActiveBrowser(tabId, instance)) return
        _uiState.update {
            it.copy(
                currentUrl = url,
                urlInput = url,
                isPageLoading = false,
                pageProgress = 100,
                statusMessage = if (it.browsingMode == BrowsingMode.PRIVATE) {
                    "隱密頁面已在記憶體中還原"
                } else {
                    "頁面已還原；正在檢查翻譯快取"
                },
                failure = null,
            )
        }
        _uiState.value.navigationRequest
            ?.takeIf { request -> request.tabId == tabId && request.url == url }
            ?.let { request -> onNavigationRequestConsumed(request.id) }
        if (translateWhenLoaded) {
            clearTranslateIntent()
            startTranslation()
            return
        }
        scheduleCacheRestore(pageEpoch)
    }

    private fun scheduleCacheRestore(epoch: Long) {
        if (_uiState.value.isClearingCache ||
            _uiState.value.browsingMode == BrowsingMode.PRIVATE
        ) {
            return
        }
        pageReadyWork?.cancel()
        pageReadyWork = viewModelScope.launch {
            delay(300)
            if (epoch != pageEpoch) return@launch
            workCoordinator.submit(WorkRequest(epoch, WorkMode.RESTORE_CACHE))
            // Reader sites commonly append the chapter DOM after onPageFinished.
            delay(900)
            if (epoch == pageEpoch) {
                workCoordinator.submit(WorkRequest(epoch, WorkMode.RESTORE_CACHE))
            }
        }
    }

    fun onPageProgress(tabId: String, instance: Int, progress: Int) {
        if (!isActiveBrowser(tabId, instance)) return
        _uiState.update { state ->
            state.copy(
                pageProgress = progress.coerceIn(0, 100),
                isPageLoading = progress < 100 && state.currentUrl.isNotBlank(),
            )
        }
    }

    fun onTranslateClicked() {
        val state = _uiState.value
        if (state.isClearingCache) return
        if (state.translationEnabled || state.isTranslating) {
            onCancelTranslation()
            return
        }
        if (state.currentUrl.isBlank()) {
            showNotice(IllegalStateException("請先開啟要翻譯的網頁"))
            return
        }
        translateTappedAtMillis = SystemClock.elapsedRealtime()
        if (state.isPageLoading) {
            // Honoured by onPageFinished; the page-start event must not swallow the tap.
            translateWhenLoaded = true
            _uiState.update {
                it.copy(
                    translationEnabled = true,
                    isTranslating = true,
                    statusMessage = "等待網頁載入完成…",
                    failure = null,
                )
            }
            return
        }
        startTranslation()
    }

    private fun startTranslation() {
        val mode = _uiState.value.displayMode
        _uiState.update {
            it.copy(
                translationEnabled = true,
                isTranslating = true,
                displayMode = mode,
                statusMessage = "正在擷取畫面內文字…",
                failure = null,
            )
        }
        viewModelScope.launch { pageGateway.applyDisplayMode(mode) }
        pageReadyWork?.cancel()
        workCoordinator.cancelActiveIf { request ->
            request.pageEpoch == pageEpoch && request.mode == WorkMode.RESTORE_CACHE
        }
        workCoordinator.submit(WorkRequest(pageEpoch, WorkMode.TRANSLATE_VIEWPORT))
    }

    private fun clearTranslateIntent() {
        translateWhenLoaded = false
        translateTappedAtMillis = null
    }

    fun onFailureDismissed() {
        _uiState.update { it.copy(failure = null) }
    }

    fun onRetryTranslation() {
        _uiState.update { it.copy(failure = null) }
        val state = _uiState.value
        if (pageFailedSegments.isNotEmpty()) {
            pageFailedSegments = emptyList()
            translationEngine.retryFailedSegments()
            viewModelScope.launch { pageGateway.clearFailedMarks() }
            if (state.translationEnabled) {
                // The coordinator coalesces this with an active look-ahead chain.
                workCoordinator.submit(WorkRequest(pageEpoch, WorkMode.TRANSLATE_VIEWPORT))
                return
            }
        }
        if (!state.translationEnabled && !state.isTranslating) onTranslateClicked()
    }

    /** A tap on an in-page failed-paragraph mark; works even after the card was dismissed. */
    fun onFailedSegmentRetryRequested(tabId: String, instance: Int) {
        // Without failures on this page a tap (or a page-forged one) must not start translating.
        if (failedSegmentRetryAllowed(
                isActiveBrowser = isActiveBrowser(tabId, instance),
                isClearingCache = _uiState.value.isClearingCache,
                hasPageFailures = pageFailedSegments.isNotEmpty(),
            )
        ) {
            onRetryTranslation()
        }
    }

    fun onPageNoticeShown(id: Long) {
        _uiState.update { if (it.pageNotice?.id == id) it.copy(pageNotice = null) else it }
    }

    fun onCancelTranslation() {
        val state = _uiState.value
        if (!state.isTranslating && !state.translationEnabled) return

        cancelPageWork()
        clearTranslateIntent()
        viewModelScope.launch { pageGateway.clearFailedMarks() }
        _uiState.update {
            it.copy(
                translationEnabled = false,
                isTranslating = false,
                completedInRun = 0,
                totalInRun = 0,
                statusMessage = "已取消翻譯",
                failure = null,
            )
        }
    }

    fun onWebViewScrollIdle(tabId: String, instance: Int) {
        if (!isActiveBrowser(tabId, instance) ||
            _uiState.value.isClearingCache
        ) {
            return
        }
        if (retryPending) return
        val epoch = pageEpoch
        val mode = when {
            _uiState.value.translationEnabled -> WorkMode.TRANSLATE_VIEWPORT
            _uiState.value.browsingMode == BrowsingMode.PRIVATE -> return
            else -> WorkMode.RESTORE_CACHE
        }
        // Queue one trailing viewport refresh instead of cancelling an in-flight WebView
        // JavaScript scan, which Chromium continues running after coroutine cancellation.
        workCoordinator.submit(WorkRequest(epoch, mode))
    }

    fun onWebError(tabId: String, instance: Int, message: String) {
        if (!isActiveBrowser(tabId, instance)) return
        if (translateWhenLoaded) {
            // The page will not finish loading, so stop waiting for it.
            clearTranslateIntent()
            _uiState.update {
                it.copy(isPageLoading = false, translationEnabled = false, isTranslating = false)
            }
        } else {
            _uiState.update { it.copy(isPageLoading = false) }
        }
        showNotice(message)
    }

    fun onRendererGone(tabId: String, instance: Int) {
        if (!isActiveBrowser(tabId, instance)) return
        cancelPageWork()
        clearTranslateIntent()
        val state = _uiState.value
        val reloadRequest = state.currentUrl.takeIf(String::isNotBlank)?.let { url ->
            BrowserNavigationRequest(++navigationSequence, tabId, url)
        }
        _uiState.update {
            it.copy(
                browserInstance = it.browserInstance + 1,
                isPageLoading = false,
                isTranslating = false,
                translationEnabled = false,
                navigationRequest = reloadRequest,
                statusMessage = "瀏覽器已重新建立",
            )
        }
        showNotice("網頁處理程序已中止，正在重新載入頁面")
    }

    fun reportInputError(error: Throwable) = showNotice(error)

    private suspend fun process(request: WorkRequest) {
        // A request queued before the failure must not bypass the backoff.
        if (request.mode == WorkMode.TRANSLATE_VIEWPORT && retryPending) return
        val state = _uiState.value
        if (request.pageEpoch != pageEpoch ||
            !settingsLoaded ||
            state.isClearingCache ||
            (request.mode == WorkMode.RESTORE_CACHE && state.browsingMode == BrowsingMode.PRIVATE)
        ) {
            return
        }
        val snapshot = pageGateway.snapshot()
        if (request.pageEpoch != pageEpoch) return
        if (snapshot == null || snapshot.paragraphs.isEmpty()) {
            if (request.mode == WorkMode.TRANSLATE_VIEWPORT) {
                retryTracker.reset()
                _uiState.update { it.copy(isTranslating = false, retryNotice = null) }
                showNotice("目前頁面找不到可翻譯的文字段落")
            }
            return
        }

        val settings = currentSettings
        val options = translationOptionsFor(
            settings = settings,
            cacheMode = if (state.browsingMode == BrowsingMode.PRIVATE) {
                TranslationCacheMode.EPHEMERAL
            } else {
                TranslationCacheMode.PERSISTENT
            },
        )
        var retryScheduled = false
        var chainedAhead = false
        try {
            when (request.mode) {
                WorkMode.RESTORE_CACHE -> {
                    val result = translationEngine.restoreCached(
                        snapshot = snapshot,
                        baseUrl = settings.requestBaseUrl,
                        apiToken = settings.requestApiToken,
                        options = options,
                    ) { translations ->
                        renderForCurrentPage(request, snapshot, translations)
                    }
                    if (request.pageEpoch == pageEpoch && result.restoredCount > 0) {
                        _uiState.update {
                            it.copy(
                                statusMessage = "已從本機快取套用 ${result.restoredCount} 段譯文",
                            )
                        }
                    } else if (request.pageEpoch == pageEpoch && result.deferredRenderCount > 0) {
                        _uiState.update {
                            it.copy(
                                statusMessage = "網頁內容仍在更新，${result.deferredRenderCount} 段快取譯文將在下次穩定後套用",
                            )
                        }
                    } else if (request.pageEpoch == pageEpoch && !_uiState.value.translationEnabled) {
                        _uiState.update { it.copy(statusMessage = "網頁已就緒，按文/A 開始翻譯") }
                    }
                }

                WorkMode.TRANSLATE_VIEWPORT -> {
                    if (!_uiState.value.translationEnabled) return
                    _uiState.update {
                        it.copy(
                            isTranslating = true,
                            completedInRun = 0,
                            totalInRun = 0,
                            // Keep a partial-failure card (unless dismissed) across chained runs.
                            failure = it.failure?.takeIf { pageFailedSegments.isNotEmpty() },
                            retryNotice = null,
                        )
                    }
                    val result = translationEngine.translateViewport(
                        snapshot = snapshot,
                        baseUrl = settings.requestBaseUrl,
                        apiToken = settings.requestApiToken,
                        options = options,
                        render = { translations ->
                            renderForCurrentPage(request, snapshot, translations)
                        },
                        onProgress = { completed, total ->
                            _uiState.update {
                                it.copy(
                                    completedInRun = completed,
                                    totalInRun = total,
                                    statusMessage = if (total == 0) {
                                        "畫面內譯文已有快取"
                                    } else {
                                        "翻譯中：$completed / $total 段"
                                    },
                                )
                            }
                        },
                    )
                    if (request.pageEpoch == pageEpoch && result.failedSegments.isNotEmpty()) {
                        pageFailedSegments = pageFailedSegments + result.failedSegments
                        _uiState.update {
                            it.copy(failure = partialTranslationFailure(pageFailedSegments))
                        }
                        // The marks outlive a dismissed card, so the user can still retry.
                        pageGateway.markFailedParagraphs(
                            snapshot,
                            result.failedSegments.flatMap { it.paragraphIds },
                        )
                    }
                    val continueAhead = request.pageEpoch == pageEpoch &&
                        result.remainingAheadCount > 0 &&
                        result.translatedCount > 0 &&
                        result.deferredRenderCount == 0 &&
                        result.cacheWarning == null &&
                        _uiState.value.translationEnabled
                    if (continueAhead) {
                        // Each chained run takes a fresh snapshot, so a scroll in the meantime
                        // re-prioritises the new viewport; cancelPageWork() ends the chain.
                        chainedAhead = true
                        retryTracker.reset()
                        _uiState.update {
                            it.copy(
                                isTranslating = true,
                                retryNotice = null,
                                statusMessage = "正在預先翻譯後續內容…",
                            )
                        }
                        val pause = chainPauseMillisFor(settings.translationProvider)
                        if (pause == 0L) {
                            workCoordinator.submit(WorkRequest(request.pageEpoch, WorkMode.TRANSLATE_VIEWPORT))
                        } else {
                            chainJob?.cancel()
                            chainJob = viewModelScope.launch {
                                delay(pause)
                                if (request.pageEpoch == pageEpoch && _uiState.value.translationEnabled) {
                                    workCoordinator.submit(
                                        WorkRequest(pageEpoch, WorkMode.TRANSLATE_VIEWPORT),
                                    )
                                }
                            }
                        }
                    } else if (request.pageEpoch == pageEpoch) {
                        retryTracker.reset()
                        _uiState.update {
                            it.copy(
                                isTranslating = false,
                                retryNotice = null,
                                statusMessage = when {
                                    result.deferredRenderCount > 0 ->
                                        "網頁內容已更新；${result.deferredRenderCount} 段譯文已存入本機快取，正在重新套用"
                                    result.translatedCount > 0 ->
                                        "已新增 ${result.translatedCount} 段譯文；捲動時會預先翻譯後續" +
                                            (result.cacheWarning?.let { "；$it" }.orEmpty())
                                    result.cacheWarning != null ->
                                        "頁面譯文暫未套用；${result.cacheWarning}，請重新按文/A"
                                    result.restoredCount > 0 ->
                                        "目前區域已使用本機快取"
                                    else -> "目前區域沒有待翻譯段落"
                                },
                            )
                        }
                        if (result.deferredRenderCount > 0) {
                            scheduleCacheRestore(pageEpoch)
                        }
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (request.pageEpoch == pageEpoch && error is TranslationApiException &&
                error.apiErrorCode == "local_model_missing" && request.mode == WorkMode.TRANSLATE_VIEWPORT
            ) {
                _uiState.update { it.copy(translationSettingsRequestId = it.translationSettingsRequestId + 1) }
            }
            if (request.pageEpoch == pageEpoch && request.mode == WorkMode.RESTORE_CACHE) {
                showNotice(error)
            } else if (request.pageEpoch == pageEpoch) {
                Log.e(LOG_TAG, "翻譯劉覽器操作失敗", error)
                val failure = classifyTranslationFailure(error, settings.translationProvider)
                val delayMillis = retryTracker.nextDelayMillis(failure)
                if (delayMillis != null) {
                    retryScheduled = true
                    scheduleRetry(request, failure, delayMillis)
                } else {
                    retryTracker.reset()
                    _uiState.update {
                        it.copy(
                            failure = failure,
                            retryNotice = null,
                            isTranslating = false,
                            translationEnabled = false,
                        )
                    }
                }
            }
        } finally {
            translationEngine.takeLocalNotice()?.let(::showNotice)
            if (!retryScheduled &&
                !chainedAhead &&
                request.pageEpoch == pageEpoch &&
                request.mode == WorkMode.TRANSLATE_VIEWPORT
            ) {
                _uiState.update { it.copy(isTranslating = false) }
            }
        }
    }

    private fun scheduleRetry(request: WorkRequest, failure: TranslationFailure, delayMillis: Long) {
        _uiState.update {
            it.copy(
                retryNotice = RetryNotice(
                    title = failure.title,
                    delaySeconds = ((delayMillis + 999) / 1000).toInt(),
                    attempt = retryTracker.attempt,
                ),
                isTranslating = true,
            )
        }
        retryJob?.cancel()
        retryPending = true
        retryJob = viewModelScope.launch {
            delay(delayMillis)
            retryPending = false
            if (request.pageEpoch == pageEpoch && _uiState.value.translationEnabled) {
                workCoordinator.submit(request)
            }
        }
    }

    private suspend fun renderForCurrentPage(
        request: WorkRequest,
        snapshot: tw.luitl.noveltranslator.translation.PageSnapshot,
        translations: List<tw.luitl.noveltranslator.translation.RenderedTranslation>,
    ): Boolean {
        if (request.pageEpoch != pageEpoch) return false
        if (!pageGateway.render(snapshot, translations)) return false
        return pageGateway.applyDisplayMode(_uiState.value.displayMode)
    }

    private fun updateActiveTabMetadata(tabId: String, title: String, url: String) {
        if (_uiState.value.browsingMode == BrowsingMode.PRIVATE) {
            val session = privateSessionController.updateTab(tabId, title, url)
            _uiState.update { state ->
                if (state.browsingMode == BrowsingMode.PRIVATE) {
                    state.copy(tabs = session.tabs.map { it.toUi() })
                } else {
                    state
                }
            }
        } else {
            launchBrowserMutation { browserRepository.updateTab(tabId, title, url) }
        }
    }

    private fun applyPrivateSession(session: PrivateBrowserSession) {
        if (_uiState.value.browsingMode != BrowsingMode.PRIVATE) return
        val active = session.activeTab ?: return
        if (_uiState.value.activeTabId == active.id) {
            _uiState.update { it.copy(tabs = session.tabs.map { tab -> tab.toUi() }) }
        } else {
            activateSession(
                mode = BrowsingMode.PRIVATE,
                tabs = session.tabs,
                active = active,
                bookmarks = emptyList(),
            )
        }
    }

    private fun showPrivateSession(session: PrivateBrowserSession) {
        val active = session.activeTab ?: return
        activateSession(
            mode = BrowsingMode.PRIVATE,
            tabs = session.tabs,
            active = active,
            bookmarks = emptyList(),
        )
    }

    private fun showOpenSession() {
        val active = openSession.activeTab ?: return
        activateSession(
            mode = BrowsingMode.OPEN,
            tabs = openSession.tabs,
            active = active,
            bookmarks = openSession.bookmarks,
        )
    }

    private fun activateSession(
        mode: BrowsingMode,
        tabs: List<BrowserTab>,
        active: BrowserTab,
        bookmarks: List<Bookmark>,
    ) {
        cancelPageWork()
        clearTranslateIntent()
        val navigation = active.url.takeIf(String::isNotBlank)?.let { url ->
            BrowserNavigationRequest(
                id = ++navigationSequence,
                tabId = active.id,
                url = url,
            )
        }
        _uiState.update { state ->
            state.copy(
                browsingMode = mode,
                webViewProfileName = if (mode == BrowsingMode.PRIVATE) {
                    privateProfileName
                } else {
                    null
                },
                tabs = tabs.map { it.toUi() },
                activeTabId = active.id,
                bookmarks = if (mode == BrowsingMode.OPEN) {
                    bookmarks.map { it.toUi() }
                } else {
                    emptyList()
                },
                currentUrl = active.url,
                urlInput = active.url,
                pageTitle = active.title.ifBlank { DEFAULT_TAB_TITLE },
                isCurrentPageBookmarked = mode == BrowsingMode.OPEN &&
                    bookmarks.any { bookmark -> bookmark.url == active.url },
                navigationRequest = navigation,
                canGoBack = false,
                canGoForward = false,
                isPageLoading = false,
                translationEnabled = false,
                isTranslating = false,
                completedInRun = 0,
                totalInRun = 0,
                browserInstance = state.browserInstance + 1,
                statusMessage = if (mode == BrowsingMode.PRIVATE) {
                    "隱密瀏覽：分頁、Cookie 與網站儲存空間和開放瀏覽分離"
                } else if (active.url.isBlank()) {
                    "輸入網址或搜尋文字"
                } else {
                    "已切換至開放瀏覽"
                },
                failure = null,
            )
        }
    }

    private fun applyBrowserSession(session: BrowserSession) {
        val previousActiveId = openSession.activeTabId
        val initialSession = !browserSessionLoaded
        browserSessionLoaded = true
        val activeChanged = shouldActivateBrowserSession(
            initialSession = initialSession,
            previousActiveId = previousActiveId,
            activeTabId = session.activeTabId,
        )
        openSession = session
        runCatching { webViewStateStore.retain(session.tabs.mapTo(mutableSetOf()) { it.id }) }
            .onFailure { error -> Log.w(LOG_TAG, "過期瀏覽紀錄清理失敗", error) }
        if (_uiState.value.browsingMode == BrowsingMode.PRIVATE) return
        val active = session.activeTab

        if (activeChanged) {
            cancelPageWork()
            clearTranslateIntent()
        }

        val navigation = if (activeChanged && !active?.url.isNullOrBlank()) {
            BrowserNavigationRequest(
                id = ++navigationSequence,
                tabId = session.activeTabId,
                url = checkNotNull(active).url,
            )
        } else {
            null
        }
        _uiState.update { state ->
            state.copy(
                tabs = session.tabs.map { it.toUi() },
                activeTabId = session.activeTabId,
                bookmarks = session.bookmarks.map { it.toUi() },
                currentUrl = if (activeChanged) active?.url.orEmpty() else state.currentUrl,
                urlInput = if (activeChanged) active?.url.orEmpty() else state.urlInput,
                pageTitle = if (activeChanged) active?.title.orEmpty().ifBlank { DEFAULT_TAB_TITLE }
                else state.pageTitle,
                isCurrentPageBookmarked = session.bookmarks.any { bookmark ->
                    bookmark.url == (if (activeChanged) active?.url.orEmpty() else state.currentUrl)
                },
                navigationRequest = navigation ?: if (activeChanged) null else state.navigationRequest,
                canGoBack = if (activeChanged) false else state.canGoBack,
                canGoForward = if (activeChanged) false else state.canGoForward,
                isPageLoading = if (activeChanged) false else state.isPageLoading,
                translationEnabled = if (activeChanged) false else state.translationEnabled,
                browserInstance = if (activeChanged && previousActiveId.isNotBlank()) {
                    state.browserInstance + 1
                } else {
                    state.browserInstance
                },
                statusMessage = if (activeChanged && active?.url.isNullOrBlank()) {
                    "輸入網址或搜尋文字"
                } else {
                    state.statusMessage
                },
                failure = if (activeChanged) null else state.failure,
            )
        }
    }

    private fun requestNavigation(tabId: String, url: String) {
        if (tabId.isBlank()) {
            showNotice(IllegalStateException("瀏覽器分頁尚未就緒"))
            return
        }
        _uiState.update {
            it.copy(
                urlInput = url,
                navigationRequest = BrowserNavigationRequest(++navigationSequence, tabId, url),
                failure = null,
            )
        }
    }

    private fun isActiveTab(tabId: String): Boolean =
        tabId.isNotBlank() && tabId == _uiState.value.activeTabId

    private fun isActiveBrowser(tabId: String, instance: Int): Boolean =
        isActiveTab(tabId) && instance == _uiState.value.browserInstance

    private fun cancelPageWork() {
        pageEpoch += 1
        // Failed segments are only skipped for the page visit that showed their failure card.
        pageFailedSegments = emptyList()
        translationEngine.retryFailedSegments()
        workCoordinator.cancelActiveAndClear()
        pageReadyWork?.cancel()
        retryJob?.cancel()
        retryJob = null
        chainJob?.cancel()
        chainJob = null
        retryPending = false
        retryTracker.reset()
        _uiState.update { it.copy(retryNotice = null, isTranslating = false) }
    }

    private fun launchBrowserMutation(block: suspend () -> BrowserSession) {
        viewModelScope.launch {
            runCatching { block() }.onFailure(::showNotice)
        }
    }

    private fun showNotice(text: String) {
        _uiState.update { it.copy(pageNotice = PageNotice(++pageNoticeSequence, text)) }
    }

    private fun showNotice(error: Throwable) {
        Log.e(LOG_TAG, "翻譯劉覽器操作失敗", error)
        showNotice(userFacingErrorMessage(error))
    }

    private fun BrowserTab.toUi() = BrowserTabUi(id, title, url)

    private fun Bookmark.toUi() = BookmarkUi(id, title, url)

    companion object {
        private const val LOG_TAG = "YuchengTranslate"
        private const val MAX_RETAINED_BROWSER_STATES = 8
        private const val MAX_DISCARDED_BROWSER_MARKERS = 16

        fun factory(application: NovelTranslatorApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = NovelViewModel(
                    settingsRepository = application.settingsRepository,
                    browserRepository = application.browserRepository,
                    translationEngine = application.translationEngine,
                    webViewStateStore = application.webViewStateStore,
                ) as T
            }
    }
}

internal fun userFacingErrorMessage(error: Throwable): String =
    error.message
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?: "操作失敗（${error::class.simpleName ?: "未知錯誤"}）"

internal fun shouldActivateBrowserSession(
    initialSession: Boolean,
    previousActiveId: String,
    activeTabId: String,
): Boolean = initialSession || previousActiveId != activeTabId

private fun TranslationDisplayPreference.toDisplayMode(): TranslationDisplayMode =
    TranslationDisplayMode.valueOf(name)

private fun TranslationDisplayMode.toPreference(): TranslationDisplayPreference =
    TranslationDisplayPreference.valueOf(name)
