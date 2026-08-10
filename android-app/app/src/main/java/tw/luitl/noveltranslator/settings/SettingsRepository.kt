package tw.luitl.noveltranslator.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val DEFAULT_SERVER_BASE_URL = "http://10.6.0.1:8787/"

data class AppSettings(
    val serverBaseUrl: String = DEFAULT_SERVER_BASE_URL,
    val apiToken: String = "",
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
    }

    private val dataStore = context.dataStore

    override val settings: Flow<AppSettings> = dataStore.data.map { preferences ->
        val storedBaseUrl = preferences[Keys.serverBaseUrl] ?: DEFAULT_SERVER_BASE_URL
        AppSettings(
            serverBaseUrl = runCatching { normalizeBaseUrl(storedBaseUrl) }
                .getOrDefault(DEFAULT_SERVER_BASE_URL),
            apiToken = preferences[Keys.apiToken].orEmpty(),
        )
    }

    override suspend fun write(settings: AppSettings) {
        dataStore.edit { preferences ->
            preferences[Keys.serverBaseUrl] = settings.serverBaseUrl
            preferences[Keys.apiToken] = settings.apiToken
        }
    }
}

class SettingsRepository private constructor(
    private val store: SettingsStore,
) {
    constructor(context: Context) : this(DataStoreSettingsStore(context))

    internal constructor(store: SettingsStore, testOnly: Unit = Unit) : this(store)

    val settings: Flow<AppSettings> = store.settings

    suspend fun save(serverBaseUrl: String, apiToken: String): AppSettings {
        val normalized = normalizeBaseUrl(serverBaseUrl)
        val settings = AppSettings(normalized, apiToken.trim())
        store.write(settings)
        return settings
    }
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
