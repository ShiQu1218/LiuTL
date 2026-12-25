package tw.luitl.noveltranslator.web

import android.util.Base64
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import tw.luitl.noveltranslator.translation.PageGateway
import tw.luitl.noveltranslator.translation.PageParagraph
import tw.luitl.noveltranslator.translation.PageSnapshot
import tw.luitl.noveltranslator.translation.RenderedTranslation
import tw.luitl.noveltranslator.translation.TranslationDisplayMode
import tw.luitl.noveltranslator.translation.canonicalPageUrl
import kotlin.coroutines.resume

class WebPageGateway : PageGateway {
    private var webView: WebView? = null
    private var generation: Long = 0
    private var lastKnownUrl: String? = null
    private var lastKnownRawUrl: String? = null

    /** URL the current document was opened with; keeps one chapter key after [markUrlReplaced]. */
    private var documentUrl: String? = null

    fun attach(view: WebView) {
        if (webView !== view) generation += 1
        webView = view
        markNavigation(view, view.url)
    }

    fun detach(view: WebView) {
        if (webView === view) webView = null
    }

    fun beginMainFrameNavigation(view: WebView, url: String?) {
        if (webView !== view) return
        beginMainFrameNavigation(url)
    }

    internal fun beginMainFrameNavigation(url: String?) {
        generation += 1
        lastKnownUrl = url?.let(::safeCanonicalUrl)
        lastKnownRawUrl = url
        documentUrl = lastKnownUrl
    }

    /** The page rewrote its own URL with `history.replaceState`; its document did not change. */
    fun markUrlReplaced(view: WebView, url: String?) {
        if (webView !== view) return
        markUrlReplaced(url)
    }

    internal fun markUrlReplaced(url: String?) {
        lastKnownUrl = url?.let(::safeCanonicalUrl) ?: return
        lastKnownRawUrl = url
    }

    fun markNavigation(view: WebView, url: String?) {
        if (webView !== view) return
        markNavigation(url)
    }

    internal fun markNavigation(url: String?) {
        val normalized = url?.let(::safeCanonicalUrl)
        if (normalized != null &&
            (normalized != lastKnownUrl || url != lastKnownRawUrl)
        ) {
            generation += 1
            lastKnownUrl = normalized
            lastKnownRawUrl = url
            documentUrl = normalized
        }
    }

    override suspend fun snapshot(): PageSnapshot? = withContext(Dispatchers.Main.immediate) {
        val view = webView ?: return@withContext null
        val expectedUrl = view.url?.let(::safeCanonicalUrl) ?: return@withContext null
        if (expectedUrl != lastKnownUrl || view.url != lastKnownRawUrl) {
            markNavigation(view, view.url)
        }
        val expectedGeneration = generation

        val encodedResult = view.evaluate(WebScripts.extractParagraphs) ?: return@withContext null
        if (generation != expectedGeneration) return@withContext null
        val currentUrl = view.url?.let(::safeCanonicalUrl) ?: return@withContext null
        if (currentUrl != lastKnownUrl) return@withContext null

        val snapshot = withContext(Dispatchers.Default) {
            parseSnapshot(encodedResult, expectedGeneration)
        } ?: return@withContext null
        if (generation != expectedGeneration) return@withContext null
        val latestUrl = view.url?.let(::safeCanonicalUrl) ?: return@withContext null
        // The URL may have been replaced while the script ran.
        snapshot.takeIf { parsed ->
            latestUrl == lastKnownUrl &&
                safeCanonicalUrl(parsed.pageUrl) in setOf(expectedUrl, currentUrl)
        }?.let { parsed -> parsed.copy(pageUrl = documentUrl ?: parsed.pageUrl) }
    }

