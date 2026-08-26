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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.translation.acceptsDiscoveredModel

// This project uses the WireGuard address of the computer running the translation API.
// It is intentionally not the PiVPN gateway address.
const val DEFAULT_SERVER_BASE_URL = "http://10.119.214.6:8787/"
private const val LEGACY_ASSUMED_SERVER_BASE_URL = "http://10.6.0.1:8787/"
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
    val geminiApiKey: String = "",
    val openAiApiKey: String = "",
    val grokApiKey: String = "",
)

fun AppSettings.apiCredential(): String = when (translationProvider) {
    TranslationProvider.LOCAL_SERVER -> apiToken
    TranslationProvider.GEMINI -> geminiApiKey
    TranslationProvider.OPENAI -> openAiApiKey
    TranslationProvider.GROK -> grokApiKey
}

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
        val geminiApiKey = stringPreferencesKey("gemini_api_key")
        val openAiApiKey = stringPreferencesKey("openai_api_key")
        val grokApiKey = stringPreferencesKey("grok_api_key")
    }

    private val dataStore = context.dataStore

    override val settings: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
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
                geminiApiKey = runCatching { preferences[Keys.geminiApiKey] }
                    .getOrNull()
                    .orEmpty(),
                openAiApiKey = runCatching { preferences[Keys.openAiApiKey] }
                    .getOrNull()
                    .orEmpty(),
                grokApiKey = runCatching { preferences[Keys.grokApiKey] }
                    .getOrNull()
                    .orEmpty(),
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
            preferences[Keys.geminiApiKey] = settings.geminiApiKey
            preferences[Keys.openAiApiKey] = settings.openAiApiKey
            preferences[Keys.grokApiKey] = settings.grokApiKey
            // Keep the old key coherent for downgrade compatibility.
            preferences[Keys.showOriginal] =
                settings.displayMode != TranslationDisplayPreference.TRANSLATION
        }
    }
}

/**
 * Releases before explicit server configuration used the PiVPN gateway as an assumed default.
 * A missing marker therefore replaces only that legacy value with this installation's verified
 * translation-host address. A value saved by this release is marked explicit, so installations
 * that really host the API on the gateway can still use it.
 */
internal fun migrateStoredServerBaseUrl(
    storedValue: String?,
    explicitlyConfigured: Boolean?,
): String = when {
    explicitlyConfigured == true -> storedValue.orEmpty()
    storedValue == LEGACY_ASSUMED_SERVER_BASE_URL -> DEFAULT_SERVER_BASE_URL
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
        val normalized = validateSettings(settings)
        store.write(normalized)
        return normalized
    }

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
    val geminiApiKey = settings.geminiApiKey.trim()
    val openAiApiKey = settings.openAiApiKey.trim()
    val grokApiKey = settings.grokApiKey.trim()
    require(model.isNotEmpty()) { "請選擇翻譯模型" }
    require(
        settings.translationProvider == TranslationProvider.LOCAL_SERVER ||
            settings.translationProvider.acceptsDiscoveredModel(model),
    ) { "所選模型不適用於目前的翻譯服務" }
    require(sourceLanguage.isNotEmpty()) { "請選擇來源語言" }
    require(targetLanguage.isNotEmpty()) { "請選擇目標語言" }
    val selectedApiKey = when (settings.translationProvider) {
        TranslationProvider.LOCAL_SERVER -> null
        TranslationProvider.GEMINI -> geminiApiKey
        TranslationProvider.OPENAI -> openAiApiKey
        TranslationProvider.GROK -> grokApiKey
    }
    require(selectedApiKey == null || selectedApiKey.isNotEmpty()) {
        "請輸入所選翻譯服務的 API 金鑰"
    }
    val serverBaseUrl = if (settings.translationProvider == TranslationProvider.LOCAL_SERVER) {
        normalizeBaseUrl(settings.serverBaseUrl)
    } else {
        runCatching { normalizeBaseUrl(settings.serverBaseUrl) }
            .getOrDefault(DEFAULT_SERVER_BASE_URL)
    }
    return settings.copy(
        serverBaseUrl = serverBaseUrl,
        apiToken = settings.apiToken.trim(),
        translationModel = model,
        sourceLanguage = sourceLanguage,
        targetLanguage = targetLanguage,
        geminiApiKey = geminiApiKey,
        openAiApiKey = openAiApiKey,
        grokApiKey = grokApiKey,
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
        geminiApiKey = settings.geminiApiKey.trim(),
        openAiApiKey = settings.openAiApiKey.trim(),
        grokApiKey = settings.grokApiKey.trim(),
    )
}

fun normalizeBaseUrl(value: String): String {
    val trimmed = value.trim()
    require(trimmed.isNotEmpty()) {
        "請輸入翻譯主機的 VPN／LAN API URL，例如 http://10.x.x.x:8787/"
    }
    val parsed = trimmed.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("伺服器網址必須是完整的 HTTP 或 HTTPS URL")
    require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
        "伺服器網址不可包含帳號或密碼"
    }
    require(parsed.query == null && parsed.fragment == null) {
        "伺服器網址不可包含查詢參數或片段"
    }
    require(parsed.isHttps || isPrivateHttpHost(parsed.host)) {
        "HTTP 伺服器僅限 localhost、.local 或私有網路 IP；公開主機請使用 HTTPS"
    }
    return parsed.newBuilder()
        .encodedPath(if (parsed.encodedPath.endsWith('/')) parsed.encodedPath else "${parsed.encodedPath}/")
        .build()
        .toString()
}

internal fun isPrivateHttpHost(host: String): Boolean {
    val normalized = host.lowercase().trim('[', ']')
    if (normalized == "localhost" || normalized.endsWith(".local")) return true

    val octets = normalized.split('.').map { it.toIntOrNull() }
    if (octets.size == 4 && octets.all { it != null && it in 0..255 }) {
        val first = octets[0]!!
        val second = octets[1]!!
        return first == 10 ||
            first == 127 ||
            (first == 172 && second in 16..31) ||
            (first == 192 && second == 168) ||
            (first == 100 && second in 64..127) ||
            (first == 169 && second == 254)
    }

    if (!normalized.contains(':')) return false
    return normalized == "::1" ||
        normalized.startsWith("fc") ||
        normalized.startsWith("fd") ||
        normalized.matches(Regex("^fe[89ab].*"))
}
