package tw.luitl.noveltranslator.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import tw.luitl.noveltranslator.R

internal enum class BrowserMenuAction { TABS, BOOKMARKS, DOWNLOADS, FORWARD, NEW_TAB, COOKIES }

internal data class BrowserMenuEntry(
    val action: BrowserMenuAction,
    val label: String,
    val enabled: Boolean,
)

/** Builds the browser menu in display order. */
internal fun browserMenuEntries(
    tabCount: Int,
    canGoForward: Boolean,
    privateBrowsing: Boolean,
    hasPage: Boolean,
): List<BrowserMenuEntry> = listOf(
    BrowserMenuEntry(BrowserMenuAction.TABS, "分頁（$tabCount）", true),
    BrowserMenuEntry(
        BrowserMenuAction.BOOKMARKS,
        if (privateBrowsing) "隱密瀏覽不保存書籤" else "書籤",
        !privateBrowsing,
    ),
    BrowserMenuEntry(BrowserMenuAction.DOWNLOADS, "下載", true),
    BrowserMenuEntry(BrowserMenuAction.FORWARD, "下一頁", canGoForward),
    BrowserMenuEntry(BrowserMenuAction.NEW_TAB, "新增分頁", true),
    BrowserMenuEntry(BrowserMenuAction.COOKIES, "網站 Cookie", hasPage),
)

@Composable
internal fun BrowserMenu(
    expanded: Boolean,
    entries: List<BrowserMenuEntry>,
    isCurrentPageBookmarked: Boolean,
    onAction: (BrowserMenuAction) -> Unit,
    onDismiss: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        entries.forEach { entry ->
            DropdownMenuItem(
                text = { Text(entry.label) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(browserMenuIcon(entry, isCurrentPageBookmarked)),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                    )
                },
                enabled = entry.enabled,
                onClick = {
                    onDismiss()
                    onAction(entry.action)
                },
            )
        }
    }
}

private fun browserMenuIcon(entry: BrowserMenuEntry, isCurrentPageBookmarked: Boolean): Int =
    when (entry.action) {
        BrowserMenuAction.TABS -> R.drawable.ic_tabs_24
        BrowserMenuAction.BOOKMARKS -> when {
            !entry.enabled -> R.drawable.ic_lock_24
            isCurrentPageBookmarked -> R.drawable.ic_bookmark_filled_24
            else -> R.drawable.ic_bookmark_border_24
        }
        BrowserMenuAction.DOWNLOADS -> R.drawable.ic_download_24
        BrowserMenuAction.FORWARD -> R.drawable.ic_arrow_forward_24
        BrowserMenuAction.NEW_TAB -> R.drawable.ic_add_24
        BrowserMenuAction.COOKIES -> R.drawable.ic_cookie_24
    }
