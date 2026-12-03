package tw.luitl.noveltranslator.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import tw.luitl.noveltranslator.translation.TranslationProvider
import tw.luitl.noveltranslator.translation.acceptsModelName
import tw.luitl.noveltranslator.local.LocalModelSettings

// Fresh installs have no server: each user points the app at their own deployment.
const val DEFAULT_SERVER_BASE_URL = ""
// Devices still holding the original author's retired endpoints keep working by moving
// to that deployment's current Tailscale Serve URL; nobody else is migrated here.
internal const val LEGACY_DEPLOYMENT_SERVER_BASE_URL = "https://luis.tail640157.ts.net/"
private val LEGACY_SERVER_BASE_URLS = setOf(
    "https://translation.example.invalid/",
    "https://luistl.duckdns.org/",
    "http://10.6.0.1:8787/",
    "http://10.119.214.6:8787/",
)
const val DEFAULT_TRANSLATION_MODEL = "qwen3.5-9b"
const val DEFAULT_SOURCE_LANGUAGE = "auto"
const val DEFAULT_TARGET_LANGUAGE = "zh-Hant-TW"
private const val MAX_SAVED_MODEL_NAMES_PER_PROVIDER = 50

enum class TranslationDisplayPreference {
    ORIGINAL,
    BILINGUAL,
    TRANSLATION,
}

data class AppSettings(
    val serverBaseUrl: String = DEFAULT_SERVER_BASE_URL,
    val apiToken: String = "",
    val translationModel: String = TranslationProvider.ON_DEVICE.defaultModel,
    val sourceLanguage: String = DEFAULT_SOURCE_LANGUAGE,
    val targetLanguage: String = DEFAULT_TARGET_LANGUAGE,
    val displayMode: TranslationDisplayPreference = TranslationDisplayPreference.BILINGUAL,
    val translationProvider: TranslationProvider = TranslationProvider.ON_DEVICE,
    /** Enables scoped novel terminology lookup and candidate retention. */
    val novelTerminologyMemoryEnabled: Boolean = true,
    /** Manually entered cloud model identifiers, scoped to their selected provider. */
    val savedModelNames: Map<TranslationProvider, List<String>> = emptyMap(),
    /** Endpoint and key of the direct OpenAI-compatible provider; never shared with the server. */
    val directApiBaseUrl: String = "",
    val directApiKey: String = "",
)

/** Settings for in-app GitHub Releases update checking and optional private-repo auth. */
data class AppUpdateSettings(
    val githubUpdateToken: String = "",
    val autoCheckUpdates: Boolean = true,
    val lastUpdateCheckEpochMs: Long = 0L,
    val skippedUpdateVersion: String = "",
)

/** The base URL that requests for the selected provider go to. */
val AppSettings.requestBaseUrl: String
    get() = if (translationProvider.isDirectApi) directApiBaseUrl else serverBaseUrl

/** The bearer credential sent with requests for the selected provider. */
val AppSettings.requestApiToken: String
    get() = if (translationProvider.isDirectApi) directApiKey else apiToken

private val TranslationProvider.isDirectApi: Boolean
    get() = this == TranslationProvider.OPENAI_COMPATIBLE

/**
 * Releases before the direct credential slot stored the direct provider's URL and key in the
 * server fields. Move them out so a later switch to a server provider cannot reuse them.
 */
internal fun splitLegacyDirectApiCredentials(
    settings: AppSettings,
    directCredentialsStored: Boolean,
): AppSettings =
    if (directCredentialsStored || !settings.translationProvider.isDirectApi) {
        settings
    } else {
        settings.copy(
            serverBaseUrl = "",
            apiToken = "",
            directApiBaseUrl = settings.serverBaseUrl,
            directApiKey = settings.apiToken,
        )
    }

@Serializable
private data class StoredModelName(
    val provider: String,
    val model: String,
)

private val savedModelNamesJson = Json {
    ignoreUnknownKeys = true
}

private val Context.dataStore by preferencesDataStore(name = "app_settings")

internal interface SettingsStore {
    val settings: Flow<AppSettings>
    suspend fun write(settings: AppSettings)
    val localModels: Flow<LocalModelSettings>
    suspend fun updateLocalModels(transform: (LocalModelSettings) -> LocalModelSettings)
    val updateSettings: Flow<AppUpdateSettings>
    suspend fun updateAppUpdateSettings(transform: (AppUpdateSettings) -> AppUpdateSettings)
}

