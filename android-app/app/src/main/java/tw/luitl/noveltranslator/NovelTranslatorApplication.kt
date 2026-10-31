package tw.luitl.noveltranslator

import android.app.Application
import androidx.room.Room
import okhttp3.OkHttpClient
import tw.luitl.noveltranslator.browser.BrowserRepository
import tw.luitl.noveltranslator.browser.PersistentWebViewStateStore
import tw.luitl.noveltranslator.browser.TabThumbnailStore
import tw.luitl.noveltranslator.cache.AppDatabase
import tw.luitl.noveltranslator.cache.RoomTranslationCache
import tw.luitl.noveltranslator.network.TranslationApiClient
import tw.luitl.noveltranslator.local.LlamaLocalTranslator
import tw.luitl.noveltranslator.local.ModelRepository
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.translation.TranslationEngine
import tw.luitl.noveltranslator.web.PrivateBrowsingProfile
import java.io.File
import java.util.concurrent.TimeUnit

class NovelTranslatorApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PrivateBrowsingProfile.clearStaleProfiles()
    }

    val settingsRepository by lazy { SettingsRepository(this) }
    val browserRepository by lazy { BrowserRepository(this) }
    val webViewStateStore by lazy { PersistentWebViewStateStore(this) }
    val tabThumbnailStore by lazy { TabThumbnailStore(File(cacheDir, "tab-thumbnails")) }
    val modelRepository by lazy { ModelRepository(this, settingsRepository, httpClient) }

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            // The gateway may wait up to 10 minutes for a non-streaming cloud
            // response. Keep this longer than CLOUD_API_TIMEOUT_SECONDS so a
            // provider timeout reaches the UI as an HTTP error instead of a
            // client-side connection timeout.
            .readTimeout(11, TimeUnit.MINUTES)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .build()
    }

    val translationEngine by lazy {
        val database = Room.databaseBuilder(
            applicationContext,
            AppDatabase::class.java,
            "translation-cache.db",
        ).build()

        TranslationEngine(
            apiClient = TranslationApiClient(httpClient),
            localTranslator = LlamaLocalTranslator(activeModel = { modelRepository.activeModel() }),
            cache = RoomTranslationCache(database.translationDao()),
        )
    }
}
