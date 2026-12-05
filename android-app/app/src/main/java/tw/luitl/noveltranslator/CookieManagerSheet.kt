package tw.luitl.noveltranslator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
    var statusMessage by remember(browser, currentUrl) { mutableStateOf<CookieStatus?>(null) }
    val context = LocalContext.current
    var clearingData by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var refreshToken by remember { mutableIntStateOf(0) }

    fun refreshSummary() {
        summary = browser.currentCookieSummary()
    }

    fun applyClearResult(result: CookieClearResult, reload: Boolean) {
        clearingData = false
        val text = when {
            result.success && result.complete -> context.getString(R.string.cookies_site_data_cleared)
            result.success -> result.message ?: context.getString(R.string.cookies_site_data_cleared_compat)
            else -> result.message ?: context.getString(R.string.cookies_site_data_clear_failed)
        }
        statusMessage = CookieStatus(text, isError = !result.success)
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
                        Text(stringResource(R.string.cookies_title), style = MaterialTheme.typography.titleLarge)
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
                        stringResource(R.string.cookies_private_note)
                    } else {
                        stringResource(R.string.cookies_open_note)
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                CookiePreferenceRow(
                    title = stringResource(R.string.cookies_allow_site),
                    description = stringResource(R.string.cookies_allow_site_summary),
                    checked = summary.firstPartyCookiesEnabled,
                    onCheckedChange = { enabled ->
                        summary = browser.setFirstPartyCookiesEnabled(enabled)
                        statusMessage = CookieStatus(
                            context.getString(
                                if (enabled) R.string.cookies_site_allowed_reloading else R.string.cookies_site_blocked,
                            ),
                            isError = false,
                        )
                        browser.reloadCurrentPage()
                    },
                )
            }
            item {
                CookiePreferenceRow(
                    title = stringResource(R.string.cookies_allow_third_party),
                    description = if (summary.privateBrowsing) {
                        stringResource(R.string.cookies_third_party_private_note)
                    } else {
                        stringResource(R.string.cookies_allow_third_party_summary)
                    },
                    checked = summary.thirdPartyCookiesEnabled,
                    enabled = !summary.privateBrowsing,
                    onCheckedChange = { enabled ->
                        summary = browser.setThirdPartyCookiesEnabled(enabled)
                        statusMessage = CookieStatus(
                            context.getString(
                                if (enabled) R.string.cookies_third_party_allowed_reloading else R.string.cookies_third_party_blocked,
                            ),
                            isError = false,
                        )
                        browser.reloadCurrentPage()
                    },
                )
            }
            item { HorizontalDivider() }
            item {
                Text(
                    text = stringResource(R.string.cookies_site_count, summary.cookieCount),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (summary.cookieNames.isEmpty()) {
                        stringResource(R.string.cookies_no_names)
                    } else {
                        buildString {
                            append(summary.cookieNames.joinToString(separator = " · "))
                            if (summary.cookieCount > summary.cookieNames.size) {
                                append(stringResource(R.string.cookies_more_count, summary.cookieCount - summary.cookieNames.size))
                            }
                        }
                    },
                    modifier = Modifier.padding(top = 5.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            statusMessage?.let { status ->
                item {
                    Text(
                        text = status.text,
                        color = if (!status.isError) {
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
                    Text(if (clearingData) stringResource(R.string.cookies_clearing) else stringResource(R.string.cookies_clear_site_and_reload))
                }
                if (!summary.supportsCompleteDataClearing) {
                    Text(
                        text = stringResource(R.string.cookies_compat_clear_note),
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
                    Text(stringResource(R.string.cookies_clear_all))
                }
            }
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text(stringResource(R.string.cookies_clear_all_title)) },
            text = {
                Text(
                    if (summary.privateBrowsing) {
                        stringResource(R.string.cookies_clear_all_private_message)
                    } else {
                        stringResource(R.string.cookies_clear_all_open_message)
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
                ) { Text(stringResource(R.string.action_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text(stringResource(R.string.action_cancel)) }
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

/** A status line under the cookie controls; errors are shown in the error colour. */
private data class CookieStatus(val text: String, val isError: Boolean)
