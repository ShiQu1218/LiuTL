package tw.luitl.noveltranslator.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.luitl.noveltranslator.NovelTranslatorApplication
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.settings.DEFAULT_SERVER_BASE_URL
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.translation.TranslationEngine
import tw.luitl.noveltranslator.web.WebPageGateway

data class NovelUiState(
    val urlInput: String = "",
    val currentUrl: String = "",
    val serverBaseUrl: String = DEFAULT_SERVER_BASE_URL,
    val apiToken: String = "",
    val settingsExpanded: Boolean = false,
    val isPageLoading: Boolean = false,
    val pageProgress: Int = 0,
    val translationEnabled: Boolean = false,
    val isTranslating: Boolean = false,
    val completedInRun: Int = 0,
    val totalInRun: Int = 0,
    val statusMessage: String = "輸入小說章節網址後按「前往」",
    val errorMessage: String? = null,
    val browserInstance: Int = 0,
    val showClearCacheConfirmation: Boolean = false,
)

class NovelViewModel(
    private val settingsRepository: SettingsRepository,
    private val translationEngine: TranslationEngine,
) : ViewModel() {
    val pageGateway = WebPageGateway()

    private val _uiState = MutableStateFlow(NovelUiState())
    val uiState: StateFlow<NovelUiState> = _uiState.asStateFlow()

    private val workCoordinator = WorkCoordinator(viewModelScope, ::process)
    private var scrollDebounce: kotlinx.coroutines.Job? = null
    private var pageReadyWork: kotlinx.coroutines.Job? = null
    private var pageEpoch: Long = 0
    private var currentSettings = AppSettings()
    private var settingsLoaded = false

    init {
        viewModelScope.launch {
            settingsRepository.settings.collectLatest { settings ->
                currentSettings = settings
                if (!settingsLoaded) {
                    settingsLoaded = true
                    _uiState.update {
                        it.copy(
                            serverBaseUrl = settings.serverBaseUrl,
                            apiToken = settings.apiToken,
                        )
                    }
                }
            }
        }
    }

    fun onUrlInputChanged(value: String) {
        _uiState.update { it.copy(urlInput = value, errorMessage = null) }
    }

    fun onServerBaseUrlChanged(value: String) {
        _uiState.update { it.copy(serverBaseUrl = value, errorMessage = null) }
    }

    fun onApiTokenChanged(value: String) {
        _uiState.update { it.copy(apiToken = value, errorMessage = null) }
    }

    fun toggleSettings() {
        _uiState.update { it.copy(settingsExpanded = !it.settingsExpanded) }
    }

    fun saveSettings() {
        val draft = _uiState.value
        viewModelScope.launch {
            runCatching {
                settingsRepository.save(draft.serverBaseUrl, draft.apiToken)
            }.onSuccess { saved ->
                currentSettings = saved
                _uiState.update {
                    it.copy(
                        serverBaseUrl = saved.serverBaseUrl,
                        apiToken = saved.apiToken,
                        settingsExpanded = false,
                        statusMessage = "伺服器設定已儲存",
                        errorMessage = null,
                    )
                }
            }.onFailure(::showError)
        }
    }

    fun requestClearCache() {
        _uiState.update { it.copy(showClearCacheConfirmation = true) }
    }

    fun dismissClearCache() {
        _uiState.update { it.copy(showClearCacheConfirmation = false) }
    }

    fun confirmClearCache() {
        pageEpoch += 1
        workCoordinator.cancelActiveAndClear()
        scrollDebounce?.cancel()
        pageReadyWork?.cancel()
        _uiState.update {
            it.copy(
                showClearCacheConfirmation = false,
                translationEnabled = false,
                isTranslating = false,
            )
        }
        viewModelScope.launch {
            runCatching { translationEngine.clearCache() }
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            statusMessage = "本機譯文快取已清除",
                            errorMessage = null,
                        )
                    }
                }
                .onFailure(::showError)
        }
    }

    fun onPageStarted(url: String) {
        pageEpoch += 1
        workCoordinator.cancelActiveAndClear()
        scrollDebounce?.cancel()
        pageReadyWork?.cancel()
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
                statusMessage = "正在載入章節…",
                errorMessage = null,
            )
        }
    }

    fun onPageFinished(url: String) {
        _uiState.update {
            it.copy(
                currentUrl = url,
                urlInput = url,
                isPageLoading = false,
                pageProgress = 100,
                statusMessage = "章節已載入；正在檢查本機譯文快取",
            )
        }
        scheduleCacheRestore(pageEpoch)
    }

    fun onWebViewReleased() {
        pageEpoch += 1
        workCoordinator.cancelActiveAndClear()
        scrollDebounce?.cancel()
        pageReadyWork?.cancel()
        _uiState.update { it.copy(isTranslating = false) }
    }

    fun onWebViewStateRestored(url: String) {
        _uiState.update {
            it.copy(
                currentUrl = url,
                urlInput = url,
                isPageLoading = false,
                pageProgress = 100,
                statusMessage = "頁面已還原；正在檢查本機譯文快取",
                errorMessage = null,
            )
        }
        scheduleCacheRestore(pageEpoch)
    }

    private fun scheduleCacheRestore(epoch: Long) {
        pageReadyWork?.cancel()
        pageReadyWork = viewModelScope.launch {
            delay(300)
            if (epoch != pageEpoch) return@launch
            workCoordinator.submit(WorkRequest(epoch, WorkMode.RESTORE_CACHE))
            // Some reader sites append the chapter DOM after onPageFinished.
            delay(900)
            if (epoch == pageEpoch) {
                workCoordinator.submit(WorkRequest(epoch, WorkMode.RESTORE_CACHE))
            }
        }
    }

    fun onPageProgress(progress: Int) {
        _uiState.update { state ->
            state.copy(
                pageProgress = progress.coerceIn(0, 100),
                isPageLoading = progress < 100 && state.currentUrl.isNotBlank(),
            )
        }
    }

    fun onTranslateClicked() {
        if (_uiState.value.currentUrl.isBlank()) {
            showError(IllegalStateException("請先開啟小說章節"))
            return
        }
        _uiState.update {
            it.copy(
                translationEnabled = true,
                statusMessage = "正在擷取畫面內段落…",
                errorMessage = null,
            )
        }
        pageReadyWork?.cancel()
        workCoordinator.cancelActiveIf { request ->
            request.pageEpoch == pageEpoch && request.mode == WorkMode.RESTORE_CACHE
        }
        workCoordinator.submit(WorkRequest(pageEpoch, WorkMode.TRANSLATE_VIEWPORT))
    }

    fun onWebViewScrolled() {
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

    fun onWebError(message: String) {
        _uiState.update {
            it.copy(
                isPageLoading = false,
                isTranslating = false,
                errorMessage = message,
            )
        }
    }

    fun onRendererGone() {
        pageEpoch += 1
        workCoordinator.cancelActiveAndClear()
        scrollDebounce?.cancel()
        pageReadyWork?.cancel()
        _uiState.update {
            it.copy(
                browserInstance = it.browserInstance + 1,
                isPageLoading = false,
                isTranslating = false,
                translationEnabled = false,
                statusMessage = "瀏覽器已重新建立",
                errorMessage = "網頁處理程序已中止，請再次按「前往」載入章節",
            )
        }
    }

    fun reportInputError(error: Throwable) = showError(error)

    private suspend fun process(request: WorkRequest) {
        if (request.pageEpoch != pageEpoch) return
        val snapshot = pageGateway.snapshot()
        if (snapshot == null || snapshot.paragraphs.isEmpty()) {
            if (request.mode == WorkMode.TRANSLATE_VIEWPORT) {
                _uiState.update {
                    it.copy(
                        isTranslating = false,
                        errorMessage = "目前頁面找不到可翻譯的章節段落",
                    )
                }
            }
            return
        }

        try {
            when (request.mode) {
                WorkMode.RESTORE_CACHE -> {
                    val result = translationEngine.restoreCached(
                        snapshot,
                        currentSettings.serverBaseUrl,
                    ) { translations ->
                        request.pageEpoch == pageEpoch &&
                            pageGateway.render(snapshot, translations)
                    }
                    if (request.pageEpoch == pageEpoch && result.restoredCount > 0) {
                        _uiState.update {
                            it.copy(
                                statusMessage = "已從本機快取套用 ${result.restoredCount} 段譯文",
                                errorMessage = null,
                            )
                        }
                    } else if (request.pageEpoch == pageEpoch && !_uiState.value.translationEnabled) {
                        _uiState.update { it.copy(statusMessage = "章節已就緒，按「翻譯」開始") }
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
                        baseUrl = currentSettings.serverBaseUrl,
                        apiToken = currentSettings.apiToken,
                        render = { translations ->
                            request.pageEpoch == pageEpoch &&
                                pageGateway.render(snapshot, translations)
                        },
                        onProgress = { completed, total ->
                            _uiState.update {
                                it.copy(
                                    completedInRun = completed,
                                    totalInRun = total,
                                    statusMessage = if (total == 0) {
                                        "畫面內段落已有快取"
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
                                    result.translatedCount > 0 ->
                                        "已新增 ${result.translatedCount} 段譯文；捲動時會預先翻譯後續"
                                    result.restoredCount > 0 ->
                                        "目前區域已使用本機快取"
                                    else -> "目前區域沒有待翻譯段落"
                                },
                            )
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

    private fun showError(error: Throwable) {
        _uiState.update {
            it.copy(
                isTranslating = false,
                errorMessage = error.message ?: "發生未預期錯誤",
            )
        }
    }

    companion object {
        fun factory(application: NovelTranslatorApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = NovelViewModel(
                    settingsRepository = application.settingsRepository,
                    translationEngine = application.translationEngine,
                ) as T
            }
    }
}
