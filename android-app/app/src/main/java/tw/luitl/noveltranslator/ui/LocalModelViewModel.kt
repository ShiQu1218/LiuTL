package tw.luitl.noveltranslator.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.luitl.noveltranslator.NovelTranslatorApplication
import tw.luitl.noveltranslator.local.InstalledModel
import tw.luitl.noveltranslator.local.LlamaSession
import tw.luitl.noveltranslator.local.LlamaStats
import tw.luitl.noveltranslator.local.LocalModelSettings
import tw.luitl.noveltranslator.local.ModelDownloadProgress
import tw.luitl.noveltranslator.local.ModelRepository
import tw.luitl.noveltranslator.local.RemoteModelFile
import tw.luitl.noveltranslator.settings.SettingsRepository

data class LocalModelUiState(
    val repo: String = "AtomicChat/LFM3-1.7B-Uncensored-GGUF",
    val files: List<RemoteModelFile> = emptyList(),
    val settings: LocalModelSettings = LocalModelSettings(),
    val progress: List<ModelDownloadProgress> = emptyList(),
    val stats: LlamaStats? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val deleteConfirmation: InstalledModel? = null,
)

class LocalModelViewModel(
    private val repository: ModelRepository,
    private val settingsRepository: SettingsRepository,
    private val stats: () -> Flow<LlamaStats?> = { LlamaSession.instance.stats },
) : ViewModel() {
    private val _uiState = MutableStateFlow(LocalModelUiState())
    val uiState = _uiState.asStateFlow()

    fun onRepoChanged(value: String) {
        _uiState.update { it.copy(repo = value, files = emptyList(), error = null) }
    }

    fun listFiles() = mutate {
        val repo = _uiState.value.repo.trim()
        val files = repository.listRepoFiles(repo)
        if (_uiState.value.repo.trim() == repo) {
            _uiState.update { it.copy(files = files) }
        }
    }

    fun download(file: RemoteModelFile) = mutate { repository.download(file) }
    fun cancelDownload(id: Long) = mutate { repository.cancelDownload(id) }
    fun activate(model: InstalledModel) = mutate { repository.activate(model) }
    fun setUseGpu(enabled: Boolean) = mutate {
        settingsRepository.updateLocalModels { it.copy(useGpu = enabled) }
    }

    fun requestDelete(model: InstalledModel?) {
        _uiState.update { it.copy(deleteConfirmation = model) }
    }

    fun confirmDelete() {
        val model = _uiState.value.deleteConfirmation ?: return
        requestDelete(null)
        mutate { repository.delete(model) }
    }

    suspend fun observeVisible() = coroutineScope {
        launch { stats().collect { stats -> _uiState.update { it.copy(stats = stats) } } }
        try {
            repository.installed()
            settingsRepository.localModels.collectLatest { settings ->
                _uiState.update { state ->
                    state.copy(
                        settings = settings,
                        progress = state.progress.filter { progress ->
                            settings.pending.any { it.downloadId == progress.downloadId }
                        },
                    )
                }
                while (settings.pending.any { it.error == null }) {
                    val progress = repository.queryProgress()
                    _uiState.update { it.copy(progress = progress) }
                    delay(1_000)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _uiState.update { it.copy(error = userFacingErrorMessage(error)) }
        }
    }

    private fun mutate(block: suspend () -> Unit) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _uiState.update { it.copy(error = userFacingErrorMessage(error)) }
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    companion object {
        fun factory(application: NovelTranslatorApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalModelViewModel(
                    application.modelRepository,
                    application.settingsRepository,
                ) as T
            }
    }
}