internal class DataStoreSettingsStore(
    private val dataStore: DataStore<Preferences>,
    private val secretCipher: SecretCipher,
) : SettingsStore {
    constructor(context: Context) : this(context.dataStore, KeystoreSecretCipher())
    private object Keys {
        val serverBaseUrl = stringPreferencesKey("server_base_url")
        val serverBaseUrlConfigured = booleanPreferencesKey("server_base_url_configured")
        val directApiBaseUrl = stringPreferencesKey("direct_api_base_url")
        val apiToken = SecretKeys(
            encrypted = stringPreferencesKey("api_token_encrypted"),
            legacyPlaintext = stringPreferencesKey("api_token"),
        )
        val directApiKey = SecretKeys(
            encrypted = stringPreferencesKey("direct_api_key_encrypted"),
            legacyPlaintext = stringPreferencesKey("direct_api_key"),
        )
        val translationModel = stringPreferencesKey("translation_model")
        val sourceLanguage = stringPreferencesKey("source_language")
        val targetLanguage = stringPreferencesKey("target_language")
        val displayMode = stringPreferencesKey("display_mode")
        val showOriginal = booleanPreferencesKey("show_original")
        val translationProvider = stringPreferencesKey("translation_provider")
        val novelTerminologyMemoryEnabled = booleanPreferencesKey("novel_terminology_memory_enabled")
        val savedModelNames = stringPreferencesKey("saved_model_names")
        val localModels = stringPreferencesKey("local_models")
        val githubUpdateToken = SecretKeys(
            encrypted = stringPreferencesKey("github_update_token_encrypted"),
            legacyPlaintext = null,
        )
        val autoCheckUpdates = booleanPreferencesKey("auto_check_updates")
        val lastUpdateCheckEpochMs = longPreferencesKey("last_update_check_epoch_ms")
        val skippedUpdateVersion = stringPreferencesKey("skipped_update_version")
        // Version 0.2.4 stored cloud API keys in the app. Remove these legacy keys as
        // soon as settings are opened; cloud credentials now live only on the server.
        val legacyGeminiApiKey = stringPreferencesKey("gemini_api_key")
        val legacyOpenAiApiKey = stringPreferencesKey("openai_api_key")
        val legacyGrokApiKey = stringPreferencesKey("grok_api_key")
    }

    override val localModels: Flow<LocalModelSettings> = dataStore.data
        .map { decodeLocalModelSettings(it[Keys.localModels]) }

    override suspend fun updateLocalModels(transform: (LocalModelSettings) -> LocalModelSettings) {
        dataStore.edit { preferences ->
            preferences[Keys.localModels] = savedModelNamesJson.encodeToString(
                transform(decodeLocalModelSettings(preferences[Keys.localModels])),
            )
        }
    }

    override val updateSettings: Flow<AppUpdateSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map(::readUpdateSettings)

    override suspend fun updateAppUpdateSettings(
        transform: (AppUpdateSettings) -> AppUpdateSettings,
    ) {
        dataStore.edit { preferences ->
            val updated = transform(readUpdateSettings(preferences))
            writeSecret(preferences, Keys.githubUpdateToken, updated.githubUpdateToken.trim())
            preferences[Keys.autoCheckUpdates] = updated.autoCheckUpdates
            preferences[Keys.lastUpdateCheckEpochMs] = updated.lastUpdateCheckEpochMs.coerceAtLeast(0L)
            val skipped = updated.skippedUpdateVersion.trim()
            if (skipped.isEmpty()) {
                preferences.remove(Keys.skippedUpdateVersion)
            } else {
                preferences[Keys.skippedUpdateVersion] = skipped
            }
        }
    }

    private fun readUpdateSettings(preferences: Preferences): AppUpdateSettings = AppUpdateSettings(
        githubUpdateToken = readSecret(preferences, Keys.githubUpdateToken).trim(),
        autoCheckUpdates = runCatching { preferences[Keys.autoCheckUpdates] }.getOrNull() ?: true,
        lastUpdateCheckEpochMs = runCatching { preferences[Keys.lastUpdateCheckEpochMs] }
            .getOrNull()?.coerceAtLeast(0L) ?: 0L,
        skippedUpdateVersion = runCatching { preferences[Keys.skippedUpdateVersion] }
            .getOrNull()?.trim().orEmpty(),
    )

    override val settings: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .onEach { preferences ->
            val storedServerBaseUrl = runCatching {
                preferences[Keys.serverBaseUrl]
            }.getOrNull()
            val migrateServerBaseUrl = requiresStoredServerBaseUrlMigration(
                storedServerBaseUrl,
            )
            val splitDirectCredentials = !hasDirectCredentials(preferences) &&
                TranslationProvider.fromStored(
                    runCatching { preferences[Keys.translationProvider] }.getOrNull(),
                ) == TranslationProvider.OPENAI_COMPATIBLE
            val hasLegacyPlaintextSecret = listOf(Keys.apiToken, Keys.directApiKey).any {
                val legacyKey = it.legacyPlaintext ?: return@any false
                runCatching { preferences[legacyKey] }.getOrNull() != null
            }
            if (
                preferences[Keys.legacyGeminiApiKey] != null ||
                preferences[Keys.legacyOpenAiApiKey] != null ||
                preferences[Keys.legacyGrokApiKey] != null ||
                migrateServerBaseUrl ||
                splitDirectCredentials ||
                hasLegacyPlaintextSecret
            ) {
                dataStore.edit { mutablePreferences ->
                    mutablePreferences.remove(Keys.legacyGeminiApiKey)
                    mutablePreferences.remove(Keys.legacyOpenAiApiKey)
                    mutablePreferences.remove(Keys.legacyGrokApiKey)
                    if (migrateServerBaseUrl) {
                        mutablePreferences[Keys.serverBaseUrl] = LEGACY_DEPLOYMENT_SERVER_BASE_URL
                        mutablePreferences[Keys.serverBaseUrlConfigured] = true
                    }
                    // Re-check inside the transaction so a concurrent write is never undone.
                    if (splitDirectCredentials && !hasDirectCredentials(mutablePreferences)) {
                        mutablePreferences[Keys.directApiBaseUrl] =
                            mutablePreferences[Keys.serverBaseUrl].orEmpty()
                        // Move the stored value as-is: ciphertext stays ciphertext (same key),
                        // plaintext is encrypted by the migration below.
                        moveSecret(mutablePreferences, from = Keys.apiToken, to = Keys.directApiKey)
                        mutablePreferences[Keys.serverBaseUrl] = ""
                        mutablePreferences[Keys.serverBaseUrlConfigured] = false
                    }
                    migrateLegacySecret(mutablePreferences, Keys.apiToken)
                    migrateLegacySecret(mutablePreferences, Keys.directApiKey)
                }
            }
        }
        .map { preferences ->
            val displayMode = migrateDisplayMode(
                storedValue = runCatching { preferences[Keys.displayMode] }.getOrNull(),
                legacyShowOriginal = runCatching { preferences[Keys.showOriginal] }.getOrNull(),
            )
            val stored = AppSettings(
                serverBaseUrl = migrateStoredServerBaseUrl(
                    storedValue = runCatching { preferences[Keys.serverBaseUrl] }.getOrNull(),
                    explicitlyConfigured = runCatching {
                        preferences[Keys.serverBaseUrlConfigured]
                    }.getOrNull(),
                ),
                apiToken = readSecret(preferences, Keys.apiToken),
                translationModel = runCatching { preferences[Keys.translationModel] }
                    .getOrNull()
                    ?: TranslationProvider.fromStored(
                        runCatching { preferences[Keys.translationProvider] }.getOrNull(),
                    ).defaultModel,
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
                savedModelNames = decodeSavedModelNames(
                    runCatching { preferences[Keys.savedModelNames] }.getOrNull(),
                ),
                directApiBaseUrl = runCatching { preferences[Keys.directApiBaseUrl] }
                    .getOrNull().orEmpty(),
                directApiKey = readSecret(preferences, Keys.directApiKey),
            )
            splitLegacyDirectApiCredentials(stored, hasDirectCredentials(preferences))
        }

    private fun hasDirectCredentials(preferences: Preferences): Boolean = runCatching {
        val legacyKey = Keys.directApiKey.legacyPlaintext
        preferences[Keys.directApiBaseUrl] != null ||
            preferences[Keys.directApiKey.encrypted] != null ||
            (legacyKey != null && preferences[legacyKey] != null)
    }.getOrDefault(false)

    override suspend fun write(settings: AppSettings) {
        dataStore.edit { preferences ->
            preferences[Keys.serverBaseUrl] = settings.serverBaseUrl
            preferences[Keys.serverBaseUrlConfigured] = settings.serverBaseUrl.isNotBlank()
            writeSecret(preferences, Keys.apiToken, settings.apiToken)
            preferences[Keys.directApiBaseUrl] = settings.directApiBaseUrl
            writeSecret(preferences, Keys.directApiKey, settings.directApiKey)
            preferences[Keys.translationModel] = settings.translationModel
            preferences[Keys.sourceLanguage] = settings.sourceLanguage
            preferences[Keys.targetLanguage] = settings.targetLanguage
            preferences[Keys.displayMode] = settings.displayMode.name
            preferences[Keys.translationProvider] = settings.translationProvider.name
            preferences[Keys.novelTerminologyMemoryEnabled] = settings.novelTerminologyMemoryEnabled
            val savedModelNames = encodeSavedModelNames(settings.savedModelNames)
            if (savedModelNames == null) {
                preferences.remove(Keys.savedModelNames)
            } else {
                preferences[Keys.savedModelNames] = savedModelNames
            }
            preferences.remove(Keys.legacyGeminiApiKey)
            preferences.remove(Keys.legacyOpenAiApiKey)
            preferences.remove(Keys.legacyGrokApiKey)
            // Keep the old key coherent for downgrade compatibility.
            preferences[Keys.showOriginal] =
                settings.displayMode != TranslationDisplayPreference.TRANSLATION
        }
    }

    /**
     * A secret whose Keystore key is gone (app data restored onto another device, key
     * invalidated) cannot be recovered; reading it as empty asks the user to enter it again
     * instead of making every settings read fail.
     */
    private fun readSecret(preferences: Preferences, keys: SecretKeys): String {
        val encrypted = runCatching { preferences[keys.encrypted] }.getOrNull()
        if (encrypted != null) {
            return runCatching { secretCipher.decrypt(encrypted) }.getOrDefault("")
        }
        // Only visible until the migration edit in [settings] completes.
        val legacyKey = keys.legacyPlaintext ?: return ""
        return runCatching { preferences[legacyKey] }.getOrNull().orEmpty()
    }

    /**
     * Reads the legacy value from the edit's own snapshot so a concurrent save is never
     * overwritten. If the Keystore cannot encrypt right now, the plaintext stays (it is
     * still readable) and migration is retried on the next read instead of failing settings.
     */
    private fun migrateLegacySecret(preferences: MutablePreferences, keys: SecretKeys) {
        val legacyKey = keys.legacyPlaintext ?: return
        val legacy = preferences[legacyKey] ?: return
        runCatching { writeSecret(preferences, keys, legacy) }
    }

    private fun writeSecret(preferences: MutablePreferences, keys: SecretKeys, value: String) {
        val stored = preferences[keys.encrypted]
        when {
            value.isNotEmpty() -> preferences[keys.encrypted] = secretCipher.encrypt(value)
            // An undecryptable value read back as "" must not be erased by an unrelated save:
            // the failure may be transient and the ciphertext reveals nothing.
            stored != null && runCatching { secretCipher.decrypt(stored) }.isFailure -> Unit
            else -> preferences.remove(keys.encrypted)
        }
        keys.legacyPlaintext?.let { preferences.remove(it) }
    }

    private fun moveSecret(preferences: MutablePreferences, from: SecretKeys, to: SecretKeys) {
        preferences[from.encrypted]?.let { preferences[to.encrypted] = it }
        val fromLegacy = from.legacyPlaintext
        val toLegacy = to.legacyPlaintext
        if (fromLegacy != null && toLegacy != null) {
            preferences[fromLegacy]?.let { preferences[toLegacy] = it }
        }
        preferences.remove(from.encrypted)
        fromLegacy?.let { preferences.remove(it) }
    }
}

