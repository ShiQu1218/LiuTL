package tw.luitl.noveltranslator

import android.net.Uri
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.luitl.noveltranslator.ui.CompactAddressPill
import tw.luitl.noveltranslator.browser.BrowsingMode
import tw.luitl.noveltranslator.ui.BrowserMenu
import tw.luitl.noveltranslator.ui.BrowserMenuAction
import tw.luitl.noveltranslator.ui.BrowserMenuEntry
import tw.luitl.noveltranslator.ui.Motion
import tw.luitl.noveltranslator.ui.NovelUiState
import tw.luitl.noveltranslator.ui.TranslationDisplayMode
import tw.luitl.noveltranslator.ui.browserMenuEntries
import tw.luitl.noveltranslator.ui.lerpFloat

@Composable
internal fun SafariBrowserChrome(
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
                                contentDescription = stringResource(R.string.nav_back),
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
                                            contentDescription = stringResource(R.string.action_more),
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
                                        text = stringResource(R.string.address_bar_hint),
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
                                        contentDescription = stringResource(R.string.address_bar_clear),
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
                                        contentDescription = stringResource(R.string.nav_reload),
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
                    stringResource(R.string.auto_translate_turn_off)
                } else {
                    stringResource(R.string.translate_page)
                }
                val translationColor by animateColorAsState(
                    targetValue = if (active) MaterialTheme.colorScheme.primary else circleColor,
                    label = "translation-action",
                )
                val translationActionDescription = if (translationEnabled || isTranslating) {
                    stringResource(R.string.auto_translate_turn_off)
                } else if (privateBrowsing) {
                    stringResource(R.string.translate_page_private)
                } else {
                    stringResource(R.string.translate_page_with_settings_hint)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        modifier = Modifier
                            .size(48.dp)
                            .semantics {
                                contentDescription = translationActionDescription
                            }
                            .openTranslationSettingsOnSwipeUp(
                                enabled = !isClearingCache && !isCompact,
                                onOpen = onTranslationSettings,
                            )
                            .combinedClickable(
                                enabled = !isClearingCache && !isCompact,
                                role = Role.Button,
                                onClickLabel = translationActionLabel,
                                onLongClickLabel = stringResource(R.string.translation_settings_gesture_hint),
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

@Composable
internal fun safariAddressLabel(url: String): String {
    if (url.isBlank()) return stringResource(R.string.address_bar_hint)
    return runCatching { Uri.parse(url).host }
        .getOrNull()
        ?.removePrefix("www.")
        ?.takeIf(String::isNotBlank)
        ?: url
}

@Composable
internal fun TranslationModeSelector(
    selected: TranslationDisplayMode,
    onSelected: (TranslationDisplayMode) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val options = listOf(
        TranslationDisplayMode.ORIGINAL to stringResource(R.string.display_mode_original),
        TranslationDisplayMode.BILINGUAL to stringResource(R.string.display_mode_bilingual),
        TranslationDisplayMode.TRANSLATION to stringResource(R.string.display_mode_translated),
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
