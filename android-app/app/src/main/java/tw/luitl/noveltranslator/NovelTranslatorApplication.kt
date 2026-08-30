package tw.luitl.noveltranslator

import android.app.Application
import androidx.room.Room
import okhttp3.OkHttpClient
import tw.luitl.noveltranslator.browser.BrowserRepository
import tw.luitl.noveltranslator.browser.PersistentWebViewStateStore
import tw.luitl.noveltranslator.cache.AppDatabase
import tw.luitl.noveltranslator.cache.RoomTranslationCache
import tw.luitl.noveltranslator.network.TranslationApiClient
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.translation.TranslationEngine
import tw.luitl.noveltranslator.web.PrivateBrowsingProfile
import java.util.concurrent.TimeUnit

class NovelTranslatorApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PrivateBrowsingProfile.clearStaleProfiles()
    }

    val settingsRepository by lazy { SettingsRepository(this) }
    val browserRepository by lazy { BrowserRepository(this) }
    val webViewStateStore by lazy { PersistentWebViewStateStore(this) }

    val translationEngine by lazy {
        val database = Room.databaseBuilder(
            applicationContext,
            AppDatabase::class.java,
            "translation-cache.db",
        ).build()

        val httpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(150, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        TranslationEngine(
            apiClient = TranslationApiClient(httpClient),
            cache = RoomTranslationCache(database.translationDao()),
        )
    }
}
