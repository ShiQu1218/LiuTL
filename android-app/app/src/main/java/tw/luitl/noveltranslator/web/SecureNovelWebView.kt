package tw.luitl.noveltranslator.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

data class WebViewCallbacks(
    val onPageStarted: (String) -> Unit,
    val onPageFinished: (String) -> Unit,
    val onProgress: (Int) -> Unit,
    val onScroll: () -> Unit,
    val onError: (String) -> Unit,
    val onRendererGone: () -> Unit,
)

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class SecureNovelWebView(
    context: Context,
    private val gateway: WebPageGateway,
    private val callbacks: WebViewCallbacks,
) : WebView(context) {

    init {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            safeBrowsingEnabled = true
            mediaPlaybackRequiresUserGesture = true
        }
        removeJavascriptInterface("searchBoxJavaBridge_")
        removeJavascriptInterface("accessibility")
        removeJavascriptInterface("accessibilityTraversal")

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                callbacks.onProgress(newProgress)
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                if (!request.isForMainFrame) return false
                val scheme = request.url.scheme?.lowercase()
                if (scheme == "http" || scheme == "https") return false
                callbacks.onError("已阻擋非 HTTP(S) 連結：${request.url}")
                return true
            }

            @Deprecated("Compatibility callback for API 26+")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                val scheme = Uri.parse(url).scheme?.lowercase()
                if (scheme == "http" || scheme == "https") return false
                callbacks.onError("已阻擋非 HTTP(S) 連結")
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                gateway.beginMainFrameNavigation(url)
                callbacks.onPageStarted(url)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                gateway.markNavigation(url)
            }

            override fun onPageFinished(view: WebView, url: String) {
                gateway.markNavigation(url)
                callbacks.onPageFinished(url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    callbacks.onError("網頁載入失敗：${error.description}")
                }
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                if (request.isForMainFrame) {
                    callbacks.onError("網頁載入失敗：HTTP ${errorResponse.statusCode}")
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail,
            ): Boolean {
                gateway.detach(view)
                callbacks.onRendererGone()
                return true
            }
        }

        setOnScrollChangeListener { _, _, _, _, _ -> callbacks.onScroll() }
        gateway.attach(this)
    }

    fun loadNovelUrl(rawUrl: String): Result<Unit> = runCatching {
        val uri = Uri.parse(rawUrl.trim())
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
            "小說網址必須使用 HTTP 或 HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "小說網址缺少主機名稱" }
        loadUrl(uri.toString())
    }

    fun dispose() {
        gateway.detach(this)
        stopLoading()
        webChromeClient = null
        removeAllViews()
        destroy()
    }
}
