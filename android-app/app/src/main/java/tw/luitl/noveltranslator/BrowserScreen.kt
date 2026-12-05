package tw.luitl.noveltranslator

import android.Manifest
import androidx.compose.ui.res.stringResource
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import tw.luitl.noveltranslator.browser.BrowsingMode
import tw.luitl.noveltranslator.browser.BrowserDownloadManager
import tw.luitl.noveltranslator.ui.AppUpdatePromptDialog
import tw.luitl.noveltranslator.ui.AppUpdateViewModel
import tw.luitl.noveltranslator.ui.BrowserChromeScrollTracker
import tw.luitl.noveltranslator.ui.LocalModelViewModel
import tw.luitl.noveltranslator.ui.Motion
import tw.luitl.noveltranslator.ui.NovelViewModel
import tw.luitl.noveltranslator.translation.FailureAction
import tw.luitl.noveltranslator.local.LlamaSession
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.web.PrivateBrowsingProfile
import tw.luitl.noveltranslator.web.WebContentClipboard
import tw.luitl.noveltranslator.web.WebContextMenuTarget
import tw.luitl.noveltranslator.web.WebDownloadRequest
import tw.luitl.noveltranslator.web.isBlankBitmap
import tw.luitl.noveltranslator.web.requestTabThumbnail
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MAX_TAB_THUMBNAILS_IN_MEMORY = 24

