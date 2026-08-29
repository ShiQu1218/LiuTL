package tw.luitl.noveltranslator.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.translation.acceptsDiscoveredModel

// Remote translation APIs must use HTTPS. This reserved hostname keeps a fresh
// installation from transmitting a token to an unconfigured network endpoint.
const val DEFAULT_SERVER_BASE_URL = "https://translation.example.invalid/"
private const val LEGACY_ASSUMED_SERVER_BASE_URL = "http://10.6.0.1:8787/"
private const val LEGACY_INSECURE_SERVER_BASE_URL = "http://10.119.214.6:8787/"
const val DEFAULT_TRANSLATION_MODEL = "qwen3.5-9b"
const val DEFAULT_SOURCE_LANGUAGE = "auto"
const val DEFAULT_TARGET_LANGUAGE = "zh-Hant-TW"

enum class TranslationDisplayPreference {
    ORIGINAL,
    BILINGUAL,
    TRANSLATION,
}

data class AppSettings(
    val serverBaseUrl: String = DEFAULT_SERVER_BASE_URL,
    val apiToken: String = "",
    val translationModel: String = DEFAULT_TRANSLATION_MODEL,
    val sourceLanguage: String = DEFAULT_SOURCE_LANGUAGE,
    val targetLanguage: String = DEFAULT_TARGET_LANGUAGE,
    val displayMode: TranslationDisplayPreference = TranslationDisplayPreference.BILINGUAL,
    val translationProvider: TranslationProvider = TranslationProvider.LOCAL_SERVER,
    /** Enables scoped novel terminology lookup and candidate retention. */
    val novelTerminologyMemoryEnabled: Boolean = true,
)

private val Context.dataStore by preferencesDataStore(name = "app_settings")

internal interface SettingsStore {
    val settings: Flow<AppSettings>
    suspend fun write(settings: AppSettings)
}

private class DataStoreSettingsStore(context: Context) : SettingsStore {
    private object Keys {
        val serverBaseUrl = stringPreferencesKey("server_base_url")
        val serverBaseUrlConfigured = booleanPreferencesKey("server_base_url_configured")
        val apiToken = stringPreferencesKey("api_token")
        val translationModel = stringPreferencesKey("translation_model")
        val sourceLanguage = stringPreferencesKey("source_language")
        val targetLanguage = stringPreferencesKey("target_language")
        val displayMode = stringPreferencesKey("display_mode")
        val showOriginal = booleanPreferencesKey("show_original")
        val translationProvider = stringPreferencesKey("translation_provider")
        val novelTerminologyMemoryEnabled = booleanPreferencesKey("novel_terminology_memory_enabled")
        // Version 0.2.4 stored cloud API keys in the app. Remove these legacy keys as
        // soon as settings are opened; cloud credentials now live only on the server.
        val legacyGeminiApiKey = stringPreferencesKey("gemini_api_key")
        val legacyOpenAiApiKey = stringPreferencesKey("openai_api_key")
        val legacyGrokApiKey = stringPreferencesKey("grok_api_key")
    }

    private val dataStore = context.dataStore

    override val settings: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .onEach { preferences ->
            if (
                preferences[Keys.legacyGeminiApiKey] != null ||
                preferences[Keys.legacyOpenAiApiKey] != null ||
                preferences[Keys.legacyGrokApiKey] != null
            ) {
                dataStore.edit { mutablePreferences ->
                    mutablePreferences.remove(Keys.legacyGeminiApiKey)
                    mutablePreferences.remove(Keys.legacyOpenAiApiKey)
                    mutablePreferences.remove(Keys.legacyGrokApiKey)
                }
            }
        }
        .map { preferences ->
            val displayMode = migrateDisplayMode(
                storedValue = runCatching { preferences[Keys.displayMode] }.getOrNull(),
                legacyShowOriginal = runCatching { preferences[Keys.showOriginal] }.getOrNull(),
            )
            AppSettings(
                serverBaseUrl = migrateStoredServerBaseUrl(
                    storedValue = runCatching { preferences[Keys.serverBaseUrl] }.getOrNull(),
                    explicitlyConfigured = runCatching {
                        preferences[Keys.serverBaseUrlConfigured]
                    }.getOrNull(),
                ),
                apiToken = runCatching { preferences[Keys.apiToken] }.getOrNull().orEmpty(),
                translationModel = runCatching { preferences[Keys.translationModel] }
                    .getOrNull()
                    ?: DEFAULT_TRANSLATION_MODEL,
                sourceLanguage = runCatching { preferences[Keys.sourceLanguage] }
                    .getOrNull()
                    ?: DEFAULT_SOURCE_LANGUAGE,
                targetLanguage = runCatching { preferences[Keys.targetLanguage] }
                    .getOrNull()
                    ?: DEFAULT_TARGET_LANGUAGE,
                displayMode = displayMode,
                translationProvider = TranslationProvider.fromStored(
                    runCatching { preferences[Keys.translationProvider] }.getOrNull(),
                ),
                novelTerminologyMemoryEnabled = runCatching {
                    preferences[Keys.novelTerminologyMemoryEnabled]
                }.getOrNull() ?: true,
            )
        }

