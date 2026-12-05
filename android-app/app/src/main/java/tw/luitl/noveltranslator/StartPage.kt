package tw.luitl.noveltranslator

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.luitl.noveltranslator.ui.BookmarkUi

@Composable
internal fun StartPage(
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
                        text = if (isPrivateBrowsing) stringResource(R.string.browsing_private) else stringResource(R.string.favorites),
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
                        contentDescription = if (isPrivateBrowsing) stringResource(R.string.start_private_title) else stringResource(R.string.start_favorites_title),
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
                                text = stringResource(R.string.start_private_heading),
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(R.string.start_private_body),
                                modifier = Modifier.padding(top = 5.dp),
                                color = Color.White.copy(alpha = 0.76f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = stringResource(R.string.start_private_visibility_note),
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
                                text = stringResource(R.string.start_favorites_empty_title),
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = stringResource(R.string.start_favorites_empty_body),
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
                                text = stringResource(R.string.action_edit),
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
                        stringResource(R.string.start_private_search_hint)
                    } else {
                        stringResource(R.string.start_open_search_hint)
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
internal fun SafariWallpaper(modifier: Modifier = Modifier) {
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
                        text = title.trim().firstOrNull()?.uppercase() ?: stringResource(R.string.favicon_placeholder),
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
