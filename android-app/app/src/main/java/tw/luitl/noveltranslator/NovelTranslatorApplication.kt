package tw.luitl.noveltranslator

import android.app.Application
import android.content.ComponentCallbacks2
import android.util.Log
import androidx.room.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import tw.luitl.noveltranslator.browser.BrowserRepository
import tw.luitl.noveltranslator.browser.PersistentWebViewStateStore
import tw.luitl.noveltranslator.browser.TabThumbnailStore
import tw.luitl.noveltranslator.cache.AppDatabase
import tw.luitl.noveltranslator.cache.RoomTranslationCache
import tw.luitl.noveltranslator.network.TranslationApiClient
import tw.luitl.noveltranslator.local.LlamaSession
import tw.luitl.noveltranslator.local.LlamaLocalTranslator
import tw.luitl.noveltranslator.local.ModelRepository
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.translation.TranslationEngine
import tw.luitl.noveltranslator.update.AndroidApkInstallLauncher
import tw.luitl.noveltranslator.update.AndroidApkPackageVerifier
import tw.luitl.noveltranslator.update.ApkInstallLauncher
import tw.luitl.noveltranslator.update.AppUpdateClient
import tw.luitl.noveltranslator.update.GitHubReleaseUpdateClient
import tw.luitl.noveltranslator.web.PrivateBrowsingProfile
import java.io.File
import java.util.concurrent.TimeUnit

class NovelTranslatorApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            appScope.launch { LlamaSession.instance.unload() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        PrivateBrowsingProfile.clearStaleProfiles()
        appScope.launch(Dispatchers.IO) {
            // Cleanup is best effort; a failure must not crash app start.
            runCatching { translationCache.pruneExpired(System.currentTimeMillis()) }
                .onFailure { Log.w(TAG, "Translation cache cleanup failed", it) }
        }
    }

    val settingsRepository by lazy { SettingsRepository(this) }
    val browserRepository by lazy { BrowserRepository(this) }
    val webViewStateStore by lazy { PersistentWebViewStateStore(this) }
    val tabThumbnailStore by lazy { TabThumbnailStore(File(cacheDir, "tab-thumbnails")) }
    val modelRepository by lazy { ModelRepository(this, settingsRepository, httpClient) }
    val appUpdateClient: AppUpdateClient by lazy {
        GitHubReleaseUpdateClient(
            httpClient = httpClient,
            apkPackageVerifier = AndroidApkPackageVerifier(this),
        )
    }
    val apkInstallLauncher: ApkInstallLauncher by lazy { AndroidApkInstallLauncher(this) }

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

    private val translationCache by lazy {
        val database = Room.databaseBuilder(
            applicationContext,
            AppDatabase::class.java,
            "translation-cache.db",
        ).build()
        RoomTranslationCache(database.translationDao())
    }

    val translationEngine by lazy {
        TranslationEngine(
            apiClient = TranslationApiClient(httpClient),
            localTranslator = LlamaLocalTranslator(activeModel = { modelRepository.activeModel() }),
            cache = translationCache,
        )
    }
}

private const val TAG = "NovelTranslatorApp"
