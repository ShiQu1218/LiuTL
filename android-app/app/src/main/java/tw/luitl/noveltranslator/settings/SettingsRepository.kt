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

const val DEFAULT_SERVER_BASE_URL = "http://10.6.0.1:8787/"
const val DEFAULT_TRANSLATION_MODEL = "qwen3.5-9b"
const val DEFAULT_SOURCE_LANGUAGE = "auto"
const val DEFAULT_TARGET_LANGUAGE = "zh-Hant-TW"

data class AppSettings(
    val serverBaseUrl: String = DEFAULT_SERVER_BASE_URL,
    val apiToken: String = "",
    val translationModel: String = DEFAULT_TRANSLATION_MODEL,
    val sourceLanguage: String = DEFAULT_SOURCE_LANGUAGE,
    val targetLanguage: String = DEFAULT_TARGET_LANGUAGE,
    val showOriginal: Boolean = true,
)

private val Context.dataStore by preferencesDataStore(name = "app_settings")

internal interface SettingsStore {
    val settings: Flow<AppSettings>
    suspend fun write(settings: AppSettings)
}

private class DataStoreSettingsStore(context: Context) : SettingsStore {
    private object Keys {
        val serverBaseUrl = stringPreferencesKey("server_base_url")
        val apiToken = stringPreferencesKey("api_token")
        val translationModel = stringPreferencesKey("translation_model")
        val sourceLanguage = stringPreferencesKey("source_language")
        val targetLanguage = stringPreferencesKey("target_language")
        val showOriginal = booleanPreferencesKey("show_original")
    }

    private val dataStore = context.dataStore

    override val settings: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { preferences ->
            AppSettings(
                serverBaseUrl = runCatching { preferences[Keys.serverBaseUrl] }
                    .getOrNull()
                    ?: DEFAULT_SERVER_BASE_URL,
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
                showOriginal = runCatching { preferences[Keys.showOriginal] }.getOrNull() ?: true,
            )
        }

    override suspend fun write(settings: AppSettings) {
        dataStore.edit { preferences ->
            preferences[Keys.serverBaseUrl] = settings.serverBaseUrl
            preferences[Keys.apiToken] = settings.apiToken
            preferences[Keys.translationModel] = settings.translationModel
            preferences[Keys.sourceLanguage] = settings.sourceLanguage
            preferences[Keys.targetLanguage] = settings.targetLanguage
            preferences[Keys.showOriginal] = settings.showOriginal
        }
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
        showOriginal: Boolean,
    ): AppSettings {
        return save(
            settings.first().copy(
                translationModel = translationModel,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                showOriginal = showOriginal,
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
    require(sourceLanguage.isNotEmpty()) { "請選擇來源語言" }
    require(targetLanguage.isNotEmpty()) { "請選擇目標語言" }
    return settings.copy(
        serverBaseUrl = normalizeBaseUrl(settings.serverBaseUrl),
        apiToken = settings.apiToken.trim(),
        translationModel = model,
        sourceLanguage = sourceLanguage,
        targetLanguage = targetLanguage,
    )
}

internal fun sanitizeStoredSettings(settings: AppSettings): AppSettings {
    return settings.copy(
        serverBaseUrl = runCatching { normalizeBaseUrl(settings.serverBaseUrl) }
            .getOrDefault(DEFAULT_SERVER_BASE_URL),
        apiToken = settings.apiToken.trim(),
        translationModel = settings.translationModel.trim()
            .ifEmpty { DEFAULT_TRANSLATION_MODEL },
        sourceLanguage = settings.sourceLanguage.trim()
            .ifEmpty { DEFAULT_SOURCE_LANGUAGE },
        targetLanguage = settings.targetLanguage.trim()
            .ifEmpty { DEFAULT_TARGET_LANGUAGE },
    )
}

fun normalizeBaseUrl(value: String): String {
    val parsed = value.trim().toHttpUrlOrNull()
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
