package tw.luitl.noveltranslator

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tw.luitl.noveltranslator.ui.BookmarkUi
import tw.luitl.noveltranslator.ui.BrowserTabUi
import tw.luitl.noveltranslator.ui.NovelTranslatorTheme
import tw.luitl.noveltranslator.ui.NovelUiState
import tw.luitl.noveltranslator.ui.NovelViewModel
import tw.luitl.noveltranslator.ui.TranslationDisplayMode
import tw.luitl.noveltranslator.web.SecureNovelWebView
import tw.luitl.noveltranslator.web.WebViewCallbacks

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<NovelViewModel> {
        NovelViewModel.factory(application as NovelTranslatorApplication)
    }
    private var activeBrowserBinding: BrowserBinding? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NovelTranslatorTheme {
                BrowserScreen(
                    viewModel = viewModel,
                    onActiveBrowserChanged = { binding -> activeBrowserBinding = binding },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        activeBrowserBinding?.let { binding ->
            val state = Bundle()
            runCatching { binding.view.saveState(state) }
                .getOrNull()
                ?.let { viewModel.saveBrowserState(binding.tabId, state) }
        }
        super.onSaveInstanceState(outState)
    }
}

@Composable
private fun BrowserScreen(
    viewModel: NovelViewModel,
    onActiveBrowserChanged: (BrowserBinding?) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    var browserBinding by remember { mutableStateOf<BrowserBinding?>(null) }
    val activeBrowser = browserBinding?.takeIf { binding ->
        binding.tabId == state.activeTabId &&
            binding.instance == state.browserInstance
    }?.view
    var showTranslationSettings by remember { mutableStateOf(false) }
    var showTabs by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }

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

    fun closeTab(tabId: String) {
        viewModel.onTabClosed(tabId)
    }

    BackHandler(enabled = state.canGoBack) {
        activeBrowser?.goBack()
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

    LaunchedEffect(state.translationSettingsSaveId) {
        if (showTranslationSettings && state.translationSettingsSaveId > 0) {
            showTranslationSettings = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            BrowserTabStrip(
                tabs = state.tabs,
                activeTabId = state.activeTabId,
                onTabSelected = viewModel::onTabSelected,
                onTabClosed = ::closeTab,
                onNewTab = viewModel::onNewTab,
            )

            AddressBar(
                value = state.urlInput,
                currentUrl = state.currentUrl,
                isTranslating = state.isTranslating,
                isClearingCache = state.isClearingCache,
                translationEnabled = state.translationEnabled,
                onValueChange = viewModel::onUrlInputChanged,
                onSubmit = ::submitAddress,
                onTranslate = viewModel::onTranslateClicked,
                onTranslationSettings = ::openTranslationSettings,
            )

            AnimatedVisibility(visible = state.currentUrl.isNotBlank()) {
                TranslationModeSelector(
                    selected = state.displayMode,
                    onSelected = viewModel::onDisplayModeChanged,
                )
            }

            BrowserWorkspace(
                modifier = Modifier.weight(1f),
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
            )

            BrowserBottomBar(
                state = state,
                onBack = { activeBrowser?.goBack() },
                onForward = { activeBrowser?.goForward() },
                onBookmarks = { showBookmarks = true },
                onTabs = { showTabs = true },
            )
        }
    }

    if (showTranslationSettings) {
        TranslationSettingsSheet(
            state = state,
            onDismiss = ::dismissTranslationSettings,
            onModelChanged = viewModel::onModelNameChanged,
            onSourceLanguageChanged = viewModel::onSourceLanguageChanged,
            onTargetLanguageChanged = viewModel::onTargetLanguageChanged,
            onShowOriginalChanged = viewModel::onShowOriginalChanged,
            onServerUrlChanged = viewModel::onServerBaseUrlChanged,
            onTokenChanged = viewModel::onApiTokenChanged,
            onSave = {
                viewModel.saveSettings()
            },
            onRequestClearCache = viewModel::requestClearCache,
        )
    }

    if (showTabs) {
        TabsSheet(
            tabs = state.tabs,
            activeTabId = state.activeTabId,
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
private fun BrowserTabStrip(
    tabs: List<BrowserTabUi>,
    activeTabId: String,
    onTabSelected: (String) -> Unit,
    onTabClosed: (String) -> Unit,
    onNewTab: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(tabs, key = BrowserTabUi::id) { tab ->
                    val selected = tab.id == activeTabId
                    Row(
                        modifier = Modifier
                            .width(168.dp)
                            .fillMaxHeight()
                            .background(
                                if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                            )
                            .selectable(
                                selected = selected,
                                role = Role.Tab,
                                onClick = { onTabSelected(tab.id) },
                            )
                            .padding(start = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant,
                                ),
                        )
                        Text(
                            text = tab.title.ifBlank { "新分頁" },
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 9.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        if (tabs.size > 1) {
                            IconButton(
                                onClick = { onTabClosed(tab.id) },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close_24),
                                    contentDescription = "關閉 ${tab.title.ifBlank { "新分頁" }}",
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        } else {
                            Spacer(Modifier.width(10.dp))
                        }
                    }
                }
            }
            IconButton(
                onClick = onNewTab,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_add_24),
                    contentDescription = "新增分頁",
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AddressBar(
    value: String,
    currentUrl: String,
    isTranslating: Boolean,
    isClearingCache: Boolean,
    translationEnabled: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onTranslate: () -> Unit,
    onTranslationSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier
                .weight(1f)
                .height(48.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxSize(),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { onSubmit() }),
                decorationBox = { innerTextField ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_search_24),
                            contentDescription = null,
                            modifier = Modifier.size(19.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp),
                        ) {
                            if (value.isBlank()) {
                                Text(
                                    text = "搜尋或輸入網址",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            innerTextField()
                        }
                        if (currentUrl.startsWith("https://")) {
                            Text(
                                text = "HTTPS",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        }

        val active = isTranslating || isClearingCache || translationEnabled
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    if (active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.primaryContainer,
                )
                .semantics {
                    contentDescription = "翻譯目前頁面；長按開啟翻譯設定"
                }
                .combinedClickable(
                    enabled = !isClearingCache,
                    role = Role.Button,
                    onClickLabel = "翻譯目前頁面",
                    onLongClickLabel = "開啟翻譯設定",
                    onLongClick = onTranslationSettings,
                    onClick = onTranslate,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isTranslating || isClearingCache) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Text(
                    text = "文/A",
                    color = if (active) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun TranslationModeSelector(
    selected: TranslationDisplayMode,
    onSelected: (TranslationDisplayMode) -> Unit,
) {
    val options = listOf(
        TranslationDisplayMode.ORIGINAL to "原文",
        TranslationDisplayMode.BILINGUAL to "雙語",
        TranslationDisplayMode.TRANSLATION to "譯文",
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .height(38.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f),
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
                            if (isSelected) MaterialTheme.colorScheme.surface
                            else Color.Transparent,
                        )
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { onSelected(mode) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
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
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.White),
    ) {
        if (state.activeTabId.isNotBlank()) {
            key(state.activeTabId, state.browserInstance) {
                val originatingTabId = state.activeTabId
                val originatingInstance = state.browserInstance
                AndroidView(
                    factory = { context ->
                        var restoredRequestId: Long? = null
                        SecureNovelWebView(
                        context = context,
                        gateway = viewModel.pageGateway,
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
                            onScroll = {
                                viewModel.onWebViewScrolled(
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
                                    originatingTabId,
                                    originatingInstance,
                                    created,
                                    restoredRequestId,
                                ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { released ->
                        val saved = Bundle()
                        runCatching { released.saveState(saved) }
                            .getOrNull()
                            ?.let { saveBrowserState(originatingTabId, saved) }
                        onBrowserReleased(
                            BrowserBinding(originatingTabId, originatingInstance, released),
                        )
                        viewModel.onWebViewReleased(originatingTabId, originatingInstance)
                        released.dispose()
                    },
                )
            }
        }

        if (state.currentUrl.isBlank()) {
            StartPage(
                bookmarks = state.bookmarks,
                onBookmarkSelected = onBookmarkSelected,
            )
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            if (state.isPageLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                )
            }
            AnimatedVisibility(visible = state.errorMessage != null) {
                Text(
                    text = state.errorMessage.orEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.error)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onError,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        AnimatedVisibility(
            visible = state.isTranslating && state.totalInRun > 0,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                shadowElevation = 3.dp,
            ) {
                Text(
                    text = "翻譯中 ${state.completedInRun} / ${state.totalInRun}",
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun StartPage(
    bookmarks: List<BookmarkUi>,
    onBookmarkSelected: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            modifier = Modifier.size(68.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.primary,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "宇城",
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Text(
            text = "宇城翻譯",
            modifier = Modifier.padding(top = 18.dp),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "從上方搜尋或輸入小說網址",
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "點按「文/A」翻譯，長按可調整翻譯設定",
            modifier = Modifier.padding(top = 4.dp, bottom = 20.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        bookmarks.take(3).forEach { bookmark ->
            TextButton(
                onClick = { onBookmarkSelected(bookmark.id) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = bookmark.title.ifBlank { bookmark.url },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BrowserBottomBar(
    state: NovelUiState,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onBookmarks: () -> Unit,
    onTabs: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrowserToolbarButton(
                icon = R.drawable.ic_arrow_back_24,
                description = "上一頁",
                enabled = state.canGoBack,
                onClick = onBack,
            )
            BrowserToolbarButton(
                icon = R.drawable.ic_arrow_forward_24,
                description = "下一頁",
                enabled = state.canGoForward,
                onClick = onForward,
            )
            BrowserToolbarButton(
                icon = if (state.isCurrentPageBookmarked) {
                    R.drawable.ic_bookmark_filled_24
                } else {
                    R.drawable.ic_bookmark_border_24
                },
                description = "開啟書籤",
                onClick = onBookmarks,
                accent = state.isCurrentPageBookmarked,
            )
            Box(contentAlignment = Alignment.Center) {
                BrowserToolbarButton(
                    icon = R.drawable.ic_tabs_24,
                    description = "分頁，共 ${state.tabs.size} 個",
                    onClick = onTabs,
                )
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(19.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = state.tabs.size.coerceAtMost(99).toString(),
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserToolbarButton(
    @DrawableRes icon: Int,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    accent: Boolean = false,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = description,
            tint = when {
                !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.32f)
                accent -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranslationSettingsSheet(
    state: NovelUiState,
    onDismiss: () -> Unit,
    onModelChanged: (String) -> Unit,
    onSourceLanguageChanged: (String) -> Unit,
    onTargetLanguageChanged: (String) -> Unit,
    onShowOriginalChanged: (Boolean) -> Unit,
    onServerUrlChanged: (String) -> Unit,
    onTokenChanged: (String) -> Unit,
    onSave: () -> Unit,
    onRequestClearCache: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var connectionExpanded by remember { mutableStateOf(false) }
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
                    label = "翻譯服務 LLM",
                    value = state.modelName,
                    options = state.availableModels.ifEmpty { listOf(state.modelName) },
                    loading = state.isModelListLoading,
                    onSelected = onModelChanged,
                )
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
                        Text("顯示原文", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "翻譯完成後保留原文，方便雙語對照",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = state.showOriginal,
                        onCheckedChange = onShowOriginalChanged,
                    )
                }
            }
            item { HorizontalDivider() }
            item {
                TextButton(onClick = { connectionExpanded = !connectionExpanded }) {
                    Text(if (connectionExpanded) "收合連線與快取" else "連線與快取")
                }
            }
            if (connectionExpanded) {
                item {
                    OutlinedTextField(
                        value = state.serverBaseUrl,
                        onValueChange = onServerUrlChanged,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("翻譯伺服器 URL") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                }
                item {
                    OutlinedTextField(
                        value = state.apiToken,
                        onValueChange = onTokenChanged,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("API Token") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabsSheet(
    tabs: List<BrowserTabUi>,
    activeTabId: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onNewTab: () -> Unit,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "分頁",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                TextButton(onClick = onNewTab) { Text("新增分頁") }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(360.dp),
            ) {
                items(tabs, key = BrowserTabUi::id) { tab ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = tab.id == activeTabId,
                                role = Role.Tab,
                                onClick = { onSelect(tab.id) },
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    if (tab.id == activeTabId) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant,
                                ),
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = tab.title.ifBlank { "新分頁" },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            if (tab.url.isNotBlank()) {
                                Text(
                                    text = tab.url,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if (tabs.size > 1) {
                            IconButton(
                                onClick = { onClose(tab.id) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close_24),
                                    contentDescription = "關閉 ${tab.title.ifBlank { "新分頁" }}",
                                )
                            }
                        }
                    }
                }
            }
        }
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
    val restoredRequestId: Long? = null,
)
