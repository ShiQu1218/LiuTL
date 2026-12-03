package tw.luitl.noveltranslator.ui

import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.luitl.noveltranslator.local.LocalModelSettings
import tw.luitl.noveltranslator.settings.AppSettings
import tw.luitl.noveltranslator.settings.AppUpdateSettings
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.settings.SettingsStore
import tw.luitl.noveltranslator.update.ApkInstallLauncher
import tw.luitl.noveltranslator.update.AppUpdateClient
import tw.luitl.noveltranslator.update.DownloadProgress
import tw.luitl.noveltranslator.update.InstallLaunchResult
import tw.luitl.noveltranslator.update.ReleaseAsset
import tw.luitl.noveltranslator.update.SemanticVersion
import tw.luitl.noveltranslator.update.UpdateCheckResult
import tw.luitl.noveltranslator.update.UpdateRelease
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateViewModelTest {
    @get:Rule val temporary = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `startup check prompts when eligible and throttles within 6 hours`() = runTest(testDispatcher) {
        var now = 1_000_000_000L
        val store = FakeSettingsStore(AppUpdateSettings(autoCheckUpdates = true, lastUpdateCheckEpochMs = 0L))
        val repository = SettingsRepository(store)
        val client = FakeUpdateClient(UpdateCheckResult.UpdateAvailable(sampleRelease("v0.2.6")))

        val firstVm = AppUpdateViewModel(
            settingsRepository = repository,
            updateClient = client,
            installLauncher = FakeInstallLauncher(),
            cacheDir = temporary.newFolder("cache1"),
            packageName = "tw.luitl.noveltranslator",
            currentVersionName = "0.2.5",
            currentVersionCode = 205,
            clock = { now },
        )
        firstVm.checkOnStartupIfEligible()
        advanceUntilIdle()

        assertEquals(1, client.checkCalls)
        assertTrue(firstVm.uiState.value.showUpdateDialog)
        assertEquals(now, repository.updateSettings.first().lastUpdateCheckEpochMs)

        // Second app start within 6 hours should be throttled (no network call).
        now += AUTO_CHECK_THROTTLE_MS - 1_000L
        val throttledVm = AppUpdateViewModel(
            settingsRepository = repository,
            updateClient = client,
            installLauncher = FakeInstallLauncher(),
            cacheDir = temporary.newFolder("cache2"),
            packageName = "tw.luitl.noveltranslator",
            currentVersionName = "0.2.5",
            currentVersionCode = 205,
            clock = { now },
        )
        throttledVm.checkOnStartupIfEligible()
        advanceUntilIdle()

        assertEquals(1, client.checkCalls)
        assertFalse(throttledVm.uiState.value.showUpdateDialog)

        // After 6 hours have elapsed, startup check runs again.
        now += 2_000L
        val eligibleAgainVm = AppUpdateViewModel(
            settingsRepository = repository,
            updateClient = client,
            installLauncher = FakeInstallLauncher(),
            cacheDir = temporary.newFolder("cache3"),
            packageName = "tw.luitl.noveltranslator",
            currentVersionName = "0.2.5",
            currentVersionCode = 205,
            clock = { now },
        )
        eligibleAgainVm.checkOnStartupIfEligible()
        advanceUntilIdle()

        assertEquals(2, client.checkCalls)
        assertTrue(eligibleAgainVm.uiState.value.showUpdateDialog)
    }

    @Test
    fun `startup check respects autoCheckUpdates disabled and skipped version`() = runTest(testDispatcher) {
        val disabledStore = FakeSettingsStore(AppUpdateSettings(autoCheckUpdates = false))
        val client = FakeUpdateClient(UpdateCheckResult.UpdateAvailable(sampleRelease("v0.2.6")))

        val disabledVm = AppUpdateViewModel(
            settingsRepository = SettingsRepository(disabledStore),
            updateClient = client,
            installLauncher = FakeInstallLauncher(),
            cacheDir = temporary.newFolder("disabled-cache"),
            packageName = "tw.luitl.noveltranslator",
            currentVersionName = "0.2.5",
            currentVersionCode = 205,
            clock = { 10_000L },
        )
        disabledVm.checkOnStartupIfEligible()
        advanceUntilIdle()
        assertEquals(0, client.checkCalls)

        // Skipped version suppresses startup dialog, but manual check still surfaces it.
        val skippedStore = FakeSettingsStore(
            AppUpdateSettings(autoCheckUpdates = true, skippedUpdateVersion = "v0.2.6"),
        )
        val skippedVm = AppUpdateViewModel(
            settingsRepository = SettingsRepository(skippedStore),
            updateClient = client,
            installLauncher = FakeInstallLauncher(),
            cacheDir = temporary.newFolder("skipped-cache"),
            packageName = "tw.luitl.noveltranslator",
            currentVersionName = "0.2.5",
            currentVersionCode = 205,
            clock = { 20_000L },
        )
        skippedVm.checkOnStartupIfEligible()
        advanceUntilIdle()
        assertEquals(1, client.checkCalls)
        assertFalse(skippedVm.uiState.value.showUpdateDialog)

        skippedVm.checkForUpdatesManual()
        advanceUntilIdle()
        assertEquals(2, client.checkCalls)
        assertTrue(skippedVm.uiState.value.status is UpdateStatus.Available)
    }

    @Test
    fun `skipVersion persists version and dismisses dialog`() = runTest(testDispatcher) {
        val store = FakeSettingsStore(AppUpdateSettings(autoCheckUpdates = true))
        val repository = SettingsRepository(store)
        val vm = AppUpdateViewModel(
            settingsRepository = repository,
            updateClient = FakeUpdateClient(UpdateCheckResult.UpdateAvailable(sampleRelease("v0.2.6"))),
            installLauncher = FakeInstallLauncher(),
            cacheDir = temporary.newFolder("skip-cache"),
            packageName = "tw.luitl.noveltranslator",
            currentVersionName = "0.2.5",
            currentVersionCode = 205,
        )
        vm.checkOnStartupIfEligible()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.showUpdateDialog)

        vm.skipVersion("v0.2.6")
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showUpdateDialog)
        assertEquals("v0.2.6", repository.updateSettings.first().skippedUpdateVersion)
    }

    @Test
    fun `install permission required guides to settings and retries install when granted`() = runTest(testDispatcher) {
        val cacheDir = temporary.newFolder("install-cache")
        val downloadedApk = File(cacheDir, "LiuTL-v0.2.6.apk").apply { writeText("apk") }
        val launcher = FakeInstallLauncher(canInstall = false)
        val vm = AppUpdateViewModel(
            settingsRepository = SettingsRepository(FakeSettingsStore()),
            updateClient = FakeUpdateClient(
                checkResult = UpdateCheckResult.UpdateAvailable(sampleRelease("v0.2.6")),
                downloadedFile = downloadedApk,
            ),
            installLauncher = launcher,
            cacheDir = cacheDir,
            packageName = "tw.luitl.noveltranslator",
            currentVersionName = "0.2.5",
            currentVersionCode = 205,
        )

        vm.downloadAndInstall(sampleRelease("v0.2.6"))
        advanceUntilIdle()

        val ready = vm.uiState.value.status as UpdateStatus.ReadyToInstall
        assertTrue(ready.needsInstallPermission)
        assertNotNull(vm.uiState.value.pendingPermissionIntent)
        assertEquals(0, launcher.launchCount)

        vm.consumePendingPermissionIntent()
        launcher.canInstall = true
        vm.onInstallPermissionResult()
        advanceUntilIdle()

        val afterGrant = vm.uiState.value.status as UpdateStatus.ReadyToInstall
        assertFalse(afterGrant.needsInstallPermission)
        assertEquals(1, launcher.launchCount)
    }

    private fun sampleRelease(tagName: String): UpdateRelease = UpdateRelease(
        tagName = tagName,
        version = SemanticVersion.parse(tagName)!!,
        name = "LiuTL $tagName",
        releaseNotes = "Changelog",
        htmlUrl = "https://github.com/ShiQu1218/LiuTL/releases/tag/$tagName",
        apkAsset = ReleaseAsset(1, "LiuTL-$tagName.apk", "https://api.github.com/assets/1", "https://github.com/a.apk", 100L),
        sha256Asset = ReleaseAsset(2, "LiuTL-$tagName.apk.sha256", "https://api.github.com/assets/2", "https://github.com/a.sha256", 90L),
    )

    private class FakeSettingsStore(
        initialUpdate: AppUpdateSettings = AppUpdateSettings(),
    ) : SettingsStore {
        override val settings = MutableStateFlow(AppSettings())
        override val localModels = MutableStateFlow(LocalModelSettings())
        override val updateSettings = MutableStateFlow(initialUpdate)
        override suspend fun write(settings: AppSettings) { this.settings.value = settings }
        override suspend fun updateLocalModels(transform: (LocalModelSettings) -> LocalModelSettings) {
            localModels.value = transform(localModels.value)
        }
        override suspend fun updateAppUpdateSettings(transform: (AppUpdateSettings) -> AppUpdateSettings) {
            updateSettings.value = transform(updateSettings.value)
        }
    }

    private class FakeUpdateClient(
        private val checkResult: UpdateCheckResult,
        private val downloadedFile: File? = null,
    ) : AppUpdateClient {
        var checkCalls = 0
        override suspend fun checkLatestRelease(
            currentVersionName: String,
            currentVersionCode: Int,
            githubToken: String,
        ): UpdateCheckResult {
            checkCalls++
            return checkResult
        }

        override suspend fun downloadAndVerifyApk(
            release: UpdateRelease,
            cacheDir: File,
            expectedPackageName: String,
            githubToken: String,
            onProgress: (DownloadProgress) -> Unit,
        ): File {
            onProgress(DownloadProgress(100L, 100L))
            return requireNotNull(downloadedFile)
        }
    }

    private class FakeInstallLauncher(
        var canInstall: Boolean = true,
    ) : ApkInstallLauncher {
        var launchCount = 0
        override fun canRequestPackageInstalls(): Boolean = canInstall
        override fun createInstallIntent(apkFile: File): Intent = Intent()
        override fun createUnknownAppSourcesIntent(): Intent = Intent()
        override fun launchInstall(apkFile: File): InstallLaunchResult =
            if (canInstall) {
                launchCount++
                InstallLaunchResult.Launched
            } else {
                InstallLaunchResult.PermissionRequired(Intent())
            }
    }
}