    override suspend fun write(settings: AppSettings) {
        dataStore.edit { preferences ->
            preferences[Keys.serverBaseUrl] = settings.serverBaseUrl
            preferences[Keys.serverBaseUrlConfigured] = settings.serverBaseUrl.isNotBlank()
            preferences[Keys.apiToken] = settings.apiToken
            preferences[Keys.translationModel] = settings.translationModel
            preferences[Keys.sourceLanguage] = settings.sourceLanguage
            preferences[Keys.targetLanguage] = settings.targetLanguage
            preferences[Keys.displayMode] = settings.displayMode.name
            preferences[Keys.translationProvider] = settings.translationProvider.name
            preferences[Keys.novelTerminologyMemoryEnabled] = settings.novelTerminologyMemoryEnabled
            preferences.remove(Keys.legacyGeminiApiKey)
            preferences.remove(Keys.legacyOpenAiApiKey)
            preferences.remove(Keys.legacyGrokApiKey)
            // Keep the old key coherent for downgrade compatibility.
            preferences[Keys.showOriginal] =
                settings.displayMode != TranslationDisplayPreference.TRANSLATION
        }
    }
}

/**
 * Earlier releases supplied a cleartext VPN endpoint. A missing marker replaces
 * that insecure default with the HTTPS-only setup placeholder. Explicit legacy
 * values are retained here and then rejected by [sanitizeStoredSettings].
 */
internal fun migrateStoredServerBaseUrl(
    storedValue: String?,
    explicitlyConfigured: Boolean?,
): String = when {
    explicitlyConfigured == true -> storedValue.orEmpty()
    storedValue == LEGACY_ASSUMED_SERVER_BASE_URL ||
        storedValue == LEGACY_INSECURE_SERVER_BASE_URL -> DEFAULT_SERVER_BASE_URL
    else -> storedValue ?: DEFAULT_SERVER_BASE_URL
}

internal fun migrateDisplayMode(
    storedValue: String?,
    legacyShowOriginal: Boolean?,
): TranslationDisplayPreference {
    val stored = storedValue?.trim()?.uppercase()?.let { value ->
        TranslationDisplayPreference.entries.firstOrNull { it.name == value }
    }
    return stored ?: when (legacyShowOriginal) {
        false -> TranslationDisplayPreference.TRANSLATION
        true, null -> TranslationDisplayPreference.BILINGUAL
    }
}

class SettingsRepository private constructor(
    private val store: SettingsStore,
) {
    constructor(context: Context) : this(DataStoreSettingsStore(context.applicationContext))

    internal constructor(store: SettingsStore, testOnly: Unit = Unit) : this(store)

    /**
     * Every value emitted to callers is normalized. Missing keys from installations created by
     * older releases naturally use [AppSettings] defaults, while malformed persisted values are
     * repaired in memory without overwriting the underlying file during a read.
     */
    val settings: Flow<AppSettings> = store.settings
        .map(::sanitizeStoredSettings)
        .distinctUntilChanged()

    /** Updates only the connection fields so legacy callers do not reset translation choices. */
    suspend fun save(serverBaseUrl: String, apiToken: String): AppSettings {
        return save(
            settings.first().copy(
                serverBaseUrl = serverBaseUrl,
                apiToken = apiToken,
            ),
        )
    }

    suspend fun save(settings: AppSettings): AppSettings {
        val normalized = normalize(settings)
        store.write(normalized)
        return normalized
    }

    fun normalize(settings: AppSettings): AppSettings = validateSettings(settings)

    suspend fun saveTranslationSettings(
        translationModel: String,
        sourceLanguage: String,
        targetLanguage: String,
        displayMode: TranslationDisplayPreference,
    ): AppSettings {
        return save(
            settings.first().copy(
                translationModel = translationModel,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                displayMode = displayMode,
            ),
        )
    }

    suspend fun reset(): AppSettings = AppSettings().also { store.write(it) }
}

