package tw.luitl.noveltranslator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import tw.luitl.noveltranslator.web.CookieClearResult
import tw.luitl.noveltranslator.web.SecureNovelWebView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CookieManagerSheet(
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