/** Where one credential lives: its encrypted value, and optional plaintext key of releases <= 0.2.5. */
private class SecretKeys(
    val encrypted: Preferences.Key<String>,
    val legacyPlaintext: Preferences.Key<String>? = null,
)

/**
 * Earlier releases used PiVPN-era private IP or DuckDNS endpoints. Those known
 * deployment values always migrate to the current Tailscale Serve MagicDNS URL;
 * unrelated user-configured HTTPS servers remain unchanged.
 */
internal fun migrateStoredServerBaseUrl(
    storedValue: String?,
    explicitlyConfigured: Boolean?,
): String {
    val normalizedStoredValue = storedValue?.trim()
    return when {
        requiresStoredServerBaseUrlMigration(normalizedStoredValue) ->
            LEGACY_DEPLOYMENT_SERVER_BASE_URL
        explicitlyConfigured == true -> normalizedStoredValue.orEmpty()
        else -> normalizedStoredValue ?: DEFAULT_SERVER_BASE_URL
    }
}

internal fun requiresStoredServerBaseUrlMigration(storedValue: String?): Boolean =
    storedValue
        ?.trim()
        ?.toHttpUrlOrNull()
        ?.takeIf { url ->
            url.username.isEmpty() &&
                url.password.isEmpty() &&
                url.query == null &&
                url.fragment == null &&
                url.encodedPath == "/"
        }
        ?.toString() in LEGACY_SERVER_BASE_URLS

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

    val localModels: Flow<LocalModelSettings> = store.localModels.distinctUntilChanged()

    suspend fun updateLocalModels(transform: (LocalModelSettings) -> LocalModelSettings) {
        store.updateLocalModels(transform)
    }

    val updateSettings: Flow<AppUpdateSettings> = store.updateSettings.distinctUntilChanged()

    suspend fun updateAppUpdateSettings(transform: (AppUpdateSettings) -> AppUpdateSettings) {
        store.updateAppUpdateSettings(transform)
    }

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