    override suspend fun render(
        snapshot: PageSnapshot,
        translations: List<RenderedTranslation>,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        if (translations.isEmpty()) return@withContext true
        val view = webView ?: return@withContext false
        if (!isSnapshotCurrent(snapshot, view.url)) return@withContext false

        val payload = JSONArray().apply {
            translations.forEach { translation ->
                put(
                    JSONObject()
                        .put("id", translation.paragraphId)
                        .put("text", translation.translatedText),
                )
            }
        }.toString().toByteArray(Charsets.UTF_8)
        val base64 = Base64.encodeToString(payload, Base64.NO_WRAP)

        val appliedCount = javascriptAppliedCount(view.evaluate(WebScripts.renderTranslations(base64)))
        appliedCount == translations.size && isSnapshotCurrent(snapshot, view.url)
    }

    /** Marks paragraphs whose translation failed with a tap-to-retry link. */
    suspend fun markFailedParagraphs(snapshot: PageSnapshot, paragraphIds: List<String>): Boolean =
        withContext(Dispatchers.Main.immediate) {
            if (paragraphIds.isEmpty()) return@withContext true
            val view = webView ?: return@withContext false
            if (!isSnapshotCurrent(snapshot, view.url)) return@withContext false
            val payload = JSONArray(paragraphIds).toString().toByteArray(Charsets.UTF_8)
            val base64 = Base64.encodeToString(payload, Base64.NO_WRAP)
            javascriptAppliedCount(view.evaluate(WebScripts.markFailedParagraphs(base64))) != null
        }

    suspend fun clearFailedMarks(): Boolean = withContext(Dispatchers.Main.immediate) {
        val view = webView ?: return@withContext false
        view.evaluate(WebScripts.clearFailedMarks)
        true
    }

    suspend fun applyDisplayMode(mode: TranslationDisplayMode): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val view = webView ?: return@withContext false
            val expectedGeneration = generation
            val expectedUrl = view.url?.let(::safeCanonicalUrl) ?: return@withContext false
            view.evaluate(WebScripts.applyDisplayMode(mode))
            generation == expectedGeneration &&
                view.url?.let(::safeCanonicalUrl) == expectedUrl
        }

    suspend fun clearTranslations(): Boolean = withContext(Dispatchers.Main.immediate) {
        val view = webView ?: return@withContext false
        val expectedGeneration = generation
        val expectedUrl = view.url?.let(::safeCanonicalUrl) ?: return@withContext false
        view.evaluate(WebScripts.clearTranslations)
        generation == expectedGeneration &&
            view.url?.let(::safeCanonicalUrl) == expectedUrl
    }

    private suspend fun WebView.evaluate(script: String): String? =
        suspendCancellableCoroutine { continuation ->
            evaluateJavascript(script) { value ->
                if (continuation.isActive) continuation.resume(value)
            }
        }

    private fun parseSnapshot(result: String, generation: Long): PageSnapshot? = runCatching {
        val decoded = JSONTokener(result).nextValue() as? String ?: return@runCatching null
        val root = JSONObject(decoded)
        val paragraphArray = root.getJSONArray("paragraphs")
        val paragraphs = buildList {
            for (index in 0 until paragraphArray.length()) {
                val item = paragraphArray.getJSONObject(index)
                add(
                    PageParagraph(
                        id = item.getString("id"),
                        text = item.getString("text"),
                        index = item.getInt("index"),
                        isVisible = item.optBoolean("visible", false),
                    ),
                )
            }
        }
        PageSnapshot(
            generation = generation,
            pageUrl = root.getString("url"),
            title = root.optString("title"),
            paragraphs = paragraphs,
        )
    }.getOrNull()

    /** True while the WebView still shows the document [snapshot] was read from. */
    internal fun isSnapshotCurrent(snapshot: PageSnapshot, viewUrl: String?): Boolean {
        if (snapshot.generation != generation) return false
        val currentUrl = viewUrl?.let(::safeCanonicalUrl) ?: return false
        return currentUrl == lastKnownUrl
    }

    private fun safeCanonicalUrl(url: String): String? =
        runCatching { canonicalPageUrl(url) }.getOrNull()

    internal val generationForTesting: Long
        get() = generation
}

internal fun javascriptAppliedCount(result: String?): Int? =
    result?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
