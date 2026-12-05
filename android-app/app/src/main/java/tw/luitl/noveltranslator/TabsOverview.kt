package tw.luitl.noveltranslator

import androidx.annotation.DrawableRes
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.key
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.luitl.noveltranslator.browser.BrowsingMode
import tw.luitl.noveltranslator.ui.BrowserTabUi
import tw.luitl.noveltranslator.ui.Motion

@Composable
internal fun SafariTabsOverview(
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
                            stringResource(R.string.tabs_private_no_bookmarks)
                        } else {
                            stringResource(R.string.tabs_more_and_bookmarks)
                        },
                        containerColor = chromeColor,
                        enabled = browsingMode == BrowsingMode.OPEN,
                        onClick = onOpenBookmarks,
                    )
                    Text(
                        text = if (browsingMode == BrowsingMode.PRIVATE) {
                            stringResource(R.string.tabs_private_count, tabs.size)
                        } else {
                            stringResource(R.string.tabs_count, tabs.size)
                        },
                        color = Color.White.copy(alpha = 0.82f),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    SafariOverviewCircleButton(
                        icon = if (searchVisible) R.drawable.ic_close_24 else R.drawable.ic_search_24,
                        description = if (searchVisible) stringResource(R.string.tabs_search_close) else stringResource(R.string.tabs_search),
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
                                                text = stringResource(R.string.tabs_search),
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
                    description = stringResource(R.string.tabs_new),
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
                            label = stringResource(R.string.browsing_private),
                            selected = browsingMode == BrowsingMode.PRIVATE,
                            enabled = privateBrowsingSupported,
                            onClick = { onBrowsingModeSelected(BrowsingMode.PRIVATE) },
                        )
                        SafariBrowsingModeSegment(
                            label = stringResource(R.string.browsing_open),
                            selected = browsingMode == BrowsingMode.OPEN,
                            enabled = true,
                            onClick = { onBrowsingModeSelected(BrowsingMode.OPEN) },
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                SafariOverviewCircleButton(
                    icon = R.drawable.ic_done_24,
                    description = stringResource(R.string.action_done),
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
    val displayTitle = tab.title.ifBlank { stringResource(R.string.tab_untitled) }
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
                        text = if (privateBrowsing) stringResource(R.string.browsing_private) else stringResource(R.string.favorites),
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
                                        text = displayTitle.trim().firstOrNull()?.uppercase() ?: stringResource(R.string.favicon_placeholder),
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
                            contentDescription = stringResource(R.string.tab_close_named, displayTitle),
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