internal fun decodeLocalModelSettings(value: String?): LocalModelSettings =
    value?.let { savedModelNamesJson.decodeFromString<LocalModelSettings>(it) } ?: LocalModelSettings()

private fun validateSettings(settings: AppSettings): AppSettings {
    val model = settings.translationModel.trim()
    val savedModelNames = normalizeSavedModelNames(settings.savedModelNames)
    val sourceLanguage = settings.sourceLanguage.trim()
    val targetLanguage = settings.targetLanguage.trim()
    require(settings.translationProvider == TranslationProvider.ON_DEVICE || model.isNotEmpty()) {
        "請選擇翻譯模型"
    }
    require(
        settings.translationProvider == TranslationProvider.ON_DEVICE ||
            settings.translationProvider == TranslationProvider.LOCAL_SERVER ||
            settings.translationProvider.acceptsModelName(model),
    ) { "所選模型不適用於目前的翻譯服務" }
    require(sourceLanguage.isNotEmpty()) { "請選擇來源語言" }
    require(targetLanguage.isNotEmpty()) { "請選擇目標語言" }
    val provider = settings.translationProvider
    val usesServer = provider != TranslationProvider.ON_DEVICE && !provider.isDirectApi
    val serverBaseUrl = if (usesServer) {
        normalizeBaseUrl(settings.serverBaseUrl)
    } else {
        settings.serverBaseUrl
    }
    val directApiBaseUrl = if (provider.isDirectApi) {
        normalizeBaseUrl(settings.directApiBaseUrl)
    } else {
        settings.directApiBaseUrl
    }
    val apiToken = settings.apiToken.trim()
    val directApiKey = settings.directApiKey.trim()
    require(!provider.isDirectApi || directApiKey.isNotEmpty()) {
        "使用 OpenAI 相容 API 前，請輸入 API 金鑰"
    }
    require(!usesServer || !provider.usesGatewayProvider || apiToken.isNotEmpty()) {
        "使用遠端翻譯 Provider 前，請輸入翻譯伺服器 Token"
    }
    return settings.copy(
        serverBaseUrl = serverBaseUrl,
        apiToken = apiToken,
        directApiBaseUrl = directApiBaseUrl,
        directApiKey = directApiKey,
        translationModel = model,
        sourceLanguage = sourceLanguage,
        targetLanguage = targetLanguage,
        savedModelNames = savedModelNames,
    )
}

