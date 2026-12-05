package tw.luitl.noveltranslator

import androidx.annotation.StringRes
import android.net.Uri
import androidx.compose.ui.res.stringResource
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
                Text(stringResource(R.string.translation_settings_title), style = MaterialTheme.typography.titleLarge)
                Text(
                    text = stringResource(R.string.translation_settings_summary),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                SettingPicker(
                    label = stringResource(R.string.translation_settings_provider),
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
                        label = { Text(stringResource(R.string.translation_settings_provider_api_key, providerLabel(state.translationProvider))) },
                        supportingText = {
                            Text(
                                if (state.translationProvider in state.configuredCloudProviders) {
                                    stringResource(R.string.translation_settings_api_key_stored)
                                } else {
                                    stringResource(R.string.translation_settings_api_key_new)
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
                    label = stringResource(R.string.translation_settings_source_language),
                    value = state.sourceLanguage,
                    options = SOURCE_LANGUAGES.map(LanguageOption::code),
                    optionLabel = { code -> languageLabel(code, SOURCE_LANGUAGES) },
                    onSelected = onSourceLanguageChanged,
                )
            }
            item {
                SettingPicker(
                    label = stringResource(R.string.translation_settings_target_language),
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
                        Text(stringResource(R.string.translation_settings_terminology_memory), style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = if (state.novelTerminologyMemoryEnabled) {
                                stringResource(R.string.translation_settings_terminology_memory_on)
                            } else {
                                stringResource(R.string.translation_settings_terminology_memory_off)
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
                    Text(stringResource(R.string.translation_settings_display_mode), style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = stringResource(R.string.translation_settings_display_mode_summary),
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
                        val label = stringResource(R.string.translation_settings_server_section)
                        Text(if (connectionExpanded) stringResource(R.string.action_collapse_named, label) else label)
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
                                    if (isDirectApi) "API Base URL" else stringResource(R.string.translation_settings_server_url),
                                )
                            },
                            placeholder = {
                                Text(if (isDirectApi) "https://api.example.com/v1" else "https://<your-host>.ts.net/")
                            },
                            supportingText = {
                                Text(
                                    when {
                                        needsConnectionSetup && !isDirectApi ->
                                            stringResource(R.string.translation_settings_server_url_missing)
                                        isDirectApi ->
                                            stringResource(R.string.translation_settings_direct_url_hint)
                                        state.translationProvider == TranslationProvider.CHATGPT_WEB ->
                                            stringResource(R.string.translation_settings_chatgpt_web_note)
                                        state.translationProvider.usesCloudProvider ->
                                            stringResource(R.string.translation_settings_cloud_note)
                                        else ->
                                            stringResource(R.string.translation_settings_tailnet_note)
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
                            label = { Text(if (isDirectApi) stringResource(R.string.translation_settings_api_key) else stringResource(R.string.translation_settings_server_token)) },
                            supportingText = {
                                if (isDirectApi) {
                                    Text(stringResource(R.string.translation_settings_direct_key_note))
                                } else if (state.translationProvider.usesGatewayProvider) {
                                    Text(stringResource(R.string.translation_settings_server_token_note))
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
                            Text(if (state.isClearingCache) stringResource(R.string.translation_settings_clearing_cache) else stringResource(R.string.translation_settings_clear_cache))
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
                        Text(stringResource(R.string.translation_settings_saving))
                    } else {
                        Text(stringResource(R.string.translation_settings_save))
                    }
                }
            }
            item { HorizontalDivider() }
            item { AppUpdateSettingsSection(appUpdateViewModel) }
        }
    }
}

@Composable
private fun providerLabel(provider: TranslationProvider): String = when (provider) {
    TranslationProvider.ON_DEVICE -> stringResource(R.string.provider_on_device)
    TranslationProvider.LOCAL_SERVER -> stringResource(R.string.provider_local_server)
    TranslationProvider.GEMINI -> "Gemini API"
    TranslationProvider.OPENAI -> "OpenAI GPT API"
    TranslationProvider.GROK -> "xAI Grok API"
    TranslationProvider.OPENROUTER -> "OpenRouter API"
    TranslationProvider.CHATGPT_WEB -> "ChatGPT Web"
    TranslationProvider.OPENAI_COMPATIBLE -> stringResource(R.string.provider_openai_compatible)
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
            label = stringResource(R.string.translation_settings_model),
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
            text = stringResource(R.string.translation_settings_model),
            modifier = Modifier.padding(start = 2.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
        )
        OutlinedTextField(
            value = value,
            onValueChange = onManualModelChanged,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.translation_settings_model_name)) },
            placeholder = {
                Text(
                    if (provider == TranslationProvider.OPENROUTER) {
                        stringResource(R.string.translation_settings_model_name_example)
                    } else {
                        provider.defaultModel
                    },
                )
            },
            supportingText = {
                Text(
                    if (provider == TranslationProvider.OPENROUTER) {
                        stringResource(R.string.translation_settings_openrouter_model_hint)
                    } else {
                        stringResource(R.string.translation_settings_model_name_hint)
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
                        text = if (loading) stringResource(R.string.translation_settings_models_loading) else stringResource(R.string.translation_settings_pick_model),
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
                text = stringResource(R.string.translation_settings_saved_models),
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
                            contentDescription = stringResource(R.string.translation_settings_delete_saved_model, model),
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
    optionLabel: @Composable (String) -> String = { it },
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
                    text = if (loading) stringResource(R.string.translation_settings_models_loading_short) else optionLabel(value),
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

private data class LanguageOption(val code: String, @StringRes val label: Int)

private val SOURCE_LANGUAGES = listOf(
    LanguageOption("auto", R.string.language_auto),
    LanguageOption("ja", R.string.language_japanese),
    LanguageOption("en", R.string.language_english),
    LanguageOption("ko", R.string.language_korean),
    LanguageOption("zh-Hans", R.string.language_simplified_chinese),
)

private val TARGET_LANGUAGES = listOf(
    LanguageOption("zh-Hant-TW", R.string.language_traditional_chinese_taiwan),
    LanguageOption("zh-Hant-HK", R.string.language_traditional_chinese_hong_kong),
    LanguageOption("zh-CN", R.string.language_simplified_chinese),
    LanguageOption("en", R.string.language_english),
    LanguageOption("ja", R.string.language_japanese),
    LanguageOption("ko", R.string.language_korean),
)

@Composable
private fun languageLabel(code: String, options: List<LanguageOption>): String =
    options.firstOrNull { it.code == code }?.label?.let { stringResource(it) } ?: code
