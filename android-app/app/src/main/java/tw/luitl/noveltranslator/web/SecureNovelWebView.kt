package tw.luitl.noveltranslator.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

data class WebViewCallbacks(
    val onPageStarted: (String) -> Unit,
    val onPageFinished: (String, String) -> Unit,
    val onUrlChanged: (url: String, isReload: Boolean) -> Unit,
    val onTitleChanged: (String) -> Unit,
    val onNavigationStateChanged: (canGoBack: Boolean, canGoForward: Boolean) -> Unit,
    val onProgress: (Int) -> Unit,
    val onScroll: (scrollY: Int, oldScrollY: Int) -> Unit,
    val onError: (String) -> Unit,
    val onRendererGone: () -> Unit,
)

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
@Suppress("DEPRECATION")
class SecureNovelWebView(
    context: Context,
    private val gateway: WebPageGateway,
    private val callbacks: WebViewCallbacks,
    private val profileName: String? = null,
) : WebView(context) {
    private val profileCookieManager: CookieManager
    private val isPrivateBrowsing = profileName != null

    init {
        if (profileName != null) {
            require(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                "目前系統 WebView 不支援獨立隱密瀏覽資料設定檔"
            }
            WebViewCompat.setProfile(this, profileName)
        }
        profileCookieManager = if (profileName != null) {
            WebViewCompat.getProfile(this).cookieManager
        } else {
            CookieManager.getInstance()
        }
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = if (isPrivateBrowsing) {
                WebSettings.LOAD_NO_CACHE
            } else {
                WebSettings.LOAD_DEFAULT
            }
            saveFormData = !isPrivateBrowsing
            safeBrowsingEnabled = true
            mediaPlaybackRequiresUserGesture = true
        }
        if (isPrivateBrowsing) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        profileCookieManager.apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(this@SecureNovelWebView, !isPrivateBrowsing)
        }
        removeJavascriptInterface("searchBoxJavaBridge_")
        removeJavascriptInterface("accessibility")
        removeJavascriptInterface("accessibilityTraversal")

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                callbacks.onProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                title?.takeIf(String::isNotBlank)?.let(callbacks.onTitleChanged)
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?,
            ): Boolean {
                if (!isUserGesture || resultMsg == null) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val popup = WebView(context)
                profileName?.let { WebViewCompat.setProfile(popup, it) }
                popup.apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.cacheMode = if (isPrivateBrowsing) {
                        WebSettings.LOAD_NO_CACHE
                    } else {
                        WebSettings.LOAD_DEFAULT
                    }
                    settings.saveFormData = !isPrivateBrowsing
                    if (isPrivateBrowsing) {
                        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    }
                }
                profileCookieManager.setAcceptThirdPartyCookies(popup, !isPrivateBrowsing)
                var forwarded = false
                fun forward(url: String): Boolean {
                    if (forwarded) return true
                    val scheme = Uri.parse(url).scheme?.lowercase()
                    if (scheme != "http" && scheme != "https") return false
                    forwarded = true
                    this@SecureNovelWebView.loadUrl(url)
                    popup.stopLoading()
                    popup.destroy()
                    return true
                }
                popup.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean = forward(request.url.toString())

                    @Deprecated("Compatibility callback for API 26+")
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        url: String,
                    ): Boolean = forward(url)

                    override fun onPageStarted(
                        view: WebView,
                        url: String,
                        favicon: Bitmap?,
                    ) {
                        forward(url)
                    }
                }
                popup.postDelayed(
                    { if (!forwarded) popup.destroy() },
                    POPUP_TIMEOUT_MILLIS,
                )
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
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
                gateway.beginMainFrameNavigation(view, url)
                callbacks.onPageStarted(url)
                notifyNavigationState()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                gateway.markNavigation(view, url)
                callbacks.onUrlChanged(url, isReload)
                notifyNavigationState()
            }

            override fun onPageFinished(view: WebView, url: String) {
                gateway.markNavigation(view, url)
                if (!isPrivateBrowsing) profileCookieManager.flush()
                callbacks.onPageFinished(url, view.title.orEmpty())
                notifyNavigationState()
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

        setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            callbacks.onScroll(scrollY, oldScrollY)
        }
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
        if (isPrivateBrowsing) {
            clearHistory()
            clearFormData()
            clearCache(true)
        } else {
            profileCookieManager.flush()
        }
        stopLoading()
        webChromeClient = null
        removeAllViews()
        destroy()
    }

    private fun notifyNavigationState() {
        callbacks.onNavigationStateChanged(canGoBack(), canGoForward())
    }

    private companion object {
        const val POPUP_TIMEOUT_MILLIS = 15_000L
    }
}
