package tw.luitl.noveltranslator

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tw.luitl.noveltranslator.ui.NovelTranslatorTheme
import tw.luitl.noveltranslator.ui.NovelUiState
import tw.luitl.noveltranslator.ui.NovelViewModel
import tw.luitl.noveltranslator.web.SecureNovelWebView
import tw.luitl.noveltranslator.web.WebViewCallbacks

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<NovelViewModel> {
        NovelViewModel.factory(application as NovelTranslatorApplication)
    }
    private var activeBrowser: SecureNovelWebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restoredWebViewState = savedInstanceState?.getBundle(WEBVIEW_STATE_KEY)
        setContent {
            NovelTranslatorTheme {
                NovelTranslatorScreen(
                    viewModel = viewModel,
                    restoredWebViewState = restoredWebViewState,
                    onBrowserCreated = { activeBrowser = it },
                    onBrowserReleased = { released ->
                        if (activeBrowser === released) activeBrowser = null
                    },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        activeBrowser?.let { browser ->
            val browserState = Bundle()
            runCatching { browser.saveState(browserState) }
                .getOrNull()
                ?.let { outState.putBundle(WEBVIEW_STATE_KEY, browserState) }
        }
        super.onSaveInstanceState(outState)
    }
}

@Composable
private fun NovelTranslatorScreen(
    viewModel: NovelViewModel,
    restoredWebViewState: Bundle?,
    onBrowserCreated: (SecureNovelWebView) -> Unit,
    onBrowserReleased: (SecureNovelWebView) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    var browser by remember { mutableStateOf<SecureNovelWebView?>(null) }
    val pendingWebViewState = remember(restoredWebViewState) {
        PendingWebViewState(restoredWebViewState)
    }

    BackHandler(enabled = browser?.canGoBack() == true) {
        browser?.goBack()
    }

    fun navigate() {
        focusManager.clearFocus()
        val activeBrowser = browser
        if (activeBrowser == null) {
            viewModel.reportInputError(IllegalStateException("瀏覽器尚未就緒"))
            return
        }
        activeBrowser.loadNovelUrl(state.urlInput)
            .onFailure(viewModel::reportInputError)
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Header(
                state = state,
                onSettingsToggle = viewModel::toggleSettings,
                onServerUrlChanged = viewModel::onServerBaseUrlChanged,
                onTokenChanged = viewModel::onApiTokenChanged,
                onSaveSettings = viewModel::saveSettings,
                onRequestClearCache = viewModel::requestClearCache,
            )

            if (state.showClearCacheConfirmation) {
                AlertDialog(
                    onDismissRequest = viewModel::dismissClearCache,
                    title = { Text("清除譯文快取？") },
                    text = { Text("所有看過章節的本機譯文都會移除，之後需重新翻譯。") },
                    confirmButton = {
                        TextButton(onClick = viewModel::confirmClearCache) { Text("清除") }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::dismissClearCache) { Text("取消") }
                    },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = state.urlInput,
                    onValueChange = viewModel::onUrlInputChanged,
                    modifier = Modifier.weight(1f),
                    label = { Text("小說章節網址") },
                    placeholder = { Text("https://example.com/chapter/1") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { navigate() }),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { navigate() }) {
                    Text("前往")
                }
            }

            StatusStrip(state)

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.White),
            ) {
                key(state.browserInstance) {
                    AndroidView(
                        factory = { context ->
                            SecureNovelWebView(
                                context = context,
                                gateway = viewModel.pageGateway,
                                callbacks = WebViewCallbacks(
                                    onPageStarted = viewModel::onPageStarted,
                                    onPageFinished = viewModel::onPageFinished,
                                    onProgress = viewModel::onPageProgress,
                                    onScroll = viewModel::onWebViewScrolled,
                                    onError = viewModel::onWebError,
                                    onRendererGone = viewModel::onRendererGone,
                                ),
                            ).also { created ->
                                browser = created
                                onBrowserCreated(created)
                                pendingWebViewState.consume()?.let { saved ->
                                    created.restoreState(saved)?.currentItem?.url?.let { restoredUrl ->
                                        created.post {
                                            viewModel.onWebViewStateRestored(restoredUrl)
                                        }
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        onRelease = { released ->
                            if (browser === released) browser = null
                            onBrowserReleased(released)
                            viewModel.onWebViewReleased()
                            released.dispose()
                        },
                    )
                }
            }

            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { browser?.goBack() },
                    enabled = browser?.canGoBack() == true,
                ) {
                    Text("上一頁")
                }
                OutlinedButton(
                    onClick = { browser?.reload() },
                    enabled = state.currentUrl.isNotBlank(),
                ) {
                    Text("重新載入")
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = viewModel::onTranslateClicked,
                    enabled = state.currentUrl.isNotBlank() && !state.isPageLoading,
                ) {
                    Text(if (state.isTranslating) "翻譯中…" else "翻譯")
                }
            }
        }
    }
}

private const val WEBVIEW_STATE_KEY = "novel_web_view_state"

private class PendingWebViewState(private var state: Bundle?) {
    fun consume(): Bundle? = state.also { state = null }
}

@Composable
private fun Header(
    state: NovelUiState,
    onSettingsToggle: () -> Unit,
    onServerUrlChanged: (String) -> Unit,
    onTokenChanged: (String) -> Unit,
    onSaveSettings: () -> Unit,
    onRequestClearCache: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "小說沉浸翻譯",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "原文保留，繁中譯文逐段插入",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onSettingsToggle) {
                Text(if (state.settingsExpanded) "收合設定" else "伺服器設定")
            }
        }

        AnimatedVisibility(visible = state.settingsExpanded) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = state.serverBaseUrl,
                        onValueChange = onServerUrlChanged,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("翻譯伺服器 Base URL") },
                        supportingText = { Text("預設：http://10.6.0.1:8787/") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    OutlinedTextField(
                        value = state.apiToken,
                        onValueChange = onTokenChanged,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("API Token（僅 loopback 可留空）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    Text(
                        text = "WireGuard VPN 端點：luis1218.duckdns.org:51820。" +
                            "這是 PiVPN 連線端點，不是可填入上方的 HTTP API 網址。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "HTTP Base URL 僅接受本機或私有網路位址；公開主機請使用 HTTPS。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(onClick = onRequestClearCache) { Text("清除譯文快取") }
                        Button(onClick = onSaveSettings) { Text("儲存") }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusStrip(state: NovelUiState) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (state.isPageLoading || state.isTranslating) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 5.dp),
        ) {
            Text(
                text = state.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.errorMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
