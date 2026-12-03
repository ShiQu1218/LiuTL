package tw.luitl.noveltranslator.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.luitl.noveltranslator.translation.TranslationProvider
import java.util.Base64

class SecretStorageTest {
    @get:Rule val temporary = TemporaryFolder()

    private val job = Job()
    private val dataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
            temporary.root.resolve("settings.preferences_pb")
        }
    }

    @After
    fun tearDown() = runBlocking {
        job.cancel()
        job.join()
    }

    private fun rawValues(): Collection<Any> = runBlocking { dataStore.data.first().asMap().values }

    @Test
    fun `saved api token is never persisted in plaintext`() = runBlocking {
        val repository = SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher))

        repository.save(
            AppSettings(
                serverBaseUrl = "https://gateway.example/",
                apiToken = "server-secret-token",
                translationProvider = TranslationProvider.LOCAL_SERVER,
                translationModel = "qwen3.5-9b",
            ),
        )

        assertFalse(rawValues().any { it.toString().contains("server-secret-token") })
        assertEquals("server-secret-token", repository.settings.first().apiToken)
    }

    @Test
    fun `legacy plaintext api token is migrated to encrypted storage`() = runBlocking {
        dataStore.edit { it[stringPreferencesKey("api_token")] = "legacy-plain-token" }

        val settings = SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher))
            .settings.first()

        assertEquals("legacy-plain-token", settings.apiToken)
        val stored = dataStore.data.first()
        assertNull(stored[stringPreferencesKey("api_token")])
        assertFalse(rawValues().any { it.toString().contains("legacy-plain-token") })
    }

    @Test
    fun `undecryptable token reads as empty instead of failing settings`() = runBlocking {
        SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher)).save(
            AppSettings(apiToken = "token-from-old-key"),
        )

        val settings = SettingsRepository(DataStoreSettingsStore(dataStore, BrokenCipher))
            .settings.first()

        assertEquals("", settings.apiToken)
    }

    @Test
    fun `encrypt failure during migration keeps settings readable and the legacy token`() = runBlocking {
        dataStore.edit { it[stringPreferencesKey("api_token")] = "legacy-plain-token" }

        val settings = SettingsRepository(DataStoreSettingsStore(dataStore, BrokenCipher))
            .settings.first()

        assertEquals("legacy-plain-token", settings.apiToken)
        assertEquals("legacy-plain-token", dataStore.data.first()[stringPreferencesKey("api_token")])
    }

    @Test
    fun `unrelated save after a failed decrypt keeps the stored token`() = runBlocking {
        SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher)).save(
            AppSettings(apiToken = "kept-token"),
        )
        val unavailable = SettingsRepository(DataStoreSettingsStore(dataStore, BrokenCipher))
        unavailable.save(unavailable.settings.first().copy(targetLanguage = "ja"))

        val settings = SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher))
            .settings.first()

        assertEquals("kept-token", settings.apiToken)
        assertEquals("ja", settings.targetLanguage)
    }

    @Test
    fun `direct API key is never persisted in plaintext`() = runBlocking {
        val repository = SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher))

        repository.save(AppSettings(directApiBaseUrl = "https://api.example/v1/", directApiKey = "sk-direct-secret"))

        assertFalse(rawValues().any { it.toString().contains("sk-direct-secret") })
        assertEquals("sk-direct-secret", repository.settings.first().directApiKey)
    }

    @Test
    fun `legacy direct API credentials split into the encrypted direct key`() = runBlocking {
        dataStore.edit {
            it[stringPreferencesKey("server_base_url")] = "https://api.example/v1/"
            it[stringPreferencesKey("api_token")] = "sk-legacy-direct"
            it[stringPreferencesKey("translation_provider")] = TranslationProvider.OPENAI_COMPATIBLE.name
        }

        val settings = SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher))
            .settings.first()

        assertEquals("sk-legacy-direct", settings.directApiKey)
        assertEquals("", settings.apiToken)
        assertFalse(rawValues().any { it.toString().contains("sk-legacy-direct") })
    }

    @Test
    fun `github update token is encrypted at rest and preserved on unrelated saves`() = runBlocking {
        val repository = SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher))

        repository.updateAppUpdateSettings {
            it.copy(
                githubUpdateToken = "github_pat_secret_readonly",
                autoCheckUpdates = false,
                lastUpdateCheckEpochMs = 123456L,
                skippedUpdateVersion = "v0.2.6",
            )
        }

        assertFalse(rawValues().any { it.toString().contains("github_pat_secret_readonly") })
        assertTrue(
            dataStore.data.first()[stringPreferencesKey("github_update_token_encrypted")] != null,
        )
        assertEquals("github_pat_secret_readonly", repository.updateSettings.first().githubUpdateToken)
        assertEquals(false, repository.updateSettings.first().autoCheckUpdates)
        assertEquals(123456L, repository.updateSettings.first().lastUpdateCheckEpochMs)
        assertEquals("v0.2.6", repository.updateSettings.first().skippedUpdateVersion)

        // Unrelated AppSettings save must preserve encrypted GitHub token and update settings.
        repository.save(AppSettings(targetLanguage = "ja"))
        val afterUnrelated = repository.updateSettings.first()
        assertEquals("github_pat_secret_readonly", afterUnrelated.githubUpdateToken)
        assertEquals(false, afterUnrelated.autoCheckUpdates)
        assertEquals(123456L, afterUnrelated.lastUpdateCheckEpochMs)
        assertEquals("v0.2.6", afterUnrelated.skippedUpdateVersion)

        // Undecryptable GitHub token reads as empty and is preserved on unrelated update save.
        val unavailable = SettingsRepository(DataStoreSettingsStore(dataStore, BrokenCipher))
        assertEquals("", unavailable.updateSettings.first().githubUpdateToken)
        unavailable.updateAppUpdateSettings { it.copy(autoCheckUpdates = true) }

        val recovered = SettingsRepository(DataStoreSettingsStore(dataStore, ReversingCipher))
            .updateSettings.first()
        assertEquals("github_pat_secret_readonly", recovered.githubUpdateToken)
        assertEquals(true, recovered.autoCheckUpdates)
    }
}

/** Reversible test cipher whose output never contains the plaintext. */
private object ReversingCipher : SecretCipher {
    override fun encrypt(plaintext: String): String =
        Base64.getEncoder().encodeToString(plaintext.reversed().toByteArray())

    override fun decrypt(ciphertext: String): String =
        String(Base64.getDecoder().decode(ciphertext)).reversed()
}

/** Simulates a Keystore key that no longer exists, e.g. after the app data was restored elsewhere. */
private object BrokenCipher : SecretCipher {
    override fun encrypt(plaintext: String): String = error("key unavailable")
    override fun decrypt(ciphertext: String): String = throw java.security.GeneralSecurityException("key unavailable")
}
