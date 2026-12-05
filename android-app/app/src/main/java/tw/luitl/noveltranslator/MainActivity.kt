package tw.luitl.noveltranslator

import android.content.ComponentCallbacks2
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import tw.luitl.noveltranslator.ui.AppUpdateViewModel
import tw.luitl.noveltranslator.ui.LocalModelViewModel
import tw.luitl.noveltranslator.ui.NovelTranslatorTheme
import tw.luitl.noveltranslator.ui.NovelViewModel
import tw.luitl.noveltranslator.web.SecureNovelWebView

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<NovelViewModel> {
        NovelViewModel.factory(application as NovelTranslatorApplication)
    }
    private val localModelViewModel by viewModels<LocalModelViewModel> {
        LocalModelViewModel.factory(application as NovelTranslatorApplication)
    }
    private val appUpdateViewModel by viewModels<AppUpdateViewModel> {
        AppUpdateViewModel.factory(application as NovelTranslatorApplication)
    }
    private var activeBrowserBinding: BrowserBinding? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NovelTranslatorTheme {
                BrowserScreen(
                    viewModel = viewModel,
                    localModelViewModel = localModelViewModel,
                    appUpdateViewModel = appUpdateViewModel,
                    onActiveBrowserChanged = { binding -> activeBrowserBinding = binding },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveActiveBrowserState()
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        activeBrowserBinding?.view?.onResume()
    }

    override fun onPause() {
        activeBrowserBinding?.view?.onPause()
        saveActiveBrowserState()
        super.onPause()
    }

    private fun saveActiveBrowserState() {
        activeBrowserBinding?.let { binding ->
            val state = Bundle()
            runCatching { binding.view.saveState(state) }
                .getOrNull()
                ?.let { viewModel.saveBrowserState(binding.tabId, state) }
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val underMemoryPressure =
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (underMemoryPressure) viewModel.releaseRetainedBrowserStates()
    }
}

internal data class BrowserBinding(
    val tabId: String,
    val instance: Int,
    val view: SecureNovelWebView,
    val profileName: String? = null,
    val restoredRequestId: Long? = null,
)