internal fun sanitizeStoredSettings(settings: AppSettings): AppSettings {
    val storedModel = settings.translationModel.trim()
    val savedModelNames = normalizeSavedModelNames(settings.savedModelNames)
    val model = storedModel.takeIf { value ->
        value.isNotEmpty() && (
            settings.translationProvider == TranslationProvider.ON_DEVICE ||
                settings.translationProvider == TranslationProvider.LOCAL_SERVER ||
                settings.translationProvider.acceptsModelName(value)
            )
    } ?: settings.translationProvider.defaultModel
    return settings.copy(
        serverBaseUrl = runCatching { normalizeBaseUrl(settings.serverBaseUrl) }
            .getOrDefault(DEFAULT_SERVER_BASE_URL),
        apiToken = settings.apiToken.trim(),
        directApiBaseUrl = runCatching { normalizeBaseUrl(settings.directApiBaseUrl) }
            .getOrDefault(""),
        directApiKey = settings.directApiKey.trim(),
        translationModel = model,
        sourceLanguage = settings.sourceLanguage.trim()
            .ifEmpty { DEFAULT_SOURCE_LANGUAGE },
        targetLanguage = settings.targetLanguage.trim()
            .ifEmpty { DEFAULT_TARGET_LANGUAGE },
        savedModelNames = savedModelNames,
    )
}