@Composable
internal fun BrowserScreen(
    viewModel: NovelViewModel,
    localModelViewModel: LocalModelViewModel,
    appUpdateViewModel: AppUpdateViewModel,
    onActiveBrowserChanged: (BrowserBinding?) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val updateState by appUpdateViewModel.uiState.collectAsStateWithLifecycle()
    val localStats by LlamaSession.instance.stats.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val coroutineScope = rememberCoroutineScope()
    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        appUpdateViewModel.onInstallPermissionResult()
    }
    LaunchedEffect(appUpdateViewModel) {
        appUpdateViewModel.checkOnStartupIfEligible()
    }
    LaunchedEffect(updateState.pendingPermissionIntent) {
        val intent = updateState.pendingPermissionIntent ?: return@LaunchedEffect
        appUpdateViewModel.consumePendingPermissionIntent()
        unknownSourcesLauncher.launch(intent)
    }
    val downloadManager = remember(context) { BrowserDownloadManager(context) }
    val webClipboard = remember(context) { WebContentClipboard(context) }
    var browserBinding by remember { mutableStateOf<BrowserBinding?>(null) }
    val activeBrowser = browserBinding?.takeIf { binding ->
        binding.tabId == state.activeTabId &&
            binding.instance == state.browserInstance
    }?.view
    var showTranslationSettings by remember { mutableStateOf(false) }
    var showCookieManager by remember { mutableStateOf(false) }
    var showTabs by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var contextMenuTarget by remember { mutableStateOf<WebContextMenuTarget?>(null) }
    var pendingDownload by remember { mutableStateOf<WebDownloadRequest?>(null) }
    var chromeCollapsed by remember { mutableStateOf(false) }
    val thumbnailStore = remember(context) {
        (context.applicationContext as NovelTranslatorApplication).tabThumbnailStore
    }
    val tabThumbnails = remember { mutableStateMapOf<String, ImageBitmap>() }
    val thumbnailOrder = remember { ArrayDeque<String>() }
    val displayDensity = LocalDensity.current.density
    val chromeScrollTracker = remember(displayDensity) {
        BrowserChromeScrollTracker(displayDensity)
    }
    val privateBrowsingSupported = remember { PrivateBrowsingProfile.isSupported() }
    fun enqueueDownload(request: WebDownloadRequest) {
        runCatching { downloadManager.enqueue(request) }
            .onSuccess {
                Toast.makeText(context, context.getString(R.string.download_added), Toast.LENGTH_SHORT).show()
                showDownloads = true
            }
            .onFailure(viewModel::reportInputError)
    }
    val downloadPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val request = pendingDownload
        pendingDownload = null
        if (granted && request != null) {
            enqueueDownload(request)
        } else if (!granted) {
            viewModel.reportInputError(IllegalStateException(context.getString(R.string.download_storage_permission_required)))
        }
    }
    fun requestDownload(request: WebDownloadRequest) {
        val needsLegacyPermission = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsLegacyPermission) {
            pendingDownload = request
            downloadPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            enqueueDownload(request)
        }
    }
    fun submitAddress() {
        focusManager.clearFocus()
        viewModel.onNavigateInput()
    }

    fun openTranslationSettings() {
        showTranslationSettings = true
        viewModel.onTranslationSettingsOpened()
    }

    fun dismissTranslationSettings() {
        viewModel.onTranslationSettingsDismissed()
        showTranslationSettings = false
    }

    fun rememberThumbnail(tabId: String, image: ImageBitmap) {
        thumbnailOrder.remove(tabId)
        thumbnailOrder.addLast(tabId)
        tabThumbnails[tabId] = image
        if (tabThumbnails.size > MAX_TAB_THUMBNAILS_IN_MEMORY) {
            val openIds = state.tabs.mapTo(HashSet()) { it.id }
            val evictable = thumbnailOrder.filter { it !in openIds }.ifEmpty { thumbnailOrder.toList() }
            for (id in evictable) {
                if (tabThumbnails.size <= MAX_TAB_THUMBNAILS_IN_MEMORY) break
                if (id == tabId) continue
                thumbnailOrder.remove(id)
                tabThumbnails.remove(id)
            }
        }
    }

    fun captureActiveThumbnail(onDone: () -> Unit = {}) {
        val view = activeBrowser
        if (view == null || state.currentUrl.isBlank()) {
            onDone()
            return
        }
        val tabId = state.activeTabId
        val isOpenMode = state.browsingMode == BrowsingMode.OPEN
        requestTabThumbnail(view) { bitmap ->
            // A failed copy never replaces an existing thumbnail.
            if (bitmap != null) {
                rememberThumbnail(tabId, bitmap.asImageBitmap())
                // Private-browsing pages stay in memory only.
                if (isOpenMode) {
                    coroutineScope.launch { thumbnailStore.save(tabId, bitmap) }
                }
            }
            onDone()
        }
    }

    fun closeTab(tabId: String) {
        thumbnailOrder.remove(tabId)
        tabThumbnails.remove(tabId)
        coroutineScope.launch { thumbnailStore.delete(tabId) }
        viewModel.onTabClosed(tabId)
    }

    fun openTabs() {
        focusManager.clearFocus()
        // The overview covers the page, so the screen copy has to happen first.
        captureActiveThumbnail(onDone = { showTabs = true })
        coroutineScope.launch {
            delay(180)
            showTabs = true
        }
    }

    fun updateBrowserChrome(scrollY: Int, oldScrollY: Int) {
        when (chromeScrollTracker.onScroll(scrollY, oldScrollY, chromeCollapsed)) {
            true -> chromeCollapsed = true
            false -> chromeCollapsed = false
            null -> Unit
        }
    }

    BackHandler(enabled = showTabs || state.canGoBack) {
        if (showTabs) {
            showTabs = false
        } else {
            activeBrowser?.goBack()
        }
    }

    LaunchedEffect(state.activeTabId, state.currentUrl) {
        chromeCollapsed = false
        chromeScrollTracker.reset()
    }

    LaunchedEffect(state.activeTabId, state.currentUrl, state.isPageLoading) {
        if (!state.isPageLoading && state.currentUrl.isNotBlank()) {
            delay(700)
            captureActiveThumbnail()
        }
    }

    LaunchedEffect(showTabs, state.tabs) {
        if (!showTabs || state.browsingMode != BrowsingMode.OPEN) return@LaunchedEffect
        for (tab in state.tabs) {
            if (tab.url.isBlank() || tab.id in tabThumbnails) continue
            val bitmap = thumbnailStore.load(tab.id) ?: continue
            if (isBlankBitmap(bitmap)) {
                thumbnailStore.delete(tab.id)
            } else {
                rememberThumbnail(tab.id, bitmap.asImageBitmap())
            }
        }
    }

    LaunchedEffect(state.browsingMode, state.tabs) {
        // The tab list is the open session's only in open mode; never prune from the private list.
        if (state.browsingMode != BrowsingMode.OPEN || state.tabs.isEmpty()) return@LaunchedEffect
        val openIds = state.tabs.mapTo(HashSet()) { it.id }
        tabThumbnails.keys.retainAll(openIds)
        thumbnailOrder.retainAll(openIds)
        thumbnailStore.retain(openIds)
    }

    LaunchedEffect(state.navigationRequest?.id, browserBinding) {
        val request = state.navigationRequest ?: return@LaunchedEffect
        val binding = browserBinding ?: return@LaunchedEffect
        if (request.tabId != state.activeTabId ||
            binding.tabId != request.tabId ||
            binding.instance != state.browserInstance
        ) {
            return@LaunchedEffect
        }
        if (binding.restoredRequestId == request.id) {
            viewModel.onNavigationRequestConsumed(request.id)
            return@LaunchedEffect
        }
        val currentBrowser = binding.view
        currentBrowser.loadNovelUrl(request.url)
            .onSuccess { viewModel.onNavigationRequestConsumed(request.id) }
            .onFailure { error ->
                viewModel.onNavigationRequestConsumed(request.id)
                viewModel.reportInputError(error)
            }
    }

    LaunchedEffect(state.translationSettingsRequestId) {
        if (state.translationSettingsRequestId > 0) {
            openTranslationSettings()
            viewModel.onTranslationSettingsRequestHandled()
        }
    }

    LaunchedEffect(state.translationSettingsSaveId) {
        if (showTranslationSettings && state.translationSettingsSaveId > 0) {
            showTranslationSettings = false
        }
    }

    LaunchedEffect(state.privateProfileClearRequest?.id, browserBinding) {
        val request = state.privateProfileClearRequest ?: return@LaunchedEffect
        if (browserBinding?.profileName == request.profileName) return@LaunchedEffect
        PrivateBrowsingProfile.clearProfile(request.profileName) {
            viewModel.onPrivateProfileCleared(request.id)
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            BrowserWorkspace(
                modifier = Modifier.fillMaxSize(),
                state = state,
                onBrowserChanged = { binding ->
                    browserBinding = binding
                    onActiveBrowserChanged(binding)
                },
                restoreBrowserState = viewModel::restoreBrowserState,
                saveBrowserState = viewModel::saveBrowserState,
                viewModel = viewModel,
                onBrowserReleased = { releasedBinding ->
                    val current = browserBinding
                    if (current?.view === releasedBinding.view &&
                        current.tabId == releasedBinding.tabId &&
                        current.instance == releasedBinding.instance
                    ) {
                        browserBinding = null
                        onActiveBrowserChanged(null)
                    }
                },
                onBookmarkSelected = { bookmarkId ->
                    showBookmarks = false
                    viewModel.onBookmarkSelected(bookmarkId)
                },
                onEditBookmarks = { showBookmarks = true },
                onPageScroll = ::updateBrowserChrome,
                onDownloadRequested = ::requestDownload,
                onContextMenuRequested = { target -> contextMenuTarget = target },
                onFailureAction = { action ->
                    viewModel.onFailureDismissed()
                    when (action) {
                        FailureAction.RETRY -> viewModel.onRetryTranslation()
                        FailureAction.OPEN_SETTINGS -> openTranslationSettings()
                    }
                },
                onFailureDismissed = viewModel::onFailureDismissed,
                onPageNoticeShown = viewModel::onPageNoticeShown,
            )

            SafariBrowserChrome(
                modifier = Modifier.align(Alignment.BottomCenter),
                state = state,
                collapsed = chromeCollapsed,
                onExpand = { chromeCollapsed = false },
                value = state.urlInput,
                onValueChange = viewModel::onUrlInputChanged,
                onSubmit = ::submitAddress,
                onReload = { activeBrowser?.reload() },
                onCookies = { showCookieManager = activeBrowser != null && state.currentUrl.isNotBlank() },
                onTranslate = viewModel::onTranslateClicked,
                onTranslationSettings = ::openTranslationSettings,
                onBack = { activeBrowser?.goBack() },
                onForward = { activeBrowser?.goForward() },
                onBookmarks = {
                    if (state.browsingMode == BrowsingMode.OPEN) {
                        showBookmarks = true
                    }
                },
                onDownloads = { showDownloads = true },
                onTabs = ::openTabs,
                onNewTab = {
                    captureActiveThumbnail()
                    viewModel.onNewTab()
                },
                onTabSelected = { tabId ->
                    captureActiveThumbnail()
                    viewModel.onTabSelected(tabId)
                },
            )

            AnimatedVisibility(
                visible = showTabs,
                modifier = Modifier.fillMaxSize(),
                enter = fadeIn(animationSpec = tween(Motion.FADE_IN_MILLIS)) +
                    scaleIn(
                        initialScale = 0.965f,
                        animationSpec = Motion.layoutSpring(),
                    ) +
                    slideInVertically(
                        initialOffsetY = { height -> height / 7 },
                        animationSpec = tween(210, easing = FastOutSlowInEasing),
                    ),
                exit = fadeOut(animationSpec = tween(Motion.FADE_OUT_MILLIS)) +
                    scaleOut(
                        targetScale = 0.985f,
                        animationSpec = tween(110, easing = FastOutSlowInEasing),
                    ) +
                    slideOutVertically(
                        targetOffsetY = { height -> height / 10 },
                        animationSpec = tween(120, easing = FastOutSlowInEasing),
                    ),
            ) {
                SafariTabsOverview(
                    tabs = state.tabs,
                    thumbnails = tabThumbnails,
                    activeTabId = state.activeTabId,
                    browsingMode = state.browsingMode,
                    privateBrowsingSupported = privateBrowsingSupported,
                    onDismiss = { showTabs = false },
                    onSelect = { tabId ->
                        showTabs = false
                        viewModel.onTabSelected(tabId)
                    },
                    onClose = ::closeTab,
                    onNewTab = {
                        showTabs = false
                        viewModel.onNewTab()
                    },
                    onOpenBookmarks = {
                        if (state.browsingMode == BrowsingMode.OPEN) {
                            showTabs = false
                            showBookmarks = true
                        }
                    },
                    onBrowsingModeSelected = { mode ->
                        if (mode == BrowsingMode.PRIVATE && !privateBrowsingSupported) {
                            viewModel.reportInputError(
                                IllegalStateException(
                                    context.getString(R.string.private_profile_webview_update_required),
                                ),
                            )
                        } else {
                            viewModel.onBrowsingModeSelected(mode)
                        }
                    },
                )
            }

            TranslationProgressIsland(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp),
                state = state,
                localStats = localStats.takeIf {
                    state.translationProvider == TranslationProvider.ON_DEVICE
                },
                onCancel = viewModel::onCancelTranslation,
            )
        }
    }

    if (showTranslationSettings) {
        TranslationSettingsSheet(
            state = state,
            localModelViewModel = localModelViewModel,
            appUpdateViewModel = appUpdateViewModel,
            onDismiss = ::dismissTranslationSettings,
            onProviderChanged = viewModel::onTranslationProviderChanged,
            onModelChanged = viewModel::onModelNameChanged,
            onManualModelChanged = viewModel::onManualModelNameChanged,
            onRemoveSavedModel = viewModel::onSavedModelNameRemoved,
            onSourceLanguageChanged = viewModel::onSourceLanguageChanged,
            onTargetLanguageChanged = viewModel::onTargetLanguageChanged,
            onNovelTerminologyMemoryEnabledChanged =
                viewModel::onNovelTerminologyMemoryEnabledChanged,
            onDisplayModeChanged = viewModel::onDisplayModeChanged,
            onServerUrlChanged = viewModel::onServerBaseUrlChanged,
            onTokenChanged = viewModel::onApiTokenChanged,
            onProviderApiKeyChanged = viewModel::onProviderApiKeyChanged,
            onSave = {
                viewModel.saveSettings()
            },
            onRequestClearCache = viewModel::requestClearCache,
        )
    }

    AppUpdatePromptDialog(
        state = updateState,
        onDownloadAndInstall = appUpdateViewModel::downloadAndInstall,
        onRequestInstallPermission = appUpdateViewModel::requestInstallPermissionSettings,
        onRetryInstall = appUpdateViewModel::retryInstall,
        onDismiss = appUpdateViewModel::dismissUpdateDialog,
        onSkipVersion = appUpdateViewModel::skipVersion,
    )

    if (showCookieManager && activeBrowser != null) {
        CookieManagerSheet(
            browser = activeBrowser,
            currentUrl = state.currentUrl,
            onDismiss = { showCookieManager = false },
        )
    }

    if (showBookmarks) {
        BookmarksSheet(
            bookmarks = state.bookmarks,
            currentUrl = state.currentUrl,
            isCurrentPageBookmarked = state.isCurrentPageBookmarked,
            onDismiss = { showBookmarks = false },
            onToggleCurrent = viewModel::onBookmarkToggle,
            onSelect = { bookmarkId ->
                showBookmarks = false
                viewModel.onBookmarkSelected(bookmarkId)
            },
            onDelete = viewModel::onBookmarkDeleted,
        )
    }

    if (showDownloads) {
        DownloadsSheet(
            manager = downloadManager,
            onDismiss = { showDownloads = false },
            onError = viewModel::reportInputError,
        )
    }

    contextMenuTarget?.let { target ->
        WebContentContextMenu(
            target = target,
            onDismiss = { contextMenuTarget = null },
            onOpenLink = { url ->
                contextMenuTarget = null
                activeBrowser?.loadNovelUrl(url)?.onFailure(viewModel::reportInputError)
            },
            onOpenLinkInNewTab = { url ->
                contextMenuTarget = null
                captureActiveThumbnail()
                viewModel.onLinkOpenedInNewTab(url)
            },
            onCopyLink = { url ->
                webClipboard.copyText(context.getString(R.string.clip_label_link), url)
                Toast.makeText(context, context.getString(R.string.link_copied), Toast.LENGTH_SHORT).show()
            },
            onCopyLinkText = { text ->
                webClipboard.copyText(context.getString(R.string.clip_label_link_text), text)
                Toast.makeText(context, context.getString(R.string.link_text_copied), Toast.LENGTH_SHORT).show()
            },
            onCopyImageUrl = { url ->
                webClipboard.copyText(context.getString(R.string.clip_label_image_url), url)
                Toast.makeText(context, context.getString(R.string.image_url_copied), Toast.LENGTH_SHORT).show()
            },
            onCopyImage = {
                contextMenuTarget = null
                coroutineScope.launch {
                    webClipboard.copyImage(target)
                        .onSuccess {
                            Toast.makeText(context, context.getString(R.string.image_copied), Toast.LENGTH_SHORT).show()
                        }
                        .onFailure(viewModel::reportInputError)
                }
            },
            onDownloadImage = { url ->
                contextMenuTarget = null
                requestDownload(
                    WebDownloadRequest(
                        url = url,
                        userAgent = target.userAgent,
                        cookieHeader = target.imageCookieHeader,
                        referrer = target.pageUrl,
                    ),
                )
            },
            onDownloadLink = { url ->
                contextMenuTarget = null
                requestDownload(
                    WebDownloadRequest(
                        url = url,
                        userAgent = target.userAgent,
                        cookieHeader = target.linkCookieHeader,
                        referrer = target.pageUrl,
                    ),
                )
            },
        )
    }

    if (state.showClearCacheConfirmation) {
        AlertDialog(
            onDismissRequest = viewModel::dismissClearCache,
            title = { Text(stringResource(R.string.clear_translation_cache_title)) },
            text = { Text(stringResource(R.string.clear_translation_cache_message)) },
            confirmButton = {
                TextButton(onClick = viewModel::confirmClearCache) { Text(stringResource(R.string.action_clear)) }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissClearCache) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}
