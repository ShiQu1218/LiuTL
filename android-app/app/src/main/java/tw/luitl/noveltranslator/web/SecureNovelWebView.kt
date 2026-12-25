package tw.luitl.noveltranslator.web

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.MainThread
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebStorageCompat

/**
 * A value-safe view of the cookies that can be sent to the current site.
 *
 * Cookie values deliberately never leave [SecureNovelWebView].  A browser UI can use the
 * names and count to explain the current site's state without exposing session tokens in the
 * app's Compose state, logs, or accessibility tree.
 */
data class CookieSummary(
    val site: String? = null,
    val cookieCount: Int = 0,
    val cookieNames: List<String> = emptyList(),
    val firstPartyCookiesEnabled: Boolean,
    val thirdPartyCookiesEnabled: Boolean,
    val privateBrowsing: Boolean,
    val supportsCompleteDataClearing: Boolean,
)

/** Result returned after a cookie and website-data clear operation has finished. */
data class CookieClearResult(
    val success: Boolean,
    val clearedSite: String? = null,
    val complete: Boolean = true,
    val message: String? = null,
)

data class WebViewCallbacks(
    val onPageStarted: (String) -> Unit,
    val onPageFinished: (String, String) -> Unit,
    val onUrlChanged: (url: String, isReload: Boolean, isReplaced: Boolean) -> Unit,
    val onTitleChanged: (String) -> Unit,
    val onNavigationStateChanged: (canGoBack: Boolean, canGoForward: Boolean) -> Unit,
    val onProgress: (Int) -> Unit,
    val onScroll: (scrollY: Int, oldScrollY: Int) -> Unit,
    val onScrollIdle: () -> Unit,
    val onError: (String) -> Unit,
    val onRendererGone: () -> Unit,
    val onDownloadRequested: (WebDownloadRequest) -> Unit,
    val onContextMenuRequested: (WebContextMenuTarget) -> Unit,
    val onFailedSegmentRetryRequested: () -> Unit = {},
)

data class WebDownloadRequest(
    val url: String,
    val userAgent: String? = null,
    val contentDisposition: String? = null,
    val mimeType: String? = null,
    val contentLength: Long = -1,
    val cookieHeader: String? = null,
    val referrer: String? = null,
    val suggestedFileName: String? = null,
)