/** Adds a manually entered model at the top of its provider-specific saved list. */
internal fun savedModelNamesWith(
    savedModelNames: Map<TranslationProvider, List<String>>,
    provider: TranslationProvider,
    modelName: String,
): Map<TranslationProvider, List<String>> {
    val normalized = normalizeSavedModelNames(savedModelNames)
    val model = modelName.trim()
    if (!provider.usesCloudProvider || !provider.acceptsModelName(model)) {
        return normalized
    }
    val models = listOf(model) + normalized[provider].orEmpty().filterNot {
        it.equals(model, ignoreCase = true)
    }
    return normalized + (provider to models.take(MAX_SAVED_MODEL_NAMES_PER_PROVIDER))
}

internal fun normalizeSavedModelNames(
    savedModelNames: Map<TranslationProvider, List<String>>,
): Map<TranslationProvider, List<String>> {
    val normalized = linkedMapOf<TranslationProvider, List<String>>()
    savedModelNames.forEach { (provider, models) ->
        if (!provider.usesCloudProvider) return@forEach
        val accepted = models.asSequence()
            .map(String::trim)
            .filter(provider::acceptsModelName)
            .distinctBy(String::lowercase)
            .take(MAX_SAVED_MODEL_NAMES_PER_PROVIDER)
            .toList()
        if (accepted.isNotEmpty()) {
            normalized[provider] = accepted
        }
    }
    return normalized
}

private fun decodeSavedModelNames(
    storedValue: String?,
): Map<TranslationProvider, List<String>> {
    val entries = storedValue?.takeIf(String::isNotBlank)?.let { value ->
        runCatching {
            savedModelNamesJson.decodeFromString<List<StoredModelName>>(value)
        }.getOrDefault(emptyList())
    }.orEmpty()
    val savedModelNames = linkedMapOf<TranslationProvider, MutableList<String>>()
    entries.forEach { entry ->
        val provider = TranslationProvider.entries.firstOrNull {
            it.wireName == entry.provider.trim().lowercase()
        } ?: return@forEach
        savedModelNames.getOrPut(provider) { mutableListOf() }.add(entry.model)
    }
    return normalizeSavedModelNames(savedModelNames)
}

private fun encodeSavedModelNames(
    savedModelNames: Map<TranslationProvider, List<String>>,
): String? {
    val entries = normalizeSavedModelNames(savedModelNames)
        .flatMap { (provider, models) ->
            models.map { model ->
                StoredModelName(provider = provider.wireName, model = model)
            }
        }
    return entries.takeIf { it.isNotEmpty() }?.let {
        savedModelNamesJson.encodeToString(it)
    }
}

fun normalizeBaseUrl(value: String): String {
    val trimmed = value.trim()
    require(trimmed.isNotEmpty()) {
        "請輸入翻譯伺服器的 Tailscale Serve HTTPS API URL，例如 https://<your-host>.ts.net/"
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
