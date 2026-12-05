package tw.luitl.noveltranslator

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.luitl.noveltranslator.ui.AppUpdateSettingsSection
import tw.luitl.noveltranslator.ui.AppUpdateViewModel
import tw.luitl.noveltranslator.ui.LocalModelSettingsSection
import tw.luitl.noveltranslator.ui.LocalModelViewModel
import tw.luitl.noveltranslator.ui.NovelUiState
import tw.luitl.noveltranslator.ui.TranslationDisplayMode
import tw.luitl.noveltranslator.translation.TranslationProvider

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranslationSettingsSheet(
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
