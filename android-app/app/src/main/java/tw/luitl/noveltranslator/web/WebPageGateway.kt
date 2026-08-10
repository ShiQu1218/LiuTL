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
import tw.luitl.noveltranslator.translation.canonicalPageUrl
import kotlin.coroutines.resume

class WebPageGateway : PageGateway {
    private var webView: WebView? = null
    private var generation: Long = 0
    private var lastKnownUrl: String? = null

    fun attach(view: WebView) {
        webView = view
        markNavigation(view.url)
    }

    fun detach(view: WebView) {
        if (webView === view) webView = null
    }

    fun beginMainFrameNavigation(url: String?) {
        generation += 1
        lastKnownUrl = url?.let(::safeCanonicalUrl)
    }

    fun markNavigation(url: String?) {
        val normalized = url?.let(::safeCanonicalUrl)
        if (normalized != null && normalized != lastKnownUrl) {
            generation += 1
            lastKnownUrl = normalized
        }
    }

    override suspend fun snapshot(): PageSnapshot? = withContext(Dispatchers.Main.immediate) {
        val view = webView ?: return@withContext null
        val expectedUrl = view.url?.let(::safeCanonicalUrl) ?: return@withContext null
        if (expectedUrl != lastKnownUrl) markNavigation(expectedUrl)
        val expectedGeneration = generation

        val encodedResult = view.evaluate(WebScripts.extractParagraphs) ?: return@withContext null
        if (generation != expectedGeneration) return@withContext null
        val currentUrl = view.url?.let(::safeCanonicalUrl) ?: return@withContext null
        if (currentUrl != expectedUrl) return@withContext null

        parseSnapshot(encodedResult, expectedGeneration)?.takeIf { snapshot ->
            safeCanonicalUrl(snapshot.pageUrl) == currentUrl
        }
    }

    override suspend fun render(
        snapshot: PageSnapshot,
        translations: List<RenderedTranslation>,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        if (translations.isEmpty()) return@withContext true
        val view = webView ?: return@withContext false
        if (snapshot.generation != generation) return@withContext false
        val currentUrl = view.url?.let(::safeCanonicalUrl) ?: return@withContext false
        if (safeCanonicalUrl(snapshot.pageUrl) != currentUrl) return@withContext false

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

        view.evaluate(WebScripts.renderTranslations(base64))
        snapshot.generation == generation &&
            view.url?.let(::safeCanonicalUrl) == currentUrl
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

    private fun safeCanonicalUrl(url: String): String? =
        runCatching { canonicalPageUrl(url) }.getOrNull()

    internal val generationForTesting: Long
        get() = generation
}
