package tw.luitl.noveltranslator

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.luitl.noveltranslator.ui.CompactAddressPill
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import tw.luitl.noveltranslator.browser.BrowsingMode
import tw.luitl.noveltranslator.browser.BrowserDownload
import tw.luitl.noveltranslator.browser.BrowserDownloadManager
import tw.luitl.noveltranslator.browser.BrowserDownloadStatus
import tw.luitl.noveltranslator.ui.AppUpdatePromptDialog
import tw.luitl.noveltranslator.ui.AppUpdateSettingsSection
import tw.luitl.noveltranslator.ui.AppUpdateViewModel
import tw.luitl.noveltranslator.ui.BookmarkUi
import tw.luitl.noveltranslator.ui.BrowserChromeScrollTracker
import tw.luitl.noveltranslator.ui.BrowserMenu
import tw.luitl.noveltranslator.ui.BrowserMenuAction
import tw.luitl.noveltranslator.ui.BrowserMenuEntry
import tw.luitl.noveltranslator.ui.BrowserTabUi
import tw.luitl.noveltranslator.ui.FailureCard
import tw.luitl.noveltranslator.ui.LocalModelSettingsSection
import tw.luitl.noveltranslator.ui.LocalModelViewModel
import tw.luitl.noveltranslator.ui.Motion
import tw.luitl.noveltranslator.ui.NovelTranslatorTheme
import tw.luitl.noveltranslator.ui.NovelUiState
import tw.luitl.noveltranslator.ui.NovelViewModel
import tw.luitl.noveltranslator.ui.PageNotice
import tw.luitl.noveltranslator.ui.PageNoticePill
import tw.luitl.noveltranslator.ui.TranslationDisplayMode
import tw.luitl.noveltranslator.ui.browserMenuEntries
import tw.luitl.noveltranslator.ui.lerpFloat
import tw.luitl.noveltranslator.ui.retryNoticeLabel
import tw.luitl.noveltranslator.translation.FailureAction
import tw.luitl.noveltranslator.translation.TranslationFailure
import tw.luitl.noveltranslator.local.LlamaSession
import tw.luitl.noveltranslator.local.LlamaStats
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.web.CookieClearResult
import tw.luitl.noveltranslator.web.CookieSummary
import tw.luitl.noveltranslator.web.SecureNovelWebView
import tw.luitl.noveltranslator.web.PrivateBrowsingProfile
import tw.luitl.noveltranslator.web.WebViewCallbacks
import tw.luitl.noveltranslator.web.WebContentClipboard
import tw.luitl.noveltranslator.web.WebContextMenuTarget
import tw.luitl.noveltranslator.web.WebDownloadRequest
import tw.luitl.noveltranslator.web.isBlankBitmap
import tw.luitl.noveltranslator.web.requestTabThumbnail
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<NovelViewModel> {
        NovelViewModel.factory(application as NovelTranslatorApplication)
    }
    private val localModelViewModel by viewModels<LocalModelViewModel> {
        LocalModelViewModel.factory(application as NovelTranslatorApplication)
    }
    private val appUpdateViewModel by viewModels<AppUpdateViewModel> {
        AppUpdateViewModel.factory(application as NovelTranslatorApplication)
    }
    private var activeBrowserBinding: BrowserBinding? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NovelTranslatorTheme {
                BrowserScreen(
                    viewModel = viewModel,
                    localModelViewModel = localModelViewModel,
                    appUpdateViewModel = appUpdateViewModel,
                    onActiveBrowserChanged = { binding -> activeBrowserBinding = binding },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveActiveBrowserState()
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        activeBrowserBinding?.view?.onResume()
    }

    override fun onPause() {
        activeBrowserBinding?.view?.onPause()
        saveActiveBrowserState()
        super.onPause()
    }

    private fun saveActiveBrowserState() {
        activeBrowserBinding?.let { binding ->
            val state = Bundle()
            runCatching { binding.view.saveState(state) }
                .getOrNull()
                ?.let { viewModel.saveBrowserState(binding.tabId, state) }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val underMemoryPressure =
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (underMemoryPressure) viewModel.releaseRetainedBrowserStates()
    }
}

private const val MAX_TAB_THUMBNAILS_IN_MEMORY = 24

@Composable
private fun BrowserScreen(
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
                Toast.makeText(context, "已加入下載", Toast.LENGTH_SHORT).show()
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
            viewModel.reportInputError(IllegalStateException("需要儲存權限才能下載到下載資料夾"))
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
                                    "請更新 Android System WebView，以啟用獨立資料設定檔",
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
                webClipboard.copyText("連結", url)
                Toast.makeText(context, "已複製連結", Toast.LENGTH_SHORT).show()
            },
            onCopyLinkText = { text ->
                webClipboard.copyText("連結文字", text)
                Toast.makeText(context, "已複製連結文字", Toast.LENGTH_SHORT).show()
            },
            onCopyImageUrl = { url ->
                webClipboard.copyText("圖片網址", url)
                Toast.makeText(context, "已複製圖片網址", Toast.LENGTH_SHORT).show()
            },
            onCopyImage = {
                contextMenuTarget = null
                coroutineScope.launch {
                    webClipboard.copyImage(target)
                        .onSuccess {
                            Toast.makeText(context, "已複製圖片", Toast.LENGTH_SHORT).show()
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
            title = { Text("清除翻譯快取？") },
            text = { Text("所有看過頁面的本機譯文都會移除，之後開啟時需重新翻譯。") },
            confirmButton = {
                TextButton(onClick = viewModel::confirmClearCache) { Text("清除") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissClearCache) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SafariBrowserChrome(
    modifier: Modifier = Modifier,
    state: NovelUiState,
    collapsed: Boolean,
    onExpand: () -> Unit,
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onReload: () -> Unit,
    onCookies: () -> Unit,
    onTranslate: () -> Unit,
    onTranslationSettings: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onBookmarks: () -> Unit,
    onDownloads: () -> Unit,
    onTabs: () -> Unit,
    onNewTab: () -> Unit,
    onTabSelected: (String) -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .openTabsOnSwipeUp(onTabs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AddressBar(
            value = value,
            currentUrl = state.currentUrl,
            privateBrowsing = state.browsingMode == BrowsingMode.PRIVATE,
            collapsed = collapsed,
            canGoBack = state.canGoBack,
            isTranslating = state.isTranslating,
            isClearingCache = state.isClearingCache,
            translationEnabled = state.translationEnabled,
            onValueChange = onValueChange,
            onSubmit = onSubmit,
            onReload = onReload,
            menuEntries = browserMenuEntries(
                tabCount = state.tabs.size,
                canGoForward = state.canGoForward,
                privateBrowsing = state.browsingMode == BrowsingMode.PRIVATE,
                hasPage = state.currentUrl.isNotBlank(),
            ),
            isCurrentPageBookmarked = state.isCurrentPageBookmarked,
            onMenuAction = { action ->
                when (action) {
                    BrowserMenuAction.TABS -> onTabs()
                    BrowserMenuAction.BOOKMARKS -> onBookmarks()
                    BrowserMenuAction.DOWNLOADS -> onDownloads()
                    BrowserMenuAction.FORWARD -> onForward()
                    BrowserMenuAction.NEW_TAB -> onNewTab()
                    BrowserMenuAction.COOKIES -> onCookies()
                }
            },
            onTranslate = onTranslate,
            onTranslationSettings = onTranslationSettings,
            onExpand = onExpand,
            onBack = onBack,
            onPreviousTab = {
                state.tabs
                    .indexOfFirst { it.id == state.activeTabId }
                    .takeIf { it > 0 }
                    ?.let { onTabSelected(state.tabs[it - 1].id) }
            },
            onNextTab = {
                state.tabs
                    .indexOfFirst { it.id == state.activeTabId }
                    .takeIf { it >= 0 && it < state.tabs.lastIndex }
                    ?.let { onTabSelected(state.tabs[it + 1].id) }
            },
        )
    }
}

private fun Modifier.openTabsOnSwipeUp(onOpenTabs: () -> Unit): Modifier =
    pointerInput(onOpenTabs) {
        var distance = 0f
        var triggered = false
        detectVerticalDragGestures(
            onDragStart = {
                distance = 0f
                triggered = false
            },
            onVerticalDrag = { change, amount ->
                distance += amount
                if (!triggered && distance <= -72f) {
                    change.consume()
                    triggered = true
                    onOpenTabs()
                }
            },
            onDragEnd = {
                distance = 0f
                triggered = false
            },
            onDragCancel = {
                distance = 0f
                triggered = false
            },
        )
    }

private fun Modifier.openTranslationSettingsOnSwipeUp(
    enabled: Boolean,
    onOpen: () -> Unit,
): Modifier {
    if (!enabled) return this
    return pointerInput(enabled, onOpen) {
        val triggerDistance = 40.dp.toPx()
        var distance = 0f
        var opened = false
        detectDragGesturesAfterLongPress(
            onDragStart = {
                distance = 0f
                opened = false
            },
            onDrag = { change, amount ->
                change.consume()
                distance += amount.y
                if (!opened && distance <= -triggerDistance) {
                    opened = true
                    onOpen()
                }
            },
            onDragEnd = {
                distance = 0f
                opened = false
            },
            onDragCancel = {
                distance = 0f
                opened = false
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AddressBar(
    value: String,
    currentUrl: String,
    privateBrowsing: Boolean,
    collapsed: Boolean,
    canGoBack: Boolean,
    isTranslating: Boolean,
    isClearingCache: Boolean,
    translationEnabled: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onReload: () -> Unit,
    menuEntries: List<BrowserMenuEntry>,
    isCurrentPageBookmarked: Boolean,
    onMenuAction: (BrowserMenuAction) -> Unit,
    onTranslate: () -> Unit,
    onTranslationSettings: () -> Unit,
    onExpand: () -> Unit,
    onBack: () -> Unit,
    onPreviousTab: () -> Unit,
    onNextTab: () -> Unit,
) {
    var isEditing by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val isCompact = collapsed && !isEditing && currentUrl.isNotBlank()
    fun submitAddress() {
        isEditing = false
        onSubmit()
    }
    // The collapse is a cross-fade of two static layers; the animated value is only read in graphicsLayer lambdas.
    val collapse = animateFloatAsState(
        targetValue = if (isCompact) 1f else 0f,
        animationSpec = Motion.layoutSpring(),
        label = "chrome-collapse",
    )
    // Only changes at the ends of the animation, so branching on it does not recompose per frame.
    val fullyCollapsed by remember { derivedStateOf { collapse.value >= 0.999f } }
    val showCompact by remember { derivedStateOf { collapse.value > 0.001f } }
    val pillColor by animateColorAsState(
        targetValue = if (privateBrowsing) {
            Color(0xFF2C2C2E)
        } else if (isEditing) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        label = "address-color",
    )
    val outlineColor by animateColorAsState(
        targetValue = if (privateBrowsing) {
            Color.White.copy(alpha = if (isEditing) 0.42f else 0.2f)
        } else if (isEditing) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)
        },
        label = "address-outline",
    )
    val onStartPage = currentUrl.isBlank()
    // Back and translate circles share one surface family with the pill.
    val circleColor = if (onStartPage) {
        Color.Black.copy(alpha = 0.28f)
    } else if (privateBrowsing) {
        Color(0xFF2C2C2E)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val circleBorder = if (onStartPage || privateBrowsing) {
        Color.White.copy(alpha = 0.2f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)
    }
    val circleContent = if (onStartPage || privateBrowsing) {
        Color.White
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val swipeModifier = if (isEditing) {
        Modifier
    } else {
        Modifier.pointerInput(onPreviousTab, onNextTab) {
            var distance = 0f
            detectHorizontalDragGestures(
                onDragStart = { distance = 0f },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    distance += amount
                },
                onDragEnd = {
                    when {
                        distance > 72f -> onPreviousTab()
                        distance < -72f -> onNextTab()
                    }
                },
                onDragCancel = { distance = 0f },
            )
        }
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        if (!fullyCollapsed) Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    val p = collapse.value
                    alpha = 1f - p
                    scaleX = lerpFloat(1f, 0.66f, p)
                    scaleY = lerpFloat(1f, 0.75f, p)
                    transformOrigin = TransformOrigin(0.5f, 1f)
                }
                .padding(start = 10.dp, top = 7.dp, end = 10.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!isEditing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        modifier = Modifier.size(48.dp),
                        shape = CircleShape,
                        color = circleColor,
                        border = BorderStroke(0.75.dp, circleBorder),
                        shadowElevation = 3.dp,
                    ) {
                        IconButton(
                            onClick = onBack,
                            enabled = canGoBack && !isCompact,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_back_24),
                                contentDescription = "上一頁",
                                tint = circleContent.copy(alpha = if (canGoBack) 1f else 0.42f),
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                }
            }
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(if (isEditing) 52.dp else 48.dp)
                    .then(swipeModifier),
                shape = RoundedCornerShape(24.dp),
                color = pillColor,
                border = BorderStroke(0.75.dp, outlineColor),
                shadowElevation = if (isEditing) 2.dp else 3.dp,
            ) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .fillMaxSize()
                        .onFocusChanged { focusState ->
                            isEditing = focusState.isFocused
                            if (focusState.isFocused) onExpand()
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp && event.key == Key.Enter) {
                                submitAddress()
                                true
                            } else {
                                false
                            }
                        },
                    singleLine = true,
                    enabled = !isCompact,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = if (isEditing) {
                            if (privateBrowsing) Color.White else MaterialTheme.colorScheme.onSurface
                        } else {
                            Color.Transparent
                        },
                        textAlign = TextAlign.Start,
                    ),
                    cursorBrush = SolidColor(
                        if (privateBrowsing) Color.White else MaterialTheme.colorScheme.primary,
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Search,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { submitAddress() },
                        onGo = { submitAddress() },
                    ),
                    decorationBox = { innerTextField ->
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            when {
                                isEditing -> Icon(
                                    painter = painterResource(R.drawable.ic_search_24),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(start = 8.dp)
                                        .size(17.dp),
                                    tint = if (privateBrowsing) Color.White
                                    else MaterialTheme.colorScheme.primary,
                                )

                                else -> Box {
                                    IconButton(
                                        onClick = { menuExpanded = true },
                                        enabled = !isCompact,
                                        modifier = Modifier.size(40.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_more_24),
                                            contentDescription = "更多",
                                            modifier = Modifier.size(22.dp),
                                            tint = if (privateBrowsing) Color.White.copy(alpha = 0.82f)
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    BrowserMenu(
                                        expanded = menuExpanded,
                                        entries = menuEntries,
                                        isCurrentPageBookmarked = isCurrentPageBookmarked,
                                        onAction = onMenuAction,
                                        onDismiss = { menuExpanded = false },
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp),
                                contentAlignment = if (isEditing) {
                                    Alignment.CenterStart
                                } else {
                                    Alignment.Center
                                },
                            ) {
                                innerTextField()
                                if (!isEditing) {
                                    Text(
                                        text = safariAddressLabel(currentUrl),
                                        modifier = Modifier.fillMaxWidth(),
                                        color = if (privateBrowsing) Color.White
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                } else if (value.isBlank()) {
                                    Text(
                                        text = "搜尋或輸入網址",
                                        color = if (privateBrowsing) Color.White.copy(alpha = 0.58f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                            when {
                                isEditing && value.isNotBlank() -> IconButton(
                                    onClick = { onValueChange("") },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_close_24),
                                        contentDescription = "清除網址",
                                        modifier = Modifier.size(16.dp),
                                        tint = if (privateBrowsing) Color.White.copy(alpha = 0.7f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                currentUrl.isNotBlank() -> IconButton(
                                    onClick = onReload,
                                    enabled = !isCompact,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_refresh_24),
                                        contentDescription = "重新載入",
                                        modifier = Modifier.size(19.dp),
                                        tint = if (privateBrowsing) Color.White.copy(alpha = 0.82f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                else -> Spacer(Modifier.size(40.dp))
                            }
                        }
                    },
                )
            }

            run {
                val active = isTranslating || isClearingCache || translationEnabled
                val translationActionLabel = if (translationEnabled || isTranslating) {
                    "關閉自動翻譯"
                } else {
                    "翻譯目前頁面"
                }
                val translationColor by animateColorAsState(
                    targetValue = if (active) MaterialTheme.colorScheme.primary else circleColor,
                    label = "translation-action",
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        modifier = Modifier
                            .size(48.dp)
                            .semantics {
                                contentDescription = if (translationEnabled || isTranslating) {
                                    "關閉自動翻譯"
                                } else if (privateBrowsing) {
                                    "翻譯目前頁面；隱密瀏覽不寫入持久化翻譯快取"
                                } else {
                                    "翻譯目前頁面；長按或按住向上滑開啟翻譯設定"
                                }
                            }
                            .openTranslationSettingsOnSwipeUp(
                                enabled = !isClearingCache && !isCompact,
                                onOpen = onTranslationSettings,
                            )
                            .combinedClickable(
                                enabled = !isClearingCache && !isCompact,
                                role = Role.Button,
                                onClickLabel = translationActionLabel,
                                onLongClickLabel = "長按或按住向上滑開啟翻譯設定",
                                onLongClick = onTranslationSettings,
                                onClick = onTranslate,
                            ),
                        shape = CircleShape,
                        color = translationColor,
                        border = BorderStroke(
                            0.75.dp,
                            if (active) MaterialTheme.colorScheme.primary else circleBorder,
                        ),
                        shadowElevation = 3.dp,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            val glyphScale by animateFloatAsState(
                                targetValue = if (translationEnabled) 1.08f else 1f,
                                animationSpec = spring(stiffness = 580f),
                                label = "translation-glyph-scale",
                            )
                            Icon(
                                painter = painterResource(R.drawable.ic_translate_24),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(24.dp)
                                    .graphicsLayer(
                                        scaleX = glyphScale,
                                        scaleY = glyphScale,
                                    ),
                                tint = if (active) MaterialTheme.colorScheme.onPrimary else circleContent,
                            )
                            if (isTranslating || isClearingCache) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(48.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    trackColor = Color.Transparent,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (showCompact) {
            CompactAddressPill(
                label = safariAddressLabel(currentUrl),
                collapse = collapse,
                color = pillColor,
                outlineColor = outlineColor,
                contentColor = if (privateBrowsing) Color.White else MaterialTheme.colorScheme.onSurface,
                onExpand = onExpand,
                modifier = swipeModifier,
            )
        }
    }
}

private fun safariAddressLabel(url: String): String {
    if (url.isBlank()) return "搜尋或輸入網址"
    return runCatching { Uri.parse(url).host }
        .getOrNull()
        ?.removePrefix("www.")
        ?.takeIf(String::isNotBlank)
        ?: url
}

@Composable
private fun TranslationModeSelector(
    selected: TranslationDisplayMode,
    onSelected: (TranslationDisplayMode) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val options = listOf(
        TranslationDisplayMode.ORIGINAL to "原文",
        TranslationDisplayMode.BILINGUAL to "雙語",
        TranslationDisplayMode.TRANSLATION to "譯文",
    )
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(modifier = Modifier.padding(3.dp)) {
            options.forEach { (mode, label) ->
                val isSelected = mode == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primaryContainer
                            else Color.Transparent,
                        )
                        .selectable(
                            selected = isSelected,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { onSelected(mode) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                alpha = if (enabled) 1f else 0.5f,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserWorkspace(
    modifier: Modifier,
    state: NovelUiState,
    onBrowserChanged: (BrowserBinding?) -> Unit,
    restoreBrowserState: (String) -> Bundle?,
    saveBrowserState: (String, Bundle) -> Unit,
    viewModel: NovelViewModel,
    onBrowserReleased: (BrowserBinding) -> Unit,
    onBookmarkSelected: (String) -> Unit,
    onEditBookmarks: () -> Unit,
    onPageScroll: (scrollY: Int, oldScrollY: Int) -> Unit,
    onDownloadRequested: (WebDownloadRequest) -> Unit,
    onContextMenuRequested: (WebContextMenuTarget) -> Unit,
    onFailureAction: (FailureAction) -> Unit,
    onFailureDismissed: () -> Unit,
    onPageNoticeShown: (Long) -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                if (state.browsingMode == BrowsingMode.PRIVATE) Color(0xFF151516)
                else Color.White,
            ),
    ) {
        if (state.activeTabId.isNotBlank()) {
            key(state.browsingMode, state.activeTabId, state.browserInstance) {
                val originatingTabId = state.activeTabId
                val originatingInstance = state.browserInstance
                val originatingProfileName = state.webViewProfileName
                val pageAlpha = remember { Animatable(0f) }
                LaunchedEffect(Unit) { pageAlpha.animateTo(1f, tween(180)) }
                AndroidView(
                    factory = { context ->
                        var restoredRequestId: Long? = null
                        if (originatingProfileName != null) {
                            check(PrivateBrowsingProfile.prepare(originatingProfileName)) {
                                "隱密瀏覽資料設定檔建立失敗"
                            }
                        }
                        SecureNovelWebView(
                            context = context,
                            gateway = viewModel.pageGateway,
                            profileName = originatingProfileName,
                            callbacks = WebViewCallbacks(
                            onPageStarted = { url ->
                                viewModel.onPageStarted(
                                    originatingTabId,
                                    originatingInstance,
                                    url,
                                )
                            },
                            onPageFinished = { url, title ->
                                viewModel.onPageFinished(
                                    originatingTabId,
                                    originatingInstance,
                                    url,
                                    title,
                                )
                            },
                            onUrlChanged = { url, isReload ->
                                viewModel.onUrlChanged(
                                    originatingTabId,
                                    originatingInstance,
                                    url,
                                    isReload,
                                )
                            },
                            onTitleChanged = { title ->
                                viewModel.onTitleChanged(
                                    originatingTabId,
                                    originatingInstance,
                                    title,
                                )
                            },
                            onNavigationStateChanged = { canGoBack, canGoForward ->
                                viewModel.onNavigationStateChanged(
                                    originatingTabId,
                                    originatingInstance,
                                    canGoBack,
                                    canGoForward,
                                )
                            },
                            onProgress = { progress ->
                                viewModel.onPageProgress(
                                    originatingTabId,
                                    originatingInstance,
                                    progress,
                                )
                            },
                            onScroll = { scrollY, oldScrollY ->
                                onPageScroll(scrollY, oldScrollY)
                            },
                            onScrollIdle = {
                                viewModel.onWebViewScrollIdle(
                                    originatingTabId,
                                    originatingInstance,
                                )
                            },
                            onError = { message ->
                                viewModel.onWebError(
                                    originatingTabId,
                                    originatingInstance,
                                    message,
                                )
                            },
                            onRendererGone = {
                                viewModel.onRendererGone(
                                    originatingTabId,
                                    originatingInstance,
                                )
                            },
                            onDownloadRequested = onDownloadRequested,
                            onContextMenuRequested = onContextMenuRequested,
                            onFailedSegmentRetryRequested = {
                                viewModel.onFailedSegmentRetryRequested(
                                    originatingTabId,
                                    originatingInstance,
                                )
                            },
                        ),
                        ).also { created ->
                            restoreBrowserState(originatingTabId)?.let { saved ->
                                created.restoreState(saved)?.currentItem?.url?.let { restoredUrl ->
                                    restoredRequestId = state.navigationRequest
                                        ?.takeIf { request ->
                                            request.tabId == originatingTabId &&
                                                request.url == restoredUrl
                                        }
                                        ?.id
                                    viewModel.onWebViewStateRestored(
                                        originatingTabId,
                                        originatingInstance,
                                        restoredUrl,
                                    )
                                    viewModel.onNavigationStateChanged(
                                        originatingTabId,
                                        originatingInstance,
                                        created.canGoBack(),
                                        created.canGoForward(),
                                    )
                                }
                            }
                            onBrowserChanged(
                                BrowserBinding(
                                    tabId = originatingTabId,
                                    instance = originatingInstance,
                                    view = created,
                                    profileName = originatingProfileName,
                                    restoredRequestId = restoredRequestId,
                                ),
                            )
                        }
                    },
                    // Keep the WebView viewport stable while the floating chrome expands or
                    // collapses. Reserving bottom padding exposes the workspace background and
                    // forces Chromium to resize/reflow during a scroll gesture.
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = pageAlpha.value },
                    onRelease = { released ->
                        val saved = Bundle()
                        runCatching { released.saveState(saved) }
                            .getOrNull()
                            ?.let { saveBrowserState(originatingTabId, saved) }
                        released.dispose()
                        onBrowserReleased(
                            BrowserBinding(
                                tabId = originatingTabId,
                                instance = originatingInstance,
                                view = released,
                                profileName = originatingProfileName,
                            ),
                        )
                        viewModel.onWebViewReleased(originatingTabId, originatingInstance)
                    },
                )
            }
        }

        if (state.currentUrl.isBlank()) {
            StartPage(
                bookmarks = state.bookmarks,
                isPrivateBrowsing = state.browsingMode == BrowsingMode.PRIVATE,
                onBookmarkSelected = onBookmarkSelected,
                onEditBookmarks = onEditBookmarks,
            )
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            val pageProgress by animateFloatAsState(
                targetValue = (state.pageProgress / 100f).coerceIn(0f, 1f),
                animationSpec = tween(220),
                label = "page-progress",
            )
            AnimatedVisibility(
                visible = state.isPageLoading,
                enter = fadeIn(tween(80)),
                exit = fadeOut(tween(260)),
            ) {
                LinearProgressIndicator(
                    progress = { pageProgress.coerceAtLeast(0.06f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    trackColor = Color.Transparent,
                )
            }
            val lastFailure = remember { arrayOfNulls<TranslationFailure>(1) }
            state.failure?.let { lastFailure[0] = it }
            AnimatedVisibility(
                visible = state.failure != null,
                enter = slideInVertically(Motion.layoutSpring()) { -it } +
                    fadeIn(tween(Motion.FADE_IN_MILLIS)),
                exit = slideOutVertically(tween(Motion.FADE_OUT_MILLIS)) { -it / 2 } +
                    fadeOut(tween(Motion.FADE_OUT_MILLIS)),
            ) {
                lastFailure[0]?.let { failure ->
                    FailureCard(
                        failure = failure,
                        onAction = onFailureAction,
                        onDismiss = onFailureDismissed,
                    )
                }
            }
            // Keep the last notice so it can fade out after the state has cleared it.
            val lastNotice = remember { arrayOfNulls<PageNotice>(1) }
            state.pageNotice?.let { lastNotice[0] = it }
            AnimatedVisibility(
                visible = state.failure == null && state.pageNotice != null,
                enter = fadeIn(tween(Motion.FADE_IN_MILLIS)) +
                    slideInVertically(Motion.layoutSpring()) { -it / 2 } +
                    scaleIn(initialScale = 0.92f, animationSpec = Motion.quickSpring()),
                exit = fadeOut(tween(Motion.FADE_OUT_MILLIS)) +
                    scaleOut(targetScale = 0.96f, animationSpec = tween(Motion.FADE_OUT_MILLIS)),
            ) {
                lastNotice[0]?.let { notice ->
                    PageNoticePill(
                        notice = notice,
                        onShown = onPageNoticeShown,
                        modifier = if (shouldShowTranslationProgressIsland(state)) {
                            Modifier.padding(top = TRANSLATION_ISLAND_CLEARANCE)
                        } else {
                            Modifier
                        },
                    )
                }
            }
        }

    }
}

// 清出動態島（含進度條）：12.dp 上方偏移加上其高度，實機量測約 90.dp
private val TRANSLATION_ISLAND_CLEARANCE = 92.dp

@Composable
private fun TranslationProgressIsland(
    modifier: Modifier = Modifier,
    state: NovelUiState,
    localStats: LlamaStats?,
    onCancel: () -> Unit,
) {
    val hasProgress = state.isTranslating && state.totalInRun > 0
    val speedSuffix = localSpeedLabel(localStats)?.takeIf { state.isTranslating }?.let { "・$it" }.orEmpty()
    val progress = if (hasProgress) {
        state.completedInRun.coerceIn(0, state.totalInRun).toFloat() / state.totalInRun
    } else {
        0f
    }
    val retryNotice = state.retryNotice
    val progressLabel = when {
        retryNotice != null -> retryNoticeLabel(retryNotice)
        !state.isTranslating -> "目前區域完成，捲動時會繼續"
        hasProgress ->
            "已完成 ${state.completedInRun.coerceIn(0, state.totalInRun)} / ${state.totalInRun} 段$speedSuffix"
        else -> "正在擷取畫面內文字…"
    }

    AnimatedVisibility(
        visible = shouldShowTranslationProgressIsland(state),
        modifier = modifier,
        enter = fadeIn(animationSpec = tween(130)) +
            scaleIn(initialScale = 0.9f, animationSpec = spring(stiffness = 620f)) +
            slideInVertically(
                initialOffsetY = { height -> -height / 2 },
                animationSpec = tween(180, easing = FastOutSlowInEasing),
            ),
        exit = fadeOut(animationSpec = tween(100)) +
            scaleOut(targetScale = 0.94f, animationSpec = tween(120)) +
            slideOutVertically(
                targetOffsetY = { height -> -height / 3 },
                animationSpec = tween(120, easing = FastOutSlowInEasing),
            ),
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 380.dp)
                .fillMaxWidth(0.88f)
                .semantics {
                    contentDescription = when {
                        retryNotice != null -> "${retryNotice.title}，${retryNoticeLabel(retryNotice)}"
                        !state.isTranslating -> "自動翻譯已開啟"
                        hasProgress ->
                            "翻譯進度 ${state.completedInRun} / ${state.totalInRun}"
                        else -> "正在準備翻譯"
                    }
                },
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            shadowElevation = 10.dp,
        ) {
            Row(
                modifier = Modifier.padding(
                    start = 14.dp,
                    top = 10.dp,
                    end = 6.dp,
                    bottom = 10.dp,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.isTranslating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "✓",
                            color = MaterialTheme.colorScheme.onPrimary,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = retryNotice?.title ?: if (state.isTranslating) "翻譯中" else "自動翻譯已開啟",
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = progressLabel,
                        color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.72f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    if (hasProgress && retryNotice == null) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .height(3.dp)
                                .clip(CircleShape),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.inverseOnSurface.copy(
                                alpha = 0.16f,
                            ),
                        )
                    }
                }
                TextButton(
                    onClick = onCancel,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    ),
                    modifier = Modifier.semantics { contentDescription = "取消翻譯" },
                ) {
                    Text("取消", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** Live on-device speed for the progress island; null when no local generation has reported yet. */
internal fun localSpeedLabel(stats: LlamaStats?): String? = when {
    stats == null -> null
    stats.genTokens == 0 -> "讀取中"
    else -> String.format(Locale.US, "%.1f tok/s", stats.genTokensPerSec)
}

internal fun shouldShowTranslationProgressIsland(state: NovelUiState): Boolean =
    state.failure == null && state.isTranslating

@Composable
private fun StartPage(
    bookmarks: List<BookmarkUi>,
    isPrivateBrowsing: Boolean,
    onBookmarkSelected: (String) -> Unit,
    onEditBookmarks: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        SafariWallpaper(modifier = Modifier.fillMaxSize())
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (isPrivateBrowsing) 0.5f else 0.12f)),
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 24.dp,
                top = 42.dp,
                end = 24.dp,
                bottom = 132.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (isPrivateBrowsing) "隱密瀏覽" else "喜好項目",
                        modifier = Modifier.weight(1f),
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 26.sp),
                        fontWeight = FontWeight.Bold,
                    )
                    Icon(
                        painter = painterResource(
                            if (isPrivateBrowsing) R.drawable.ic_lock_24
                            else R.drawable.ic_person_24,
                        ),
                        contentDescription = if (isPrivateBrowsing) "隱密瀏覽已開啟" else "個人喜好項目",
                        modifier = Modifier.size(24.dp),
                        tint = Color.White.copy(alpha = 0.92f),
                    )
                }
            }
            if (isPrivateBrowsing) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.Black.copy(alpha = 0.3f),
                        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.24f)),
                        shadowElevation = 2.dp,
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Text(
                                text = "獨立的瀏覽資料",
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "隱密分頁僅保留在記憶體，Cookie 與網站儲存空間和開放瀏覽分離；關閉最後一個隱密分頁後會清除。",
                                modifier = Modifier.padding(top = 5.dp),
                                color = Color.White.copy(alpha = 0.76f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "網站、網路服務商或管理此裝置的人仍可能看到你的活動。",
                                modifier = Modifier.padding(top = 9.dp),
                                color = Color.White.copy(alpha = 0.58f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            } else if (bookmarks.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = Color.White.copy(alpha = 0.16f),
                        border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.24f)),
                        shadowElevation = 2.dp,
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Text(
                                text = "加入第一個喜好項目",
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "開啟網站後，點按下方書籤按鈕即可加入。",
                                modifier = Modifier.padding(top = 4.dp),
                                color = Color.White.copy(alpha = 0.74f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            } else {
                items(bookmarks.take(8).chunked(4)) { rowBookmarks ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        rowBookmarks.forEach { bookmark ->
                            SafariFavorite(
                                bookmark = bookmark,
                                modifier = Modifier.weight(1f),
                                onClick = { onBookmarkSelected(bookmark.id) },
                            )
                        }
                        repeat(4 - rowBookmarks.size) {
                            Spacer(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(0.82f),
                            )
                        }
                    }
                }
            }
            if (!isPrivateBrowsing) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            modifier = Modifier.clickable(
                                role = Role.Button,
                                onClick = onEditBookmarks,
                            ),
                            shape = RoundedCornerShape(22.dp),
                            color = Color.White.copy(alpha = 0.18f),
                            border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.28f)),
                            shadowElevation = 3.dp,
                        ) {
                            Text(
                                text = "編輯",
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
            item {
                Text(
                    text = if (isPrivateBrowsing) {
                        "在下方搜尋；向上滑動工具列可切回開放瀏覽。"
                    } else {
                        "在下方搜尋，或向上滑動工具列查看所有分頁。"
                    },
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.White.copy(alpha = 0.68f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun SafariWallpaper(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFFB9D7E8),
                    Color(0xFF86A8C5),
                    Color(0xFF2F5277),
                    Color(0xFF0A233E),
                ),
            ),
        )

        val rightLight = Path().apply {
            moveTo(size.width * 0.43f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width, size.height * 0.64f)
            lineTo(size.width * 0.72f, size.height * 0.42f)
            close()
        }
        drawPath(rightLight, Color(0xFFA9D7E8).copy(alpha = 0.72f))

        val leftMountain = Path().apply {
            moveTo(0f, size.height * 0.18f)
            lineTo(size.width * 0.34f, size.height * 0.46f)
            lineTo(size.width * 0.58f, size.height * 0.77f)
            lineTo(size.width * 0.42f, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(leftMountain, Color(0xFF163E67).copy(alpha = 0.9f))

        val middleRidge = Path().apply {
            moveTo(size.width * 0.26f, size.height)
            lineTo(size.width * 0.56f, size.height * 0.39f)
            lineTo(size.width * 0.79f, size.height * 0.62f)
            lineTo(size.width, size.height * 0.48f)
            lineTo(size.width, size.height)
            close()
        }
        drawPath(middleRidge, Color(0xFF71859A).copy(alpha = 0.88f))

        val frontRidge = Path().apply {
            moveTo(0f, size.height)
            lineTo(size.width * 0.45f, size.height * 0.69f)
            lineTo(size.width * 0.7f, size.height * 0.9f)
            lineTo(size.width, size.height * 0.76f)
            lineTo(size.width, size.height)
            close()
        }
        drawPath(frontRidge, Color(0xFF0B3155).copy(alpha = 0.82f))
    }
}

@Composable
private fun SafariFavorite(
    bookmark: BookmarkUi,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val title = bookmark.title.ifBlank { safariAddressLabel(bookmark.url) }
    Box(
        modifier = modifier
            .aspectRatio(0.82f)
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 3.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Surface(
                modifier = Modifier.size(58.dp),
                shape = RoundedCornerShape(15.dp),
                color = Color.White.copy(alpha = 0.94f),
                shadowElevation = 4.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = title.trim().firstOrNull()?.uppercase() ?: "宇",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
            }
            Text(
                text = title,
                modifier = Modifier.padding(top = 7.dp),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebContentContextMenu(
    target: WebContextMenuTarget,
    onDismiss: () -> Unit,
    onOpenLink: (String) -> Unit,
    onOpenLinkInNewTab: (String) -> Unit,
    onCopyLink: (String) -> Unit,
    onCopyLinkText: (String) -> Unit,
    onCopyImageUrl: (String) -> Unit,
    onCopyImage: () -> Unit,
    onDownloadImage: (String) -> Unit,
    onDownloadLink: (String) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = target.linkText
                    ?.takeIf(String::isNotBlank)
                    ?: target.linkUrl
                    ?: target.imageUrl
                    ?: "網頁項目",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            target.imageUrl?.let { imageUrl ->
                ContextMenuAction("複製圖片") { onCopyImage() }
                ContextMenuAction("下載圖片") { onDownloadImage(imageUrl) }
                ContextMenuAction("複製圖片網址") {
                    onCopyImageUrl(imageUrl)
                    onDismiss()
                }
            }
            target.linkUrl?.let { linkUrl ->
                ContextMenuAction("開啟連結") { onOpenLink(linkUrl) }
                ContextMenuAction("在新分頁開啟") { onOpenLinkInNewTab(linkUrl) }
                ContextMenuAction("複製連結") {
                    onCopyLink(linkUrl)
                    onDismiss()
                }
                val linkText = target.linkText?.takeIf(String::isNotBlank) ?: linkUrl
                ContextMenuAction("複製連結文字") {
                    onCopyLinkText(linkText)
                    onDismiss()
                }
                ContextMenuAction("下載連結") { onDownloadLink(linkUrl) }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun ContextMenuAction(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Start,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadsSheet(
    manager: BrowserDownloadManager,
    onDismiss: () -> Unit,
    onError: (Throwable) -> Unit,
) {
    var downloads by remember { mutableStateOf<List<BrowserDownload>>(emptyList()) }
    var refreshGeneration by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(manager, refreshGeneration) {
        while (true) {
            runCatching { withContext(Dispatchers.IO) { manager.queryDownloads() } }
                .onSuccess {
                    downloads = it
                    loadError = null
                }
                .onFailure { loadError = it.message ?: "讀取下載項目失敗" }
            delay(DOWNLOAD_REFRESH_INTERVAL_MILLIS)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "下載管理",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(
                    onClick = {
                        manager.openSystemDownloads().onFailure(onError)
                    },
                ) {
                    Text("系統下載")
                }
            }
            loadError?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (downloads.isEmpty() && loadError == null) {
                Text(
                    text = "目前沒有下載項目",
                    modifier = Modifier.padding(vertical = 28.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(downloads, key = BrowserDownload::id) { download ->
                        DownloadRow(
                            download = download,
                            onOpen = {
                                manager.open(download.id).onFailure(onError)
                            },
                            onRemove = {
                                coroutineScope.launch {
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            check(manager.remove(download.id)) {
                                                "下載項目已不存在"
                                            }
                                        }
                                    }.onFailure(onError)
                                    refreshGeneration += 1
                                }
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DownloadRow(
    download: BrowserDownload,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = download.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            val progress = download.totalBytes
                .takeIf { it > 0 }
                ?.let { download.downloadedBytes.toFloat() / it.toFloat() }
                ?.coerceIn(0f, 1f)
            if (progress != null && download.status in setOf(
                    BrowserDownloadStatus.PENDING,
                    BrowserDownloadStatus.RUNNING,
                    BrowserDownloadStatus.PAUSED,
                )
            ) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 9.dp)
                        .height(3.dp)
                        .clip(CircleShape),
                )
            }
            Text(
                text = downloadStatusLabel(download),
                modifier = Modifier.padding(top = 6.dp),
                color = if (download.status == BrowserDownloadStatus.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (download.status == BrowserDownloadStatus.COMPLETE) {
                    TextButton(onClick = onOpen) { Text("開啟") }
                }
                TextButton(onClick = onRemove) {
                    Text(
                        if (download.status in setOf(
                                BrowserDownloadStatus.PENDING,
                                BrowserDownloadStatus.RUNNING,
                                BrowserDownloadStatus.PAUSED,
                            )
                        ) {
                            "取消"
                        } else {
                            "刪除"
                        },
                    )
                }
            }
        }
    }
}

private fun downloadStatusLabel(download: BrowserDownload): String {
    val transferred = formatByteCount(download.downloadedBytes)
    val size = download.totalBytes.takeIf { it > 0 }?.let(::formatByteCount)
    return when (download.status) {
        BrowserDownloadStatus.PENDING -> "等待下載${size?.let { " · $transferred / $it" }.orEmpty()}"
        BrowserDownloadStatus.RUNNING -> "下載中${size?.let { " · $transferred / $it" } ?: " · $transferred"}"
        BrowserDownloadStatus.PAUSED -> "已暫停${size?.let { " · $transferred / $it" }.orEmpty()}"
        BrowserDownloadStatus.COMPLETE -> "已完成${size?.let { " · $it" }.orEmpty()}"
        BrowserDownloadStatus.FAILED -> "下載失敗（代碼 ${download.reason}）"
    }
}

private fun formatByteCount(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private const val DOWNLOAD_REFRESH_INTERVAL_MILLIS = 1_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CookieManagerSheet(
    browser: SecureNovelWebView,
    currentUrl: String,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var summary by remember(browser) { mutableStateOf(browser.currentCookieSummary()) }
    var statusMessage by remember(browser, currentUrl) { mutableStateOf<String?>(null) }
    var clearingData by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var refreshToken by remember { mutableIntStateOf(0) }

    fun refreshSummary() {
        summary = browser.currentCookieSummary()
    }

    fun applyClearResult(result: CookieClearResult, reload: Boolean) {
        clearingData = false
        statusMessage = when {
            result.success && result.complete -> "已清除網站資料。"
            result.success -> result.message ?: "已以相容模式清除資料。"
            else -> result.message ?: "清除網站資料時發生問題。"
        }
        refreshToken += 1
        if (result.success && reload) browser.reloadCurrentPage()
    }

    LaunchedEffect(browser, currentUrl, refreshToken) {
        refreshSummary()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        color = if (summary.privateBrowsing) Color(0xFF2C2C2E)
                        else MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cookie_24),
                            contentDescription = null,
                            modifier = Modifier.padding(10.dp),
                            tint = if (summary.privateBrowsing) Color.White
                            else MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Column(modifier = Modifier.padding(start = 12.dp)) {
                        Text("Cookie 與網站資料", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = summary.site ?: safariAddressLabel(currentUrl),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            item {
                Text(
                    text = if (summary.privateBrowsing) {
                        "這個隱密工作階段使用獨立資料容器；第三方 Cookie 保持關閉。"
                    } else {
                        "開放瀏覽已支援網站的 Cookie 同意頁與登入流程。若同意頁沒有出現，可清除此網站資料後重新載入。"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                CookiePreferenceRow(
                    title = "允許網站 Cookie",
                    description = "讓網站保存登入狀態與 Cookie 同意選擇。",
                    checked = summary.firstPartyCookiesEnabled,
                    onCheckedChange = { enabled ->
                        summary = browser.setFirstPartyCookiesEnabled(enabled)
                        statusMessage = if (enabled) "已允許網站 Cookie，正在重新載入。" else "已封鎖網站 Cookie。"
                        browser.reloadCurrentPage()
                    },
                )
            }
            item {
                CookiePreferenceRow(
                    title = "允許第三方 Cookie",
                    description = if (summary.privateBrowsing) {
                        "隱密瀏覽固定關閉第三方 Cookie。"
                    } else {
                        "部分 Cookie 同意服務與嵌入內容需要這項設定；會套用到開放瀏覽分頁。"
                    },
                    checked = summary.thirdPartyCookiesEnabled,
                    enabled = !summary.privateBrowsing,
                    onCheckedChange = { enabled ->
                        summary = browser.setThirdPartyCookiesEnabled(enabled)
                        statusMessage = if (enabled) "已允許第三方 Cookie，正在重新載入。" else "已封鎖第三方 Cookie。"
                        browser.reloadCurrentPage()
                    },
                )
            }
            item { HorizontalDivider() }
            item {
                Text(
                    text = "此網站目前可傳送 ${summary.cookieCount} 個 Cookie",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (summary.cookieNames.isEmpty()) {
                        "尚未讀到 Cookie 名稱。"
                    } else {
                        buildString {
                            append(summary.cookieNames.joinToString(separator = " · "))
                            if (summary.cookieCount > summary.cookieNames.size) {
                                append(" · 另有 ${summary.cookieCount - summary.cookieNames.size} 個")
                            }
                        }
                    },
                    modifier = Modifier.padding(top = 5.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            statusMessage?.let { message ->
                item {
                    Text(
                        text = message,
                        color = if (message.startsWith("已")) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            item {
                OutlinedButton(
                    onClick = {
                        clearingData = true
                        browser.clearCurrentSiteData { result ->
                            applyClearResult(result, reload = true)
                        }
                    },
                    enabled = !clearingData && summary.site != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (clearingData) "正在清除…" else "清除此網站資料並重新載入")
                }
                if (!summary.supportsCompleteDataClearing) {
                    Text(
                        text = "目前的 Android System WebView 會以相容模式清除資料；不同網域或路徑的 Cookie、快取與服務工作者資料可能仍需使用下方全部清除。",
                        modifier = Modifier.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            item {
                TextButton(
                    onClick = { confirmClearAll = true },
                    enabled = !clearingData,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("清除此瀏覽模式的所有 Cookie 與網站資料")
                }
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("清除所有 Cookie 與網站資料？") },
            text = {
                Text(
                    if (summary.privateBrowsing) {
                        "這會清除目前隱密工作階段的所有 Cookie、網站儲存空間與快取。"
                    } else {
                        "這會清除開放瀏覽的所有 Cookie、網站儲存空間與快取，並讓網站重新要求 Cookie 同意。"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearAll = false
                        clearingData = true
                        browser.clearAllSiteData { result ->
                            applyClearResult(result, reload = true)
                        }
                    },
                ) { Text("清除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun CookiePreferenceRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = description,
                modifier = Modifier.padding(top = 3.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.58f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranslationSettingsSheet(
    state: NovelUiState,
    localModelViewModel: LocalModelViewModel,
    appUpdateViewModel: AppUpdateViewModel,
    onDismiss: () -> Unit,
    onProviderChanged: (TranslationProvider) -> Unit,
    onModelChanged: (String) -> Unit,
    onManualModelChanged: (String) -> Unit,
    onRemoveSavedModel: (String) -> Unit,
    onSourceLanguageChanged: (String) -> Unit,
    onTargetLanguageChanged: (String) -> Unit,
    onNovelTerminologyMemoryEnabledChanged: (Boolean) -> Unit,
    onDisplayModeChanged: (TranslationDisplayMode) -> Unit,
    onServerUrlChanged: (String) -> Unit,
    onTokenChanged: (String) -> Unit,
    onProviderApiKeyChanged: (String) -> Unit,
    onSave: () -> Unit,
    onRequestClearCache: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isDirectApi = state.translationProvider == TranslationProvider.OPENAI_COMPATIBLE
    // A remote provider without an address cannot work, so its setup fields stay visible.
    val needsConnectionSetup = state.translationProvider != TranslationProvider.ON_DEVICE &&
        state.requestBaseUrl.isBlank()
    var connectionExpanded by remember {
        mutableStateOf(state.translationProvider.usesGatewayProvider || needsConnectionSetup)
    }
    // Open (never auto-close) the fields when a provider switch needs setup, so they stay put while typing.
    LaunchedEffect(needsConnectionSetup) {
        if (needsConnectionSetup) connectionExpanded = true
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp,
                end = 20.dp,
                bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text("翻譯設定", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = "設定會套用到之後的翻譯與快取。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                SettingPicker(
                    label = "翻譯方式",
                    value = state.translationProvider.name,
                    options = TranslationProvider.entries.map(TranslationProvider::name),
                    optionLabel = { value ->
                        providerLabel(TranslationProvider.fromStored(value))
                    },
                    onSelected = { value ->
                        onProviderChanged(TranslationProvider.fromStored(value))
                    },
                )
            }
            if (state.translationProvider.usesCloudProvider) {
                item {
                    OutlinedTextField(
                        value = state.providerApiKeyDraft,
                        onValueChange = onProviderApiKeyChanged,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("${providerLabel(state.translationProvider)} API 金鑰") },
                        supportingText = {
                            Text(
                                if (state.translationProvider in state.configuredCloudProviders) {
                                    "伺服器已有加密保存的金鑰；留空可保留原值，輸入可更新。"
                                } else {
                                    "輸入後會傳給翻譯伺服器加密保存，不會存進手機或小說網頁。"
                                },
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }
            if (state.translationProvider == TranslationProvider.ON_DEVICE) {
                item { LocalModelSettingsSection(localModelViewModel) }
            }
            item {
                if (state.translationProvider != TranslationProvider.ON_DEVICE) {
                    TranslationModelSetting(
                        provider = state.translationProvider,
                        value = state.modelName,
                        availableModels = state.availableModels,
                        savedModelNames = state.savedModelNames[state.translationProvider].orEmpty(),
                        loading = state.isModelListLoading,
                        onSelected = onModelChanged,
                        onManualModelChanged = onManualModelChanged,
                        onRemoveSavedModel = onRemoveSavedModel,
                    )
                }
                state.translationSettingsError?.let { error ->
                    Text(
                        text = error,
                        modifier = Modifier.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            item {
                SettingPicker(
                    label = "來源語言",
                    value = state.sourceLanguage,
                    options = SOURCE_LANGUAGES.map(LanguageOption::code),
                    optionLabel = { code -> languageLabel(code, SOURCE_LANGUAGES) },
                    onSelected = onSourceLanguageChanged,
                )
            }
            item {
                SettingPicker(
                    label = "目標語言",
                    value = state.targetLanguage,
                    options = TARGET_LANGUAGES.map(LanguageOption::code),
                    optionLabel = { code -> languageLabel(code, TARGET_LANGUAGES) },
                    onSelected = onTargetLanguageChanged,
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("小說名詞記憶", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = if (state.novelTerminologyMemoryEnabled) {
                                "跨章節套用並累積小說的人名與專有名詞。"
                            } else {
                                "停止跨章節套用與累積小說名詞；既有名詞不會刪除。"
                            },
                            modifier = Modifier.padding(top = 3.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = state.novelTerminologyMemoryEnabled,
                        onCheckedChange = onNovelTerminologyMemoryEnabledChanged,
                        enabled = !state.isTranslationSettingsSaving,
                    )
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("顯示模式", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "選擇網頁要顯示原文、雙語對照或僅顯示譯文。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TranslationModeSelector(
                        selected = state.displayMode,
                        onSelected = onDisplayModeChanged,
                        enabled = !state.isTranslationSettingsSaving,
                    )
                }
            }
            item { HorizontalDivider() }
            if (state.translationProvider != TranslationProvider.ON_DEVICE) {
                item {
                    TextButton(onClick = { connectionExpanded = !connectionExpanded }) {
                        val label = "伺服器連線與快取"
                        Text(if (connectionExpanded) "收合$label" else label)
                    }
                }
                if (connectionExpanded) {
                    item {
                        OutlinedTextField(
                            value = state.requestBaseUrl,
                            onValueChange = onServerUrlChanged,
                            modifier = Modifier.fillMaxWidth(),
                            label = {
                                Text(
                                    if (isDirectApi) "API Base URL" else "翻譯伺服器 URL",
                                )
                            },
                            placeholder = {
                                Text(if (isDirectApi) "https://api.example.com/v1" else "https://<your-host>.ts.net/")
                            },
                            supportingText = {
                                Text(
                                    when {
                                        needsConnectionSetup && !isDirectApi ->
                                            "尚未設定翻譯伺服器：請先依 README 架設伺服器，再輸入它的 Tailscale Serve HTTPS 位址。"
                                        isDirectApi ->
                                            "手機直接呼叫 OpenAI 相容 API，例如 https://example.com/v1（可省略 /v1）。"
                                        state.translationProvider == TranslationProvider.CHATGPT_WEB ->
                                            "ChatGPT Web 會由翻譯伺服器連到同機的本機 Browser Bridge。"
                                        state.translationProvider.usesCloudProvider ->
                                            "雲端 API 會由這台伺服器代理；連線經 Tailscale Serve HTTPS。"
                                        else ->
                                            "手機與翻譯主機需加入同一個 tailnet，並使用 MagicDNS HTTPS 位址。"
                                    },
                                )
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                    }
                    item {
                        OutlinedTextField(
                            value = state.requestApiToken,
                            onValueChange = onTokenChanged,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(if (isDirectApi) "API 金鑰" else "翻譯伺服器 Token") },
                            supportingText = {
                                if (isDirectApi) {
                                    Text("以 Authorization: Bearer 直接傳給上方 API；只存在手機（未加密），不會傳給翻譯伺服器。")
                                } else if (state.translationProvider.usesGatewayProvider) {
                                    Text("遠端 Provider 必填；此 Token 與 Provider 登入或 API 金鑰分開。")
                                }
                            },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        )
                    }
                    item {
                        OutlinedButton(
                            onClick = onRequestClearCache,
                            enabled = !state.isClearingCache,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.isClearingCache) "正在清除快取…" else "清除翻譯快取")
                        }
                    }
                }
            }
            item {
                Button(
                    onClick = onSave,
                    enabled = !state.isTranslationSettingsSaving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    if (state.isTranslationSettingsSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("儲存中…")
                    } else {
                        Text("儲存設定")
                    }
                }
            }
            item { HorizontalDivider() }
            item { AppUpdateSettingsSection(appUpdateViewModel) }
        }
    }
}

private fun providerLabel(provider: TranslationProvider): String = when (provider) {
    TranslationProvider.ON_DEVICE -> "手機本地模型"
    TranslationProvider.LOCAL_SERVER -> "本機翻譯伺服器"
    TranslationProvider.GEMINI -> "Gemini API"
    TranslationProvider.OPENAI -> "OpenAI GPT API"
    TranslationProvider.GROK -> "xAI Grok API"
    TranslationProvider.OPENROUTER -> "OpenRouter API"
    TranslationProvider.CHATGPT_WEB -> "ChatGPT Web"
    TranslationProvider.OPENAI_COMPATIBLE -> "OpenAI 相容 API（直連）"
}

@Composable
private fun TranslationModelSetting(
    provider: TranslationProvider,
    value: String,
    availableModels: List<String>,
    savedModelNames: List<String>,
    loading: Boolean,
    onSelected: (String) -> Unit,
    onManualModelChanged: (String) -> Unit,
    onRemoveSavedModel: (String) -> Unit,
) {
    if (!provider.usesCloudProvider) {
        SettingPicker(
            label = "翻譯模型",
            value = value,
            options = availableModels.ifEmpty { listOf(value) },
            loading = loading,
            onSelected = onSelected,
        )
        return
    }

    var catalogExpanded by remember(provider) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "翻譯模型",
            modifier = Modifier.padding(start = 2.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
        )
        OutlinedTextField(
            value = value,
            onValueChange = onManualModelChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("模型名稱") },
            placeholder = {
                Text(
                    if (provider == TranslationProvider.OPENROUTER) {
                        "例如 anthropic/claude-sonnet-4.6"
                    } else {
                        provider.defaultModel
                    },
                )
            },
            supportingText = {
                Text(
                    if (provider == TranslationProvider.OPENROUTER) {
                        "OpenRouter 模型過多，請手動輸入模型 ID；儲存後會加入下方清單。"
                    } else {
                        "可直接輸入模型名稱；儲存後會加入下方清單。"
                    },
                )
            },
            singleLine = true,
        )
        if (provider.supportsModelCatalog) {
            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { if (!loading) catalogExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (loading) "正在取得可用模型…" else "從可用模型選擇",
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text("⌄", fontSize = 18.sp)
                    }
                }
                DropdownMenu(
                    expanded = catalogExpanded,
                    onDismissRequest = { catalogExpanded = false },
                ) {
                    availableModels.distinct().forEach { model ->
                        DropdownMenuItem(
                            text = { Text(model) },
                            onClick = {
                                catalogExpanded = false
                                onSelected(model)
                            },
                        )
                    }
                }
            }
        }
        if (savedModelNames.isNotEmpty()) {
            Text(
                text = "已儲存模型",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
            savedModelNames.forEach { model ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { onSelected(model) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = model,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Start,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { onRemoveSavedModel(model) },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_delete_24),
                            contentDescription = "刪除已儲存模型 $model",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingPicker(
    label: String,
    value: String,
    options: List<String>,
    loading: Boolean = false,
    optionLabel: (String) -> String = { it },
    onSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(
            text = label,
            modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { if (!loading) expanded = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Text(
                    text = if (loading) "正在取得模型…" else optionLabel(value),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text("⌄", fontSize = 18.sp)
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                options.distinct().forEach { option ->
                    DropdownMenuItem(
                        text = { Text(optionLabel(option)) },
                        onClick = {
                            expanded = false
                            onSelected(option)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SafariTabsOverview(
    tabs: List<BrowserTabUi>,
    thumbnails: Map<String, ImageBitmap>,
    activeTabId: String,
    browsingMode: BrowsingMode,
    privateBrowsingSupported: Boolean,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onNewTab: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onBrowsingModeSelected: (BrowsingMode) -> Unit,
) {
    var searchVisible by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val visibleTabs = remember(tabs, query) {
        val normalized = query.trim()
        if (normalized.isBlank()) {
            tabs
        } else {
            tabs.filter { tab ->
                tab.title.contains(normalized, ignoreCase = true) ||
                    tab.url.contains(normalized, ignoreCase = true)
            }
        }
    }
    val chromeColor = Color(0xFF2A2A2C).copy(alpha = 0.94f)
    val accentColor = if (browsingMode == BrowsingMode.PRIVATE) {
        Color(0xFFBF5AF2)
    } else {
        Color(0xFF0A84FF)
    }

    LaunchedEffect(browsingMode) {
        query = ""
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF151516),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SafariOverviewCircleButton(
                        icon = if (browsingMode == BrowsingMode.PRIVATE) {
                            R.drawable.ic_lock_24
                        } else {
                            R.drawable.ic_more_24
                        },
                        description = if (browsingMode == BrowsingMode.PRIVATE) {
                            "隱密瀏覽不顯示書籤"
                        } else {
                            "更多與書籤"
                        },
                        containerColor = chromeColor,
                        enabled = browsingMode == BrowsingMode.OPEN,
                        onClick = onOpenBookmarks,
                    )
                    Text(
                        text = if (browsingMode == BrowsingMode.PRIVATE) {
                            "${tabs.size} 個隱密分頁"
                        } else {
                            "${tabs.size} 個分頁"
                        },
                        color = Color.White.copy(alpha = 0.82f),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    SafariOverviewCircleButton(
                        icon = if (searchVisible) R.drawable.ic_close_24 else R.drawable.ic_search_24,
                        description = if (searchVisible) "關閉分頁搜尋" else "搜尋分頁",
                        containerColor = chromeColor,
                        onClick = {
                            searchVisible = !searchVisible
                            if (!searchVisible) query = ""
                        },
                    )
                }

                AnimatedVisibility(visible = searchVisible) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .height(44.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = chromeColor,
                    ) {
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 14.dp),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                            cursorBrush = SolidColor(Color(0xFF0A84FF)),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            decorationBox = { innerTextField ->
                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_search_24),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = Color.White.copy(alpha = 0.58f),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(start = 8.dp),
                                    ) {
                                        innerTextField()
                                        if (query.isBlank()) {
                                            Text(
                                                text = "搜尋分頁",
                                                color = Color.White.copy(alpha = 0.5f),
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    }
                }

                LazyVerticalGrid(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        top = 10.dp,
                        end = 16.dp,
                        bottom = 102.dp,
                    ),
                ) {
                    gridItems(visibleTabs, key = BrowserTabUi::id) { tab ->
                        SafariTabCard(
                            modifier = Modifier.animateItem(),
                            tab = tab,
                            thumbnail = thumbnails[tab.id],
                            selected = tab.id == activeTabId,
                            privateBrowsing = browsingMode == BrowsingMode.PRIVATE,
                            onSelect = { onSelect(tab.id) },
                            onClose = { onClose(tab.id) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SafariOverviewCircleButton(
                    icon = R.drawable.ic_add_24,
                    description = "新增分頁",
                    containerColor = chromeColor,
                    onClick = onNewTab,
                )
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = chromeColor,
                    border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.08f)),
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        SafariBrowsingModeSegment(
                            label = "隱密瀏覽",
                            selected = browsingMode == BrowsingMode.PRIVATE,
                            enabled = privateBrowsingSupported,
                            onClick = { onBrowsingModeSelected(BrowsingMode.PRIVATE) },
                        )
                        SafariBrowsingModeSegment(
                            label = "開放瀏覽",
                            selected = browsingMode == BrowsingMode.OPEN,
                            enabled = true,
                            onClick = { onBrowsingModeSelected(BrowsingMode.OPEN) },
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                SafariOverviewCircleButton(
                    icon = R.drawable.ic_done_24,
                    description = "完成",
                    containerColor = accentColor,
                    onClick = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun SafariOverviewCircleButton(
    @DrawableRes icon: Int,
    description: String,
    containerColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.size(48.dp),
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.1f)),
        shadowElevation = 4.dp,
    ) {
        IconButton(onClick = onClick, enabled = enabled) {
            Icon(
                painter = painterResource(icon),
                contentDescription = description,
                modifier = Modifier.size(22.dp),
                tint = Color.White.copy(alpha = if (enabled) 1f else 0.42f),
            )
        }
    }
}

@Composable
private fun SafariBrowsingModeSegment(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.selectable(
            selected = selected,
            enabled = enabled,
            role = Role.Tab,
            onClick = onClick,
        ),
        shape = RoundedCornerShape(18.dp),
        color = if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            color = Color.White.copy(
                alpha = when {
                    !enabled -> 0.32f
                    selected -> 1f
                    else -> 0.68f
                },
            ),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun SafariTabCard(
    modifier: Modifier = Modifier,
    tab: BrowserTabUi,
    thumbnail: ImageBitmap?,
    selected: Boolean,
    privateBrowsing: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val displayTitle = tab.title.ifBlank { "新分頁" }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = Motion.quickSpring(),
        label = "tab-card-press",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(RoundedCornerShape(16.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Tab,
                onClick = onSelect,
            ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.66f)
                .border(
                    width = if (selected) 2.dp else 0.75.dp,
                    color = if (selected) {
                        if (privateBrowsing) Color(0xFFBF5AF2) else Color(0xFF0A84FF)
                    } else {
                        Color.White.copy(alpha = 0.18f)
                    },
                    shape = shape,
                ),
            shape = shape,
            color = Color.White,
            shadowElevation = if (selected) 5.dp else 2.dp,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (tab.url.isBlank()) {
                    SafariWallpaper(modifier = Modifier.fillMaxSize())
                    Text(
                        text = if (privateBrowsing) "隱密瀏覽" else "喜好項目",
                        modifier = Modifier.padding(start = 12.dp, top = 14.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                } else if (thumbnail != null) {
                    Image(
                        bitmap = thumbnail,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFFF3F3F5)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(24.dp)
                                .background(Color(0xFFE3E3E7)),
                        )
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Surface(
                                modifier = Modifier.size(40.dp),
                                shape = RoundedCornerShape(11.dp),
                                color = Color(0xFF0A84FF),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = displayTitle.trim().firstOrNull()?.uppercase() ?: "宇",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            repeat(6) { index ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(if (index % 3 == 2) 0.66f else 1f)
                                        .height(if (index == 0) 7.dp else 5.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (index == 0) Color(0xFF8B8B92)
                                            else Color(0xFFC9C9CE),
                                        ),
                                )
                            }
                        }
                    }
                }
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp),
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.72f),
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_close_24),
                            contentDescription = "關閉 $displayTitle",
                            modifier = Modifier.size(15.dp),
                            tint = Color.White,
                        )
                    }
                }
            }
        }
        Text(
            text = displayTitle,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp, end = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = Color.White,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = safariAddressLabel(tab.url),
            modifier = Modifier.padding(start = 4.dp, top = 1.dp, end = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = Color.White.copy(alpha = 0.52f),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun BookmarksSheet(
    bookmarks: List<BookmarkUi>,
    currentUrl: String,
    isCurrentPageBookmarked: Boolean,
    onDismiss: () -> Unit,
    onToggleCurrent: () -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        ) {
            Text("書籤", style = MaterialTheme.typography.titleLarge)
            if (currentUrl.isNotBlank()) {
                OutlinedButton(
                    onClick = onToggleCurrent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                ) {
                    Icon(
                        painter = painterResource(
                            if (isCurrentPageBookmarked) R.drawable.ic_bookmark_filled_24
                            else R.drawable.ic_bookmark_border_24,
                        ),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(if (isCurrentPageBookmarked) "移除目前頁面" else "加入目前頁面")
                }
            }
            if (bookmarks.isEmpty()) {
                Text(
                    text = "還沒有書籤",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(360.dp),
                ) {
                    items(bookmarks, key = BookmarkUi::id) { bookmark ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    role = Role.Button,
                                    onClick = { onSelect(bookmark.id) },
                                    onLongClickLabel = "刪除書籤",
                                    onLongClick = { onDelete(bookmark.id) },
                                )
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_bookmark_filled_24),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp),
                            ) {
                                Text(
                                    text = bookmark.title.ifBlank { bookmark.url },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = runCatching { Uri.parse(bookmark.url).host }
                                        .getOrNull()
                                        .orEmpty()
                                        .ifBlank { bookmark.url },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            IconButton(
                                onClick = { onDelete(bookmark.id) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_delete_24),
                                    contentDescription = "刪除 ${bookmark.title.ifBlank { "書籤" }}",
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class LanguageOption(val code: String, val label: String)

private val SOURCE_LANGUAGES = listOf(
    LanguageOption("auto", "自動偵測"),
    LanguageOption("ja", "日文"),
    LanguageOption("en", "英文"),
    LanguageOption("ko", "韓文"),
    LanguageOption("zh-Hans", "簡體中文"),
)

private val TARGET_LANGUAGES = listOf(
    LanguageOption("zh-Hant-TW", "繁體中文（台灣）"),
    LanguageOption("zh-Hant-HK", "繁體中文（香港）"),
    LanguageOption("zh-CN", "簡體中文"),
    LanguageOption("en", "英文"),
    LanguageOption("ja", "日文"),
    LanguageOption("ko", "韓文"),
)

private fun languageLabel(code: String, options: List<LanguageOption>): String =
    options.firstOrNull { it.code == code }?.label ?: code

private data class BrowserBinding(
    val tabId: String,
    val instance: Int,
    val view: SecureNovelWebView,
    val profileName: String? = null,
    val restoredRequestId: Long? = null,
)