private fun validateSettings(settings: AppSettings): AppSettings {
    val model = settings.translationModel.trim()
    val sourceLanguage = settings.sourceLanguage.trim()
    val targetLanguage = settings.targetLanguage.trim()
    require(model.isNotEmpty()) { "請選擇翻譯模型" }
    require(
        settings.translationProvider == TranslationProvider.LOCAL_SERVER ||
            settings.translationProvider.acceptsDiscoveredModel(model),
    ) { "所選模型不適用於目前的翻譯服務" }
    require(sourceLanguage.isNotEmpty()) { "請選擇來源語言" }
    require(targetLanguage.isNotEmpty()) { "請選擇目標語言" }
    val serverBaseUrl = normalizeBaseUrl(settings.serverBaseUrl)
    val apiToken = settings.apiToken.trim()
    require(!settings.translationProvider.usesGatewayProvider || apiToken.isNotEmpty()) {
        "使用遠端翻譯 Provider 前，請輸入翻譯伺服器 Token"
    }
    return settings.copy(
        serverBaseUrl = serverBaseUrl,
        apiToken = apiToken,
        translationModel = model,
        sourceLanguage = sourceLanguage,
        targetLanguage = targetLanguage,
    )
}

internal fun sanitizeStoredSettings(settings: AppSettings): AppSettings {
    val storedModel = settings.translationModel.trim()
    val model = storedModel.takeIf { value ->
        value.isNotEmpty() && (
            settings.translationProvider == TranslationProvider.LOCAL_SERVER ||
                settings.translationProvider.acceptsDiscoveredModel(value)
            )
    } ?: settings.translationProvider.defaultModel
    return settings.copy(
        serverBaseUrl = runCatching { normalizeBaseUrl(settings.serverBaseUrl) }
            .getOrDefault(DEFAULT_SERVER_BASE_URL),
        apiToken = settings.apiToken.trim(),
        translationModel = model,
        sourceLanguage = settings.sourceLanguage.trim()
            .ifEmpty { DEFAULT_SOURCE_LANGUAGE },
        targetLanguage = settings.targetLanguage.trim()
            .ifEmpty { DEFAULT_TARGET_LANGUAGE },
    )
}

fun normalizeBaseUrl(value: String): String {
    val trimmed = value.trim()
    require(trimmed.isNotEmpty()) {
        "請輸入翻譯伺服器的 HTTPS API URL，例如 https://translate.example.com/"
    }
    val parsed = trimmed.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("伺服器網址必須是完整的 HTTP 或 HTTPS URL")
    require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
        "伺服器網址不可包含帳號或密碼"
    }
    require(parsed.query == null && parsed.fragment == null) {
        "伺服器網址不可包含查詢參數或片段"
    }
    require(parsed.isHttps || isLoopbackHttpHost(parsed.host)) {
        "翻譯伺服器必須使用 HTTPS；僅 localhost 或 loopback 位址可使用 HTTP"
    }
    return parsed.newBuilder()
        .encodedPath(if (parsed.encodedPath.endsWith('/')) parsed.encodedPath else "${parsed.encodedPath}/")
        .build()
        .toString()
}

internal fun isLoopbackHttpHost(host: String): Boolean {
    val normalized = host.lowercase().trim('[', ']').trimEnd('.')
    if (normalized == "localhost" || normalized == "::1") return true

    val octets = normalized.split('.').map { it.toIntOrNull() }
    return octets.size == 4 &&
        octets.all { it != null && it in 0..255 } &&
        octets[0] == 127
}
