package tw.luitl.noveltranslator.ui

import android.os.Bundle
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
import tw.luitl.noveltranslator.browser.BrowserRepository
import tw.luitl.noveltranslator.browser.BrowserSession
import tw.luitl.noveltranslator.browser.BrowserTab
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.settings.DEFAULT_SERVER_BASE_URL
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.settings.TranslationDisplayPreference
import tw.luitl.noveltranslator.settings.apiCredential
import tw.luitl.noveltranslator.translation.TranslationEngine
import tw.luitl.noveltranslator.translation.TranslationOptions
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.web.WebPageGateway
import tw.luitl.noveltranslator.web.browserInputToUrl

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

data class NovelUiState(
    val urlInput: String = "",
    val currentUrl: String = "",
    val pageTitle: String = "新分頁",
    val serverBaseUrl: String = DEFAULT_SERVER_BASE_URL,
    val apiToken: String = "",
    val translationProvider: TranslationProvider = AppSettings().translationProvider,
    val geminiApiKey: String = "",
    val openAiApiKey: String = "",
    val grokApiKey: String = "",
    val modelName: String = AppSettings().translationModel,
    val sourceLanguage: String = AppSettings().sourceLanguage,
    val targetLanguage: String = AppSettings().targetLanguage,
    val availableModels: List<String> = TranslationProvider.LOCAL_SERVER.builtInModels,
    val isModelListLoading: Boolean = false,
    val translationSettingsError: String? = null,
    val isTranslationSettingsSaving: Boolean = false,
    val translationSettingsSaveId: Long = 0,
    val displayMode: TranslationDisplayMode = TranslationDisplayMode.BILINGUAL,
    val tabs: List<BrowserTabUi> = emptyList(),
    val activeTabId: String = "",
    val bookmarks: List<BookmarkUi> = emptyList(),
    val isCurrentPageBookmarked: Boolean = false,
    val navigationRequest: BrowserNavigationRequest? = null,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val settingsExpanded: Boolean = false,
    val isPageLoading: Boolean = false,
    val pageProgress: Int = 0,
    val translationEnabled: Boolean = false,
    val isTranslating: Boolean = false,
    val completedInRun: Int = 0,
    val totalInRun: Int = 0,
    val statusMessage: String = "輸入網址或搜尋文字",
    val errorMessage: String? = null,
    val browserInstance: Int = 0,
    val showClearCacheConfirmation: Boolean = false,
    val isClearingCache: Boolean = false,
)

fun NovelUiState.apiKeyFor(provider: TranslationProvider = translationProvider): String =
    when (provider) {
        TranslationProvider.LOCAL_SERVER -> apiToken
        TranslationProvider.GEMINI -> geminiApiKey
        TranslationProvider.OPENAI -> openAiApiKey
        TranslationProvider.GROK -> grokApiKey
    }

