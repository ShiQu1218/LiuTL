package tw.luitl.noveltranslator.ui

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.luitl.noveltranslator.BuildConfig
import tw.luitl.noveltranslator.NovelTranslatorApplication
import tw.luitl.noveltranslator.settings.AppUpdateSettings
import tw.luitl.noveltranslator.settings.SettingsRepository
import tw.luitl.noveltranslator.update.ApkInstallLauncher
import tw.luitl.noveltranslator.update.AppUpdateClient
import tw.luitl.noveltranslator.update.InstallLaunchResult
import tw.luitl.noveltranslator.update.SemanticVersion
import tw.luitl.noveltranslator.update.UpdateCheckResult
import tw.luitl.noveltranslator.update.UpdateErrorKind
import tw.luitl.noveltranslator.update.UpdateException
import tw.luitl.noveltranslator.update.UpdateRelease
import java.io.File

const val AUTO_CHECK_THROTTLE_MS = 6L * 60L * 60L * 1000L

sealed class UpdateStatus {
    data object Idle : UpdateStatus()
    data object Checking : UpdateStatus()
    data class UpToDate(val currentVersion: String) : UpdateStatus()
    data class Available(val release: UpdateRelease) : UpdateStatus()
    data class Downloading(
        val release: UpdateRelease,
        val bytesRead: Long,
        val totalBytes: Long,
    ) : UpdateStatus()
    data class ReadyToInstall(
        val release: UpdateRelease,
        val apkFile: File,
        val needsInstallPermission: Boolean = false,
    ) : UpdateStatus()
    data class Error(
        val message: String,
        val kind: UpdateErrorKind,
        val release: UpdateRelease? = null,
    ) : UpdateStatus()
}

data class AppUpdateUiState(
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val autoCheckUpdates: Boolean = true,
    val githubTokenConfigured: Boolean = false,
    val githubTokenDraft: String = "",
    val status: UpdateStatus = UpdateStatus.Idle,
    val showUpdateDialog: Boolean = false,
    val pendingPermissionIntent: Intent? = null,
)

internal fun shouldRunAutomaticUpdateCheck(
    settings: AppUpdateSettings,
    nowEpochMs: Long,
    throttleMs: Long = AUTO_CHECK_THROTTLE_MS,
): Boolean {
    if (!settings.autoCheckUpdates) return false
    val last = settings.lastUpdateCheckEpochMs
    if (last <= 0L) return true
    val elapsed = nowEpochMs - last
    return elapsed < 0L || elapsed >= throttleMs
}

internal fun isUpdateVersionSkipped(tagName: String, skippedVersion: String): Boolean {
    val normalizedSkipped = skippedVersion.trim()
    if (normalizedSkipped.isEmpty()) return false
    if (tagName.trim().equals(normalizedSkipped, ignoreCase = true)) return true
    val parsedTag = SemanticVersion.parse(tagName)
    val parsedSkipped = SemanticVersion.parse(normalizedSkipped)
    return parsedTag != null && parsedSkipped != null && parsedTag == parsedSkipped
}