data class WebContextMenuTarget(
    val linkUrl: String? = null,
    val linkText: String? = null,
    val imageUrl: String? = null,
    val userAgent: String? = null,
    val linkCookieHeader: String? = null,
    val imageCookieHeader: String? = null,
    val pageUrl: String? = null,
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
    private val profileWebStorage: WebStorage
    private val isPrivateBrowsing = profileName != null
    private val cookiePreferences = context.applicationContext.getSharedPreferences(
        COOKIE_PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )
    private var firstPartyCookiesEnabled = if (isPrivateBrowsing) {
        true
    } else {
        cookiePreferences.getBoolean(OPEN_FIRST_PARTY_COOKIES_KEY, true)
    }
    private var thirdPartyCookiesEnabled = if (isPrivateBrowsing) {
        false
    } else {
        cookiePreferences.getBoolean(OPEN_THIRD_PARTY_COOKIES_KEY, true)
    }
    private var disposed = false
    private var pendingScrollY = 0
    private var pendingOldScrollY = 0
    private var scrollFrameCallbackScheduled = false
    private var scrollIdleDeadlineMillis = 0L
    private var scrollIdleCheckScheduled = false
    private val delayedCallbacks = mutableSetOf<Runnable>()
    private val popupTimeouts = mutableMapOf<WebView, Runnable>()
    private var popupWindow: Pair<Dialog, WebView>? = null
    private var historyPosition: HistoryPosition? = null
    private val focusNodeHandler = Handler(Looper.getMainLooper()) { message ->
        if (disposed) return@Handler true
        val seed = message.obj as? FocusNodeSeed ?: FocusNodeSeed()
        val linkUrl = absoluteHttpUrl(message.data.getString("url")) ?: seed.linkUrl
        val imageUrl = absoluteHttpUrl(message.data.getString("src")) ?: seed.imageUrl
        val linkText = message.data.getString("title")
            ?.trim()
            ?.takeIf(String::isNotEmpty)
        dispatchContextMenu(linkUrl, linkText, imageUrl)
        true
    }
    private val scrollFrameCallback = Runnable {
        scrollFrameCallbackScheduled = false
        if (!disposed) callbacks.onScroll(pendingScrollY, pendingOldScrollY)
    }
    private val scrollIdleCheck = object : Runnable {
        override fun run() {
            scrollIdleCheckScheduled = false
            if (disposed) return
            val remainingMillis = scrollIdleDeadlineMillis - SystemClock.uptimeMillis()
            if (remainingMillis > 0) {
                scrollIdleCheckScheduled = true
                this@SecureNovelWebView.postDelayed(this, remainingMillis)
            } else {
                callbacks.onScrollIdle()
            }
        }
    }

    init {
        if (profileName != null) {
            require(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                "目前系統 WebView 不支援獨立隱密瀏覽資料設定檔"
            }
            WebViewCompat.setProfile(this, profileName)
        }
        val profile = profileName?.let { WebViewCompat.getProfile(this) }
        profileCookieManager = profile?.cookieManager ?: CookieManager.getInstance()
        profileWebStorage = profile?.webStorage ?: WebStorage.getInstance()
        configureWebSettings(settings)
        setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, true)
        if (isPrivateBrowsing) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        applyCookiePolicy()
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
                    configureWebSettings(settings)
                    if (isPrivateBrowsing) {
                        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    }
                }
                profileCookieManager.setAcceptThirdPartyCookies(popup, thirdPartyCookiesEnabled)
                // isDialog: the page asked for a separate window (sign-in), not a new tab.
                if (isDialog) {
                    closePopupWindow()
                    popupWindow = showPopupWindow(context, popup, ::closePopupWindow) to popup
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }
                var forwarded = false
                fun forward(url: String): Boolean {
                    if (forwarded) return true
                    val scheme = Uri.parse(url).scheme?.lowercase()
                    if (scheme != "http" && scheme != "https") return false
                    forwarded = true
                    this@SecureNovelWebView.loadUrl(url)
                    disposePopup(popup)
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
                val popupTimeout = Runnable { if (!forwarded) disposePopup(popup) }
                popupTimeouts[popup] = popupTimeout
                popup.postDelayed(popupTimeout, POPUP_TIMEOUT_MILLIS)
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean = when (
                mainFrameNavigation(
                    url = request.url.toString(),
                    scheme = request.url.scheme,
                    isForMainFrame = request.isForMainFrame,
                    hasGesture = request.hasGesture(),
                )
            ) {
                MainFrameNavigation.LOAD -> false
                MainFrameNavigation.RETRY_FAILED_SEGMENTS -> {
                    callbacks.onFailedSegmentRetryRequested()
                    true
                }
                MainFrameNavigation.IGNORE -> true
                MainFrameNavigation.BLOCK -> {
                    callbacks.onError("已阻擋非 HTTP(S) 連結：${request.url}")
                    true
                }
            }

            @Deprecated("Compatibility callback for API 26+")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                val scheme = Uri.parse(url).scheme?.lowercase()
                if (scheme == "http" || scheme == "https") return false
                callbacks.onError("已阻擋非 HTTP(S) 連結")
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                cancelPendingScrollCallbacks()
                gateway.beginMainFrameNavigation(view, url)
                callbacks.onPageStarted(url)
                notifyNavigationState()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                val position = view.copyBackForwardList().let { history ->
                    HistoryPosition(
                        index = history.currentIndex,
                        previousUrl = history.getItemAtIndex(history.currentIndex - 1)?.url,
                    )
                }
                val isReplaced = !isReload && position == historyPosition
                historyPosition = position
                if (isReplaced) gateway.markUrlReplaced(view, url) else gateway.markNavigation(view, url)
                callbacks.onUrlChanged(url, isReload, isReplaced)
                notifyNavigationState()
            }

            override fun onPageFinished(view: WebView, url: String) {
                gateway.markNavigation(view, url)
                if (!isPrivateBrowsing) profileCookieManager.flush()
                if (!isPrivateBrowsing) revealCookieConsentWhenReady(url)
                callbacks.onPageFinished(url, view.title.orEmpty())
                notifyNavigationState()
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    callbacks.onError(describeWebLoadError(error.description?.toString()))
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
            pendingScrollY = scrollY
            if (!scrollFrameCallbackScheduled) {
                pendingOldScrollY = oldScrollY
                scrollFrameCallbackScheduled = true
                postOnAnimation(scrollFrameCallback)
            }
            scheduleScrollIdle()
        }
        setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            val request = createDownloadRequest(
                url = url,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                contentLength = contentLength,
            )
            if (request == null) {
                callbacks.onError("此下載連結不是有效的 HTTP(S) 網址")
            } else {
                callbacks.onDownloadRequested(request)
            }
        }
        setOnLongClickListener { showContextMenuForHitResult() }
        gateway.attach(this)
    }

    /**
     * Returns a value-safe summary for the current HTTP(S) page.
     *
     * This must be called from the main thread, like every other [WebView] operation.
     */
    @MainThread
    fun currentCookieSummary(): CookieSummary {
        val currentUrl = currentHttpUrl()
        val allCookieNames = currentUrl?.let(::allCookieNamesForUrl).orEmpty()
        return CookieSummary(
            site = currentUrl?.let(::hostForUrl),
            cookieCount = allCookieNames.size,
            cookieNames = allCookieNames.take(MAX_COOKIE_NAMES_IN_SUMMARY),
            firstPartyCookiesEnabled = profileCookieManager.acceptCookie(),
            thirdPartyCookiesEnabled = profileCookieManager.acceptThirdPartyCookies(this),
            privateBrowsing = isPrivateBrowsing,
            supportsCompleteDataClearing = supportsCompleteDataClearing(),
        )
    }

    /**
     * Enables or disables first-party cookies for this WebView profile.
     *
     * CookieManager is profile-scoped, so an open-browsing change applies to other open tabs in
     * the same profile, while a private-browsing change remains confined to its private profile.
     */
    @MainThread
    fun setFirstPartyCookiesEnabled(enabled: Boolean): CookieSummary {
        firstPartyCookiesEnabled = enabled
        profileCookieManager.setAcceptCookie(enabled)
        if (!isPrivateBrowsing) {
            cookiePreferences.edit()
                .putBoolean(OPEN_FIRST_PARTY_COOKIES_KEY, enabled)
                .apply()
        }
        flushCookiesIfPersistent()
        return currentCookieSummary()
    }

    /**
     * Enables or disables third-party cookies for this WebView.
     *
     * Private browsing always keeps third-party cookies disabled so that toggling this control
     * cannot weaken the private profile's isolation policy.
     */
    @MainThread
    fun setThirdPartyCookiesEnabled(enabled: Boolean): CookieSummary {
        thirdPartyCookiesEnabled = enabled && !isPrivateBrowsing
        profileCookieManager.setAcceptThirdPartyCookies(this, thirdPartyCookiesEnabled)
        if (!isPrivateBrowsing) {
            cookiePreferences.edit()
                .putBoolean(OPEN_THIRD_PARTY_COOKIES_KEY, thirdPartyCookiesEnabled)
                .apply()
        }
        flushCookiesIfPersistent()
        return currentCookieSummary()
    }

    /**
     * Clears cookies, cache, service workers, and JavaScript storage for the current site.
     *
     * Providers with DELETE_BROWSING_DATA clear the complete site scope. Older providers clear
     * the current origin's accessible cookies and DOM storage and mark the result incomplete.
     * The callback is always invoked on the UI thread.
     */
    @MainThread
    fun clearCurrentSiteData(onComplete: (CookieClearResult) -> Unit = {}) {
        val currentUrl = currentHttpUrl()
        if (currentUrl == null) {
            onComplete(
                CookieClearResult(
                    success = false,
                    complete = false,
                    message = "目前沒有可清除資料的網站",
                ),
            )
            return
        }
        if (!supportsCompleteDataClearing()) {
            clearCurrentSiteDataWithLegacyFallback(currentUrl, onComplete)
            return
        }

        var clearedSite = hostForUrl(currentUrl)
        runCatching {
            clearedSite = WebStorageCompat.deleteBrowsingDataForSite(
                profileWebStorage,
                currentUrl,
            ) {
                flushCookiesIfPersistent()
                onComplete(CookieClearResult(success = true, clearedSite = clearedSite))
            }
        }.onFailure { error ->
            onComplete(
                CookieClearResult(
                    success = false,
                    clearedSite = clearedSite,
                    complete = false,
                    message = "清除網站資料失敗：${error.message.orEmpty()}",
                ),
            )
        }
    }

    /**
     * Clears every cookie and all website data in this WebView profile.
     *
     * Open browsing and private browsing have different profiles, so this never crosses the
     * privacy boundary between the two modes.
     */
    @MainThread
    fun clearAllSiteData(onComplete: (CookieClearResult) -> Unit = {}) {
        if (supportsCompleteDataClearing()) {
            runCatching {
                WebStorageCompat.deleteBrowsingData(profileWebStorage) {
                    flushCookiesIfPersistent()
                    onComplete(CookieClearResult(success = true))
                }
            }.onFailure { error ->
                onComplete(
                    CookieClearResult(
                        success = false,
                        complete = false,
                        message = "清除所有網站資料失敗：${error.message.orEmpty()}",
                    ),
                )
            }
            return
        }

        clearAllSiteDataWithLegacyFallback(onComplete)
    }

    /** Reloads the current page without changing its navigation entry. */
    @MainThread
    fun reloadCurrentPage() {
        if (currentHttpUrl() != null) reload()
    }

    fun loadNovelUrl(rawUrl: String): Result<Unit> = runCatching {
        val uri = Uri.parse(rawUrl.trim())
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
            "小說網址必須使用 HTTP 或 HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "小說網址缺少主機名稱" }
        loadUrl(uri.toString())
    }

    @MainThread
    fun requestResourceDownload(url: String, suggestedFileName: String? = null) {
        val request = createDownloadRequest(url, suggestedFileName = suggestedFileName)
        if (request == null) {
            callbacks.onError("此下載連結不是有效的 HTTP(S) 網址")
        } else {
            callbacks.onDownloadRequested(request)
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        cancelPendingScrollCallbacks()
        delayedCallbacks.toList().forEach(::removeCallbacks)
        delayedCallbacks.clear()
        popupTimeouts.keys.toList().forEach(::disposePopup)
        closePopupWindow()
        gateway.detach(this)
        if (isPrivateBrowsing) {
            clearFormData()
            clearCache(true)
        } else {
            profileCookieManager.flush()
        }
        stopLoading()
        focusNodeHandler.removeCallbacksAndMessages(null)
        setDownloadListener(null)
        setOnLongClickListener(null)
        setOnScrollChangeListener(null)
        webChromeClient = null
        webViewClient = WebViewClient()
        clearHistory()
        removeAllViews()
        destroy()
    }

    private fun notifyNavigationState() {
        callbacks.onNavigationStateChanged(canGoBack(), canGoForward())
    }

    private fun showContextMenuForHitResult(): Boolean {
        val result = hitTestResult ?: return false
        val extra = absoluteHttpUrl(result.extra)
        val seed = when (result.type) {
            HitTestResult.SRC_ANCHOR_TYPE -> FocusNodeSeed(linkUrl = extra)
            HitTestResult.IMAGE_TYPE -> FocusNodeSeed(imageUrl = extra)
            HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> FocusNodeSeed(imageUrl = extra)
            else -> return false
        }
        val message = focusNodeHandler.obtainMessage().apply { obj = seed }
        requestFocusNodeHref(message)
        return true
    }

    private fun dispatchContextMenu(
        linkUrl: String?,
        linkText: String?,
        imageUrl: String?,
    ) {
        if (linkUrl == null && imageUrl == null) return
        callbacks.onContextMenuRequested(
            WebContextMenuTarget(
                linkUrl = linkUrl,
                linkText = linkText,
                imageUrl = imageUrl,
                userAgent = settings.userAgentString,
                linkCookieHeader = linkUrl?.let { url ->
                    runCatching { profileCookieManager.getCookie(url) }.getOrNull()
                },
                imageCookieHeader = imageUrl?.let { url ->
                    runCatching { profileCookieManager.getCookie(url) }.getOrNull()
                },
                pageUrl = currentHttpUrl(),
            ),
        )
    }

    private fun createDownloadRequest(
        url: String,
        userAgent: String? = settings.userAgentString,
        contentDisposition: String? = null,
        mimeType: String? = null,
        contentLength: Long = -1,
        suggestedFileName: String? = null,
    ): WebDownloadRequest? {
        val absoluteUrl = absoluteHttpUrl(url) ?: return null
        return WebDownloadRequest(
            url = absoluteUrl,
            userAgent = userAgent,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            contentLength = contentLength,
            cookieHeader = runCatching { profileCookieManager.getCookie(absoluteUrl) }.getOrNull(),
            referrer = currentHttpUrl(),
            suggestedFileName = suggestedFileName,
        )
    }

    private fun absoluteHttpUrl(rawUrl: String?): String? = runCatching {
        val value = rawUrl?.trim().orEmpty()
        if (value.isEmpty()) return@runCatching null
        val resolved = java.net.URI(currentHttpUrl().orEmpty().ifBlank { value })
            .resolve(value)
            .toString()
        Uri.parse(resolved).takeIf { uri ->
            (uri.scheme.equals("http", ignoreCase = true) ||
                uri.scheme.equals("https", ignoreCase = true)) &&
                !uri.host.isNullOrBlank()
        }?.toString()
    }.getOrNull()

    private fun configureWebSettings(webSettings: WebSettings) {
        webSettings.apply {
            // Consent-management platforms commonly rely on JavaScript and DOM storage.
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
            offscreenPreRaster = false
        }
    }

    private fun applyCookiePolicy() {
        profileCookieManager.apply {
            // Open-browsing choices are stored separately so recreating a tab applies the
            // user's preference instead of silently restoring cookie access.  Private browsing
            // uses an isolated, memory-only profile and always keeps third-party cookies off.
            setAcceptCookie(firstPartyCookiesEnabled)
            setAcceptThirdPartyCookies(this@SecureNovelWebView, thirdPartyCookiesEnabled)
        }
    }

    private fun revealCookieConsentWhenReady(expectedUrl: String) {
        if (!usesCookieConsentViewportWorkaround(expectedUrl)) return
        CONSENT_REVEAL_DELAYS_MILLIS.forEach { delayMillis ->
            postTrackedDelayed(delayMillis) {
                if (!disposed && url == expectedUrl) {
                    evaluateJavascript(WebScripts.revealCookieConsent, null)
                }
            }
        }
    }

    private fun scheduleScrollIdle() {
        scrollIdleDeadlineMillis = SystemClock.uptimeMillis() + SCROLL_IDLE_DELAY_MILLIS
        if (scrollIdleCheckScheduled) return
        scrollIdleCheckScheduled = true
        postDelayed(scrollIdleCheck, SCROLL_IDLE_DELAY_MILLIS)
    }

    private fun cancelPendingScrollIdle() {
        removeCallbacks(scrollIdleCheck)
        scrollIdleCheckScheduled = false
    }

    private fun cancelPendingScrollCallbacks() {
        removeCallbacks(scrollFrameCallback)
        scrollFrameCallbackScheduled = false
        cancelPendingScrollIdle()
    }

    private fun postTrackedDelayed(delayMillis: Long, block: () -> Unit) {
        lateinit var callback: Runnable
        callback = Runnable {
            delayedCallbacks.remove(callback)
            if (!disposed) block()
        }
        delayedCallbacks += callback
        postDelayed(callback, delayMillis)
    }

    private fun closePopupWindow() {
        val (dialog, popup) = popupWindow ?: return
        popupWindow = null
        dialog.setOnDismissListener(null)
        dialog.dismiss()
        (popup.parent as? ViewGroup)?.removeView(popup)
        disposePopup(popup)
    }

    private fun disposePopup(popup: WebView) {
        popupTimeouts.remove(popup)?.let(popup::removeCallbacks)
        popup.stopLoading()
        popup.webChromeClient = null
        popup.webViewClient = WebViewClient()
        popup.removeAllViews()
        popup.destroy()
    }

    private fun usesCookieConsentViewportWorkaround(url: String): Boolean {
        val host = hostForUrl(url)?.lowercase() ?: return false
        return host == "nature.com" || host.endsWith(".nature.com")
    }

    private fun currentHttpUrl(): String? = runCatching {
        url
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let(Uri::parse)
            ?.takeIf { uri ->
                (uri.scheme.equals("http", ignoreCase = true) ||
                    uri.scheme.equals("https", ignoreCase = true)) &&
                    !uri.host.isNullOrBlank()
            }
            ?.toString()
    }.getOrNull()

    private fun hostForUrl(url: String): String? = runCatching {
        Uri.parse(url).host
    }.getOrNull()

    private fun allCookieNamesForUrl(url: String): List<String> {
        val cookieHeaders = runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) {
                CookieManagerCompat.getCookieInfo(profileCookieManager, url)
            } else {
                profileCookieManager.getCookie(url)
                    ?.split(';')
                    .orEmpty()
            }
        }.getOrDefault(emptyList())

        return cookieHeaders
            .asSequence()
            .map { header -> header.substringBefore('=').trim() }
            .filter(String::isNotEmpty)
            .distinct()
            .toList()
    }

    private fun supportsCompleteDataClearing(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)

    private fun flushCookiesIfPersistent() {
        if (!isPrivateBrowsing) profileCookieManager.flush()
    }

    private fun clearAllSiteDataWithLegacyFallback(
        onComplete: (CookieClearResult) -> Unit,
    ) {
        runCatching {
            profileCookieManager.removeAllCookies {
                // This callback reports whether any cookies existed, not whether the completed
                // removal operation itself succeeded. Clearing empty cookie storage is valid.
                val fallbackSucceeded = runCatching {
                    profileWebStorage.deleteAllData()
                    clearCache(true)
                    clearFormData()
                    flushCookiesIfPersistent()
                }.isSuccess
                onComplete(
                    CookieClearResult(
                        success = fallbackSucceeded,
                        complete = false,
                        message = if (fallbackSucceeded) {
                            "已以相容模式清除資料；此 WebView 未保證移除所有服務工作者資料"
                        } else {
                            "相容模式清除網站資料失敗"
                        },
                    ),
                )
            }
        }.onFailure { error ->
            onComplete(
                CookieClearResult(
                    success = false,
                    complete = false,
                    message = "清除所有網站資料失敗：${error.message.orEmpty()}",
                ),
            )
        }
    }

    private fun clearCurrentSiteDataWithLegacyFallback(
        currentUrl: String,
        onComplete: (CookieClearResult) -> Unit,
    ) {
        val site = hostForUrl(currentUrl)
        val cookieNames = allCookieNamesForUrl(currentUrl)

        fun finish(cookieWriteFailed: Boolean) {
            val result = runCatching {
                val uri = Uri.parse(currentUrl)
                val origin = "${uri.scheme}://${uri.authority}"
                profileWebStorage.deleteOrigin(origin)
                flushCookiesIfPersistent()
            }
            val success = result.isSuccess && !cookieWriteFailed
            onComplete(
                CookieClearResult(
                    success = success,
                    clearedSite = site,
                    complete = false,
                    message = when {
                        result.isFailure -> "相容模式清除目前網站資料失敗：${result.exceptionOrNull()?.message.orEmpty()}"
                        cookieWriteFailed -> "部分 Cookie 未能確認清除，其他網站儲存空間已清除"
                        else -> "已完成相容模式清除；部分不同網域或路徑的 Cookie 可能仍保留"
                    },
                ),
            )
        }

        if (cookieNames.isEmpty()) {
            finish(cookieWriteFailed = false)
            return
        }

        var pendingCookies = cookieNames.size
        var cookieWriteFailed = false
        cookieNames.forEach { name ->
            runCatching {
                profileCookieManager.setCookie(currentUrl, "$name=; Max-Age=0; Path=/") { wasSet ->
                    cookieWriteFailed = cookieWriteFailed || !wasSet
                    pendingCookies -= 1
                    if (pendingCookies == 0) finish(cookieWriteFailed)
                }
            }.onFailure {
                cookieWriteFailed = true
                pendingCookies -= 1
                if (pendingCookies == 0) finish(cookieWriteFailed)
            }
        }
    }

    private companion object {
        const val POPUP_TIMEOUT_MILLIS = 15_000L
        const val SCROLL_IDLE_DELAY_MILLIS = 320L
        const val MAX_COOKIE_NAMES_IN_SUMMARY = 32
        const val COOKIE_PREFERENCES_NAME = "browser_cookie_preferences"
        const val OPEN_FIRST_PARTY_COOKIES_KEY = "open_first_party_cookies_enabled"
        const val OPEN_THIRD_PARTY_COOKIES_KEY = "open_third_party_cookies_enabled"
        val CONSENT_REVEAL_DELAYS_MILLIS = longArrayOf(500L, 1_200L, 2_500L)
    }

    private data class FocusNodeSeed(
        val linkUrl: String? = null,
        val imageUrl: String? = null,
    )
}