class NovelViewModel(
    private val settingsRepository: SettingsRepository,
    private val browserRepository: BrowserRepository,
    private val translationEngine: TranslationEngine,
) : ViewModel() {
    val pageGateway = WebPageGateway()

    private val _uiState = MutableStateFlow(NovelUiState())
    val uiState: StateFlow<NovelUiState> = _uiState.asStateFlow()

    private val workCoordinator = WorkCoordinator(viewModelScope, ::process)
    private var scrollDebounce: Job? = null
    private var pageReadyWork: Job? = null
    private var modelCatalogJob: Job? = null
    private var apiKeyModelRefreshJob: Job? = null
    private var pageEpoch: Long = 0
    private var navigationSequence: Long = 0
    private var currentSettings = AppSettings()
    private var currentSession = BrowserSession()
    private var settingsLoaded = false
    private val browserViewStates = linkedMapOf<String, Bundle>()
    private val discardedBrowserTabs = mutableSetOf<String>()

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
                        translationProvider = settings.translationProvider,
                        geminiApiKey = settings.geminiApiKey,
                        openAiApiKey = settings.openAiApiKey,
                        grokApiKey = settings.grokApiKey,
                        modelName = settings.translationModel,
                        sourceLanguage = settings.sourceLanguage,
                        targetLanguage = settings.targetLanguage,
                        availableModels = (
                            settings.translationProvider.builtInModels + settings.translationModel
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
        _uiState.update { it.copy(urlInput = value, errorMessage = null) }
    }

    fun onNavigateInput() {
        val state = _uiState.value
        runCatching { browserInputToUrl(state.urlInput) }
            .onSuccess { url -> requestNavigation(state.activeTabId, url) }
            .onFailure(::showError)
    }

    fun onNavigationRequestConsumed(id: Long) {
        _uiState.update { state ->
            if (state.navigationRequest?.id == id) state.copy(navigationRequest = null) else state
        }
    }

    fun onServerBaseUrlChanged(value: String) {
        _uiState.update {
            it.copy(
                serverBaseUrl = value,
                errorMessage = null,
                translationSettingsError = null,
            )
        }
    }

    fun onApiTokenChanged(value: String) {
        _uiState.update {
            it.copy(apiToken = value, errorMessage = null, translationSettingsError = null)
        }
    }

    fun onDirectApiKeyChanged(value: String) {
        _uiState.update { state ->
            when (state.translationProvider) {
                TranslationProvider.LOCAL_SERVER -> state
                TranslationProvider.GEMINI -> state.copy(geminiApiKey = value)
                TranslationProvider.OPENAI -> state.copy(openAiApiKey = value)
                TranslationProvider.GROK -> state.copy(grokApiKey = value)
            }.copy(errorMessage = null, translationSettingsError = null)
        }
        apiKeyModelRefreshJob?.cancel()
        val provider = _uiState.value.translationProvider
        if (provider.usesDirectApi && value.trim().length >= 10) {
            apiKeyModelRefreshJob = viewModelScope.launch {
                delay(700)
                loadModelCatalog(provider)
            }
        }
    }

    fun onTranslationProviderChanged(provider: TranslationProvider) {
        apiKeyModelRefreshJob?.cancel()
        _uiState.update { state ->
            val model = if (state.translationProvider == provider) {
                state.modelName
            } else {
                provider.defaultModel
            }
            state.copy(
                translationProvider = provider,
                modelName = model,
                availableModels = (provider.builtInModels + model).distinct(),
                isModelListLoading = false,
                errorMessage = null,
                translationSettingsError = null,
            )
        }
        loadModelCatalog(provider)
    }

    fun onModelNameChanged(value: String) {
        _uiState.update {
            it.copy(
                modelName = value,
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
                errorMessage = null,
            )
        }
        viewModelScope.launch { pageGateway.applyDisplayMode(mode) }
    }

    fun onTranslationSettingsOpened() {
        loadModelCatalog(_uiState.value.translationProvider)
    }

    private fun loadModelCatalog(provider: TranslationProvider) {
        modelCatalogJob?.cancel()
        val snapshot = _uiState.value
        if (snapshot.translationProvider != provider) return
        val apiKey = snapshot.apiKeyFor(provider)
        val shouldLoad = provider == TranslationProvider.LOCAL_SERVER || apiKey.isNotBlank()
        _uiState.update { state ->
            if (state.translationProvider != provider) {
                state
            } else {
                state.copy(
                    availableModels = (
                        provider.builtInModels + state.modelName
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
                    baseUrl = snapshot.serverBaseUrl,
                    apiKey = apiKey,
                )
            }.onSuccess { catalog ->
                _uiState.update { state ->
                    if (state.translationProvider != provider) {
                        state
                    } else {
                        state.copy(
                            availableModels = (
                                provider.builtInModels +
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
                            error.message ?: "讀取模型清單失敗",
                        )
                    }
                }
            }
        }
    }

    fun onTranslationSettingsDismissed() {
        apiKeyModelRefreshJob?.cancel()
        modelCatalogJob?.cancel()
        val settings = currentSettings
        val mode = settings.displayMode.toDisplayMode()
        _uiState.update {
            it.copy(
                serverBaseUrl = settings.serverBaseUrl,
                apiToken = settings.apiToken,
                translationProvider = settings.translationProvider,
                geminiApiKey = settings.geminiApiKey,
                openAiApiKey = settings.openAiApiKey,
                grokApiKey = settings.grokApiKey,
                modelName = settings.translationModel,
                availableModels = (
                    settings.translationProvider.builtInModels + settings.translationModel
                    ).distinct(),
                sourceLanguage = settings.sourceLanguage,
                targetLanguage = settings.targetLanguage,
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
        apiKeyModelRefreshJob?.cancel()
        modelCatalogJob?.cancel()
        val draft = _uiState.value
        val previousSettings = currentSettings
        _uiState.update {
            it.copy(isTranslationSettingsSaving = true, translationSettingsError = null)
        }
        viewModelScope.launch {
            runCatching {
                settingsRepository.save(
                    AppSettings(
                        serverBaseUrl = draft.serverBaseUrl,
                        apiToken = draft.apiToken,
                        translationProvider = draft.translationProvider,
                        geminiApiKey = draft.geminiApiKey,
                        openAiApiKey = draft.openAiApiKey,
                        grokApiKey = draft.grokApiKey,
                        translationModel = draft.modelName,
                        sourceLanguage = draft.sourceLanguage,
                        targetLanguage = draft.targetLanguage,
                        displayMode = draft.displayMode.toPreference(),
                    ),
                )
            }.onSuccess { saved ->
                val translationIdentityChanged =
                    previousSettings.translationProvider != saved.translationProvider ||
                        previousSettings.serverBaseUrl != saved.serverBaseUrl ||
                        previousSettings.translationModel != saved.translationModel ||
                        previousSettings.sourceLanguage != saved.sourceLanguage ||
                        previousSettings.targetLanguage != saved.targetLanguage
                currentSettings = saved
                if (translationIdentityChanged) cancelPageWork()
                _uiState.update {
                    it.copy(
                        serverBaseUrl = saved.serverBaseUrl,
                        apiToken = saved.apiToken,
                        translationProvider = saved.translationProvider,
                        geminiApiKey = saved.geminiApiKey,
                        openAiApiKey = saved.openAiApiKey,
                        grokApiKey = saved.grokApiKey,
                        modelName = saved.translationModel,
                        availableModels = (
                            saved.translationProvider.builtInModels + saved.translationModel
                            ).distinct(),
                        sourceLanguage = saved.sourceLanguage,
                        targetLanguage = saved.targetLanguage,
                        displayMode = saved.displayMode.toDisplayMode(),
                        isModelListLoading = false,
                        settingsExpanded = false,
                        statusMessage = "翻譯設定已儲存",
                        errorMessage = null,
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
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        translationSettingsError = error.message ?: "設定儲存失敗",
                        isTranslationSettingsSaving = false,
                    )
                }
                showError(error)
            }
        }
    }

    fun onNewTab() {
        launchBrowserMutation { browserRepository.createTab() }
    }

    fun onTabSelected(tabId: String) {
        if (tabId == _uiState.value.activeTabId) return
        launchBrowserMutation { browserRepository.switchTab(tabId) }
    }

    fun onTabClosed(tabId: String) {
        discardBrowserState(tabId)
        launchBrowserMutation { browserRepository.closeTab(tabId) }
    }

    fun restoreBrowserState(tabId: String): Bundle? =
        if (tabId in discardedBrowserTabs) null
        else browserViewStates[tabId]?.let { state -> Bundle(state) }

    fun saveBrowserState(tabId: String, state: Bundle) {
        if (tabId in discardedBrowserTabs) return
        browserViewStates.remove(tabId)
        browserViewStates[tabId] = Bundle(state)
        while (browserViewStates.size > MAX_RETAINED_BROWSER_STATES) {
            browserViewStates.remove(browserViewStates.keys.first())
        }
    }

    fun discardBrowserState(tabId: String) {
        discardedBrowserTabs += tabId
        browserViewStates.remove(tabId)
    }

    fun onBookmarkToggle() {
        val state = _uiState.value
        if (state.currentUrl.isBlank()) return
        launchBrowserMutation {
            browserRepository.toggleBookmark(state.pageTitle, state.currentUrl)
        }
    }

    fun onBookmarkSelected(bookmarkId: String) {
        val bookmark = currentSession.bookmarks.firstOrNull { it.id == bookmarkId } ?: return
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
                            errorMessage = null,
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update { it.copy(isClearingCache = false) }
                    showError(error)
                }
        }
    }

    fun onPageStarted(tabId: String, instance: Int, url: String) {
        if (!isActiveBrowser(tabId, instance)) return
        cancelPageWork()
        val title = _uiState.value.pageTitle
        _uiState.update {
            it.copy(
                currentUrl = url,
                urlInput = url,
                isPageLoading = true,
                pageProgress = 0,
                translationEnabled = false,
                isTranslating = false,
                completedInRun = 0,
                totalInRun = 0,
                statusMessage = "正在載入網頁…",
                errorMessage = null,
            )
        }
        if (tabId.isNotBlank()) {
            launchBrowserMutation {
                browserRepository.updateTab(tabId, title, url)
            }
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
                isCurrentPageBookmarked =
                currentSession.bookmarks.any { bookmark -> bookmark.url == url },
                statusMessage = "網頁已載入；正在檢查翻譯快取",
            )
        }
        if (tabId.isNotBlank()) {
            launchBrowserMutation {
                browserRepository.updateTab(tabId, cleanTitle, url)
            }
        }
        viewModelScope.launch { pageGateway.applyDisplayMode(_uiState.value.displayMode) }
        scheduleCacheRestore(pageEpoch)
    }

    fun onTitleChanged(tabId: String, instance: Int, title: String) {
        if (!isActiveBrowser(tabId, instance) || title.isBlank()) return
        val state = _uiState.value
        _uiState.update { it.copy(pageTitle = title) }
        if (state.currentUrl.isNotBlank()) {
            launchBrowserMutation {
                browserRepository.updateTab(tabId, title, state.currentUrl)
            }
        }
    }

    fun onUrlChanged(tabId: String, instance: Int, url: String, isReload: Boolean) {
        if (!isActiveBrowser(tabId, instance) || url.isBlank()) return
        val state = _uiState.value
        if (state.currentUrl == url) return
        cancelPageWork()
        _uiState.update {
            it.copy(
                currentUrl = url,
                urlInput = url,
                translationEnabled = false,
                isTranslating = false,
                completedInRun = 0,
                totalInRun = 0,
                statusMessage = if (isReload) "網頁已重新載入" else "網頁內容已切換",
                errorMessage = null,
                isCurrentPageBookmarked = currentSession.bookmarks.any { bookmark ->
                    bookmark.url == url
                },
            )
        }
        launchBrowserMutation {
            browserRepository.updateTab(tabId, state.pageTitle, url)
        }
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
                statusMessage = "頁面已還原；正在檢查翻譯快取",
                errorMessage = null,
            )
        }
        _uiState.value.navigationRequest
            ?.takeIf { request -> request.tabId == tabId && request.url == url }
            ?.let { request -> onNavigationRequestConsumed(request.id) }
        scheduleCacheRestore(pageEpoch)
    }

    private fun scheduleCacheRestore(epoch: Long) {
        if (_uiState.value.isClearingCache) return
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
        if (state.currentUrl.isBlank()) {
            showError(IllegalStateException("請先開啟要翻譯的網頁"))
            return
        }
        val mode = state.displayMode
        _uiState.update {
            it.copy(
                translationEnabled = true,
                displayMode = mode,
                statusMessage = "正在擷取畫面內文字…",
                errorMessage = null,
            )
        }
        viewModelScope.launch { pageGateway.applyDisplayMode(mode) }
        pageReadyWork?.cancel()
        workCoordinator.cancelActiveIf { request ->
            request.pageEpoch == pageEpoch && request.mode == WorkMode.RESTORE_CACHE
        }
        workCoordinator.submit(WorkRequest(pageEpoch, WorkMode.TRANSLATE_VIEWPORT))
    }

    fun onWebViewScrolled(tabId: String, instance: Int) {
        if (!isActiveBrowser(tabId, instance) || _uiState.value.isClearingCache) return
        scrollDebounce?.cancel()
        val epoch = pageEpoch
        scrollDebounce = viewModelScope.launch {
            delay(320)
            val mode = if (_uiState.value.translationEnabled) {
                WorkMode.TRANSLATE_VIEWPORT
            } else {
                WorkMode.RESTORE_CACHE
            }
            workCoordinator.submit(
                WorkRequest(epoch, mode),
                preemptActive = true,
            )
        }
    }

    fun onWebError(tabId: String, instance: Int, message: String) {
        if (!isActiveBrowser(tabId, instance)) return
        _uiState.update {
            it.copy(
                isPageLoading = false,
                isTranslating = false,
                errorMessage = message,
            )
        }
    }

    fun onRendererGone(tabId: String, instance: Int) {
        if (!isActiveBrowser(tabId, instance)) return
        cancelPageWork()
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
                errorMessage = "網頁處理程序已中止，正在重新載入頁面",
            )
        }
    }

    fun reportInputError(error: Throwable) = showError(error)

    private suspend fun process(request: WorkRequest) {
        if (request.pageEpoch != pageEpoch || !settingsLoaded || _uiState.value.isClearingCache) {
            return
        }
        val snapshot = pageGateway.snapshot()
        if (snapshot == null || snapshot.paragraphs.isEmpty()) {
            if (request.mode == WorkMode.TRANSLATE_VIEWPORT) {
                _uiState.update {
                    it.copy(
                        isTranslating = false,
                        errorMessage = "目前頁面找不到可翻譯的文字段落",
                    )
                }
            }
            return
        }

        val settings = currentSettings
        val options = TranslationOptions(
            provider = settings.translationProvider,
            model = settings.translationModel,
            sourceLanguage = settings.sourceLanguage,
            targetLanguage = settings.targetLanguage,
        )
        try {
            when (request.mode) {
                WorkMode.RESTORE_CACHE -> {
                    val result = translationEngine.restoreCached(
                        snapshot = snapshot,
                        baseUrl = settings.serverBaseUrl,
                        options = options,
                    ) { translations ->
                        renderForCurrentPage(request, snapshot, translations)
                    }
                    if (request.pageEpoch == pageEpoch && result.restoredCount > 0) {
                        _uiState.update {
                            it.copy(
                                statusMessage = "已從本機快取套用 ${result.restoredCount} 段譯文",
                                errorMessage = null,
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
                            errorMessage = null,
                        )
                    }
                    val result = translationEngine.translateViewport(
                        snapshot = snapshot,
                        baseUrl = settings.serverBaseUrl,
                        apiToken = settings.apiCredential(),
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
                    if (request.pageEpoch == pageEpoch) {
                        _uiState.update {
                            it.copy(
                                isTranslating = false,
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
            if (request.pageEpoch == pageEpoch) showError(error)
        } finally {
            if (request.pageEpoch == pageEpoch) {
                _uiState.update { it.copy(isTranslating = false) }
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

    private fun applyBrowserSession(session: BrowserSession) {
        val previousActiveId = currentSession.activeTabId
        val activeChanged = previousActiveId != session.activeTabId
        currentSession = session
        val active = session.activeTab

        if (activeChanged) {
            cancelPageWork()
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
                pageTitle = if (activeChanged) active?.title.orEmpty().ifBlank { "新分頁" }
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
                errorMessage = if (activeChanged) null else state.errorMessage,
            )
        }
    }

    private fun requestNavigation(tabId: String, url: String) {
        if (tabId.isBlank()) {
            showError(IllegalStateException("瀏覽器分頁尚未就緒"))
            return
        }
        _uiState.update {
            it.copy(
                urlInput = url,
                navigationRequest = BrowserNavigationRequest(++navigationSequence, tabId, url),
                errorMessage = null,
            )
        }
    }

    private fun isActiveTab(tabId: String): Boolean =
        tabId.isNotBlank() && tabId == _uiState.value.activeTabId

    private fun isActiveBrowser(tabId: String, instance: Int): Boolean =
        isActiveTab(tabId) && instance == _uiState.value.browserInstance

    private fun cancelPageWork() {
        pageEpoch += 1
        workCoordinator.cancelActiveAndClear()
        scrollDebounce?.cancel()
        pageReadyWork?.cancel()
    }

    private fun launchBrowserMutation(block: suspend () -> BrowserSession) {
        viewModelScope.launch {
            runCatching { block() }.onFailure(::showError)
        }
    }

    private fun showError(error: Throwable) {
        Log.e(LOG_TAG, "宇城翻譯操作失敗", error)
        _uiState.update {
            it.copy(
                isTranslating = false,
                errorMessage = userFacingErrorMessage(error),
            )
        }
    }

    private fun BrowserTab.toUi() = BrowserTabUi(id, title, url)

    private fun Bookmark.toUi() = BookmarkUi(id, title, url)

    companion object {
        private const val LOG_TAG = "YuchengTranslate"
        private const val MAX_RETAINED_BROWSER_STATES = 8

        fun factory(application: NovelTranslatorApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = NovelViewModel(
                    settingsRepository = application.settingsRepository,
                    browserRepository = application.browserRepository,
                    translationEngine = application.translationEngine,
                ) as T
            }
    }
}

internal fun userFacingErrorMessage(error: Throwable): String =
    error.message
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?: "操作失敗（${error::class.simpleName ?: "未知錯誤"}）"

private fun TranslationDisplayPreference.toDisplayMode(): TranslationDisplayMode =
    TranslationDisplayMode.valueOf(name)

private fun TranslationDisplayMode.toPreference(): TranslationDisplayPreference =
    TranslationDisplayPreference.valueOf(name)