class AppUpdateViewModel(
    private val settingsRepository: SettingsRepository,
    private val updateClient: AppUpdateClient,
    private val installLauncher: ApkInstallLauncher,
    private val cacheDir: File,
    private val packageName: String,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AppUpdateUiState(currentVersionName = currentVersionName))
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    private var startupCheckStarted = false

    init {
        viewModelScope.launch {
            settingsRepository.updateSettings.collect { settings ->
                _uiState.update { state ->
                    state.copy(
                        autoCheckUpdates = settings.autoCheckUpdates,
                        githubTokenConfigured = settings.githubUpdateToken.isNotBlank(),
                    )
                }
            }
        }
    }

    fun checkOnStartupIfEligible() {
        if (startupCheckStarted) return
        startupCheckStarted = true
        viewModelScope.launch {
            val settings = settingsRepository.updateSettings.first()
            val now = clock()
            if (!shouldRunAutomaticUpdateCheck(settings, now)) return@launch

            val result = updateClient.checkLatestRelease(
                currentVersionName = currentVersionName,
                currentVersionCode = currentVersionCode,
                githubToken = settings.githubUpdateToken,
            )
            settingsRepository.updateAppUpdateSettings { it.copy(lastUpdateCheckEpochMs = clock()) }

            if (result is UpdateCheckResult.UpdateAvailable &&
                !isUpdateVersionSkipped(result.release.tagName, settings.skippedUpdateVersion)
            ) {
                _uiState.update { state ->
                    if (state.status is UpdateStatus.Downloading) {
                        state
                    } else {
                        state.copy(
                            status = UpdateStatus.Available(result.release),
                            showUpdateDialog = true,
                        )
                    }
                }
            }
        }
    }

    fun checkForUpdatesManual() {
        val currentStatus = _uiState.value.status
        if (currentStatus is UpdateStatus.Checking || currentStatus is UpdateStatus.Downloading) {
            return
        }
        _uiState.update { it.copy(status = UpdateStatus.Checking) }
        viewModelScope.launch {
            val settings = settingsRepository.updateSettings.first()
            val result = updateClient.checkLatestRelease(
                currentVersionName = currentVersionName,
                currentVersionCode = currentVersionCode,
                githubToken = settings.githubUpdateToken,
            )
            settingsRepository.updateAppUpdateSettings { it.copy(lastUpdateCheckEpochMs = clock()) }
            _uiState.update { state ->
                when (result) {
                    is UpdateCheckResult.UpdateAvailable -> state.copy(
                        status = UpdateStatus.Available(result.release),
                    )
                    is UpdateCheckResult.UpToDate -> state.copy(
                        status = UpdateStatus.UpToDate(result.currentVersion),
                    )
                    is UpdateCheckResult.Error -> state.copy(
                        status = UpdateStatus.Error(result.message, result.kind),
                    )
                }
            }
        }
    }

    fun downloadAndInstall(release: UpdateRelease) {
        if (_uiState.value.status is UpdateStatus.Downloading) return
        _uiState.update {
            it.copy(
                status = UpdateStatus.Downloading(
                    release = release,
                    bytesRead = 0L,
                    totalBytes = release.apkAsset.size,
                ),
            )
        }
        viewModelScope.launch {
            try {
                val token = settingsRepository.updateSettings.first().githubUpdateToken
                val apkFile = updateClient.downloadAndVerifyApk(
                    release = release,
                    cacheDir = cacheDir,
                    expectedPackageName = packageName,
                    githubToken = token,
                    onProgress = { progress ->
                        _uiState.update { state ->
                            if (state.status is UpdateStatus.Downloading) {
                                state.copy(
                                    status = UpdateStatus.Downloading(
                                        release = release,
                                        bytesRead = progress.bytesRead,
                                        totalBytes = progress.totalBytes,
                                    ),
                                )
                            } else {
                                state
                            }
                        }
                    },
                )
                triggerInstall(release, apkFile)
            } catch (error: CancellationException) {
                throw error
            } catch (error: UpdateException) {
                _uiState.update {
                    it.copy(status = UpdateStatus.Error(error.message, error.kind, release = release))
                }
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(
                        status = UpdateStatus.Error(
                            message = "下載或驗證更新失敗：${error.message ?: "未知錯誤"}",
                            kind = UpdateErrorKind.IO,
                            release = release,
                        ),
                    )
                }
            }
        }
    }

    fun retryInstall() {
        val status = _uiState.value.status as? UpdateStatus.ReadyToInstall ?: return
        if (!status.apkFile.exists()) {
            _uiState.update { it.copy(status = UpdateStatus.Available(status.release)) }
            return
        }
        triggerInstall(status.release, status.apkFile)
    }

    fun requestInstallPermissionSettings() {
        val status = _uiState.value.status as? UpdateStatus.ReadyToInstall ?: return
        _uiState.update {
            it.copy(
                status = status.copy(needsInstallPermission = true),
                pendingPermissionIntent = installLauncher.createUnknownAppSourcesIntent(),
            )
        }
    }

    fun onInstallPermissionResult() {
        val status = _uiState.value.status as? UpdateStatus.ReadyToInstall ?: return
        if (installLauncher.canRequestPackageInstalls() && status.apkFile.exists()) {
            triggerInstall(status.release, status.apkFile)
        }
    }

    fun consumePendingPermissionIntent() {
        _uiState.update { it.copy(pendingPermissionIntent = null) }
    }

    fun dismissUpdateDialog() {
        _uiState.update { it.copy(showUpdateDialog = false) }
    }

    fun skipVersion(tagName: String) {
        _uiState.update { it.copy(showUpdateDialog = false) }
        viewModelScope.launch {
            settingsRepository.updateAppUpdateSettings {
                it.copy(skippedUpdateVersion = tagName.trim())
            }
        }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateAppUpdateSettings { it.copy(autoCheckUpdates = enabled) }
        }
    }

    fun onGithubTokenDraftChanged(value: String) {
        _uiState.update { it.copy(githubTokenDraft = value) }
    }

    fun saveGithubToken() {
        val token = _uiState.value.githubTokenDraft.trim()
        if (token.isEmpty()) return
        _uiState.update { it.copy(githubTokenDraft = "") }
        viewModelScope.launch {
            settingsRepository.updateAppUpdateSettings { it.copy(githubUpdateToken = token) }
        }
    }

    fun clearGithubToken() {
        _uiState.update { it.copy(githubTokenDraft = "") }
        viewModelScope.launch {
            settingsRepository.updateAppUpdateSettings { it.copy(githubUpdateToken = "") }
        }
    }

    private fun triggerInstall(release: UpdateRelease, apkFile: File) {
        when (val result = installLauncher.launchInstall(apkFile)) {
            InstallLaunchResult.Launched -> {
                _uiState.update {
                    it.copy(
                        status = UpdateStatus.ReadyToInstall(
                            release = release,
                            apkFile = apkFile,
                            needsInstallPermission = false,
                        ),
                        showUpdateDialog = false,
                    )
                }
            }
            is InstallLaunchResult.PermissionRequired -> {
                _uiState.update {
                    it.copy(
                        status = UpdateStatus.ReadyToInstall(
                            release = release,
                            apkFile = apkFile,
                            needsInstallPermission = true,
                        ),
                        pendingPermissionIntent = result.settingsIntent,
                    )
                }
            }
        }
    }

    companion object {
        fun factory(application: NovelTranslatorApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = AppUpdateViewModel(
                    settingsRepository = application.settingsRepository,
                    updateClient = application.appUpdateClient,
                    installLauncher = application.apkInstallLauncher,
                    cacheDir = application.cacheDir,
                    packageName = application.packageName,
                ) as T
            }
    }
}
