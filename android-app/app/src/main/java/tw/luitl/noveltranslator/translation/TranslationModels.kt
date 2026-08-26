package tw.luitl.noveltranslator.translation

import java.net.URI
import java.security.MessageDigest

const val TARGET_LANGUAGE = "zh-Hant-TW"
const val SOURCE_LANGUAGE = "auto"
const val DEFAULT_TRANSLATION_MODEL = "qwen3.5-9b"

enum class TranslationDisplayMode {
    ORIGINAL,
    BILINGUAL,
    TRANSLATION,
}

fun TranslationDisplayMode.includesOriginalText(): Boolean =
    this != TranslationDisplayMode.TRANSLATION

data class TranslationOptions(
    val provider: TranslationProvider = TranslationProvider.LOCAL_SERVER,
    val model: String = DEFAULT_TRANSLATION_MODEL,
    val sourceLanguage: String = SOURCE_LANGUAGE,
    val targetLanguage: String = TARGET_LANGUAGE,
)

data class PageParagraph(
    val id: String,
    val text: String,
    val index: Int,
    val isVisible: Boolean,
)

data class PageSnapshot(
    val generation: Long,
    val pageUrl: String,
    val title: String,
    val paragraphs: List<PageParagraph>,
) {
    val chapterKey: String = chapterKeyFor(pageUrl)
}

data class RenderedTranslation(
    val paragraphId: String,
    val translatedText: String,
)

data class TranslationRunResult(
    val restoredCount: Int,
    val translatedCount: Int,
    val candidateCount: Int,
    /** Number of cached translations that could not be applied because the page changed. */
    val deferredRenderCount: Int = 0,
    /** Non-fatal local-cache persistence issue; visible translations remain usable. */
    val cacheWarning: String? = null,
)

interface PageGateway {
    suspend fun snapshot(): PageSnapshot?

    suspend fun render(
        snapshot: PageSnapshot,
        translations: List<RenderedTranslation>,
    ): Boolean
}

fun chapterKeyFor(pageUrl: String): String {
    val canonical = canonicalPageUrl(pageUrl)
    return "sha256:${sha256(canonical)}"
}

fun canonicalPageUrl(pageUrl: String): String {
    val uri = URI(pageUrl.trim())
    require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
        "頁面網址必須使用 HTTP 或 HTTPS"
    }
    require(!uri.host.isNullOrBlank()) { "頁面網址缺少有效主機名稱" }
    return URI(
        uri.scheme.lowercase(),
        uri.userInfo,
        uri.host?.lowercase(),
        uri.port,
        uri.path.ifEmpty { "/" },
        uri.query,
        null,
    ).normalize().toASCIIString()
}

fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8))
    .joinToString("") { byte -> "%02x".format(byte) }

object ParagraphPrioritizer {
    fun select(
        paragraphs: List<PageParagraph>,
        prefetchCount: Int,
    ): List<PageParagraph> {
        if (paragraphs.isEmpty()) return emptyList()

        val ordered = paragraphs.sortedBy(PageParagraph::index)
        val visible = ordered.filter(PageParagraph::isVisible)
        if (visible.isEmpty()) return ordered.take(prefetchCount.coerceAtLeast(1))

        val visibleIds = visible.mapTo(mutableSetOf(), PageParagraph::id)
        val lastVisibleIndex = visible.maxOf(PageParagraph::index)
        val prefetched = ordered
            .asSequence()
            .filter { it.index > lastVisibleIndex }
            .take(prefetchCount.coerceAtLeast(0))
            .toList()

        return visible + prefetched.filterNot { it.id in visibleIds }
    }
}
