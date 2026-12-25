package tw.luitl.noveltranslator

import android.os.Bundle
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import tw.luitl.noveltranslator.browser.BrowsingMode
import tw.luitl.noveltranslator.ui.FailureCard
import tw.luitl.noveltranslator.ui.Motion
import tw.luitl.noveltranslator.ui.NovelUiState
import tw.luitl.noveltranslator.ui.NovelViewModel
import tw.luitl.noveltranslator.ui.PageNotice
import tw.luitl.noveltranslator.ui.PageNoticePill
import tw.luitl.noveltranslator.ui.retryNoticeLabel
import tw.luitl.noveltranslator.ui.UiText
import tw.luitl.noveltranslator.ui.resolve
import tw.luitl.noveltranslator.translation.FailureAction
import tw.luitl.noveltranslator.translation.TranslationFailure
import tw.luitl.noveltranslator.local.LlamaStats
import tw.luitl.noveltranslator.web.SecureNovelWebView
import tw.luitl.noveltranslator.web.PrivateBrowsingProfile
import tw.luitl.noveltranslator.web.WebViewCallbacks
import tw.luitl.noveltranslator.web.WebContextMenuTarget
import tw.luitl.noveltranslator.web.WebDownloadRequest
import java.util.Locale

@Composable
internal fun BrowserWorkspace(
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
                                context.getString(R.string.private_profile_create_failed)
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
                            onUrlChanged = { url, isReload, isReplaced ->
                                viewModel.onUrlChanged(
                                    originatingTabId,
                                    originatingInstance,
                                    url,
                                    isReload,
                                    isReplaced,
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
internal fun TranslationProgressIsland(
    modifier: Modifier = Modifier,
    state: NovelUiState,
    localStats: LlamaStats?,
    onCancel: () -> Unit,
) {
    val hasProgress = state.isTranslating && state.totalInRun > 0
    val speedSuffix = localSpeedLabel(localStats)?.takeIf { state.isTranslating }?.let { stringResource(R.string.translation_speed_suffix, it.resolve()) }.orEmpty()
    val progress = if (hasProgress) {
        state.completedInRun.coerceIn(0, state.totalInRun).toFloat() / state.totalInRun
    } else {
        0f
    }
    val retryNotice = state.retryNotice
    val progressLabel = when {
        retryNotice != null -> retryNoticeLabel(retryNotice).resolve()
        !state.isTranslating -> stringResource(R.string.translation_island_area_done)
        hasProgress ->
            stringResource(R.string.translation_island_progress, state.completedInRun.coerceIn(0, state.totalInRun), state.totalInRun, speedSuffix)
        else -> stringResource(R.string.translation_island_extracting)
    }
    val islandDescription = when {
        retryNotice != null ->
            stringResource(R.string.translation_island_retry_description, retryNotice.title, retryNoticeLabel(retryNotice).resolve())
        !state.isTranslating -> stringResource(R.string.translation_island_auto_on)
        hasProgress ->
            stringResource(R.string.translation_island_progress_description, state.completedInRun, state.totalInRun)
        else -> stringResource(R.string.translation_island_preparing)
    }
    val cancelDescription = stringResource(R.string.translation_cancel)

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
                    contentDescription = islandDescription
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
                        text = retryNotice?.title ?: if (state.isTranslating) stringResource(R.string.translation_island_translating) else stringResource(R.string.translation_island_auto_on),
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
                    modifier = Modifier.semantics { contentDescription = cancelDescription },
                ) {
                    Text(stringResource(R.string.action_cancel), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** Live on-device speed for the progress island; null when no local generation has reported yet. */
internal fun localSpeedLabel(stats: LlamaStats?): UiText? = when {
    stats == null -> null
    stats.genTokens == 0 -> UiText(R.string.translation_island_loading)
    else -> UiText(R.string.translation_speed_tokens, String.format(Locale.US, "%.1f", stats.genTokensPerSec))
}

internal fun shouldShowTranslationProgressIsland(state: NovelUiState): Boolean =
    state.failure == null && state.isTranslating
