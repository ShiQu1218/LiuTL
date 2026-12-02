package tw.luitl.noveltranslator.translation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URI
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

const val TARGET_LANGUAGE = "zh-Hant-TW"
const val SOURCE_LANGUAGE = "auto"
const val DEFAULT_TRANSLATION_MODEL = "qwen3.5-9b"

private const val CONTEXT_SCOPE_ID_MAX_LENGTH = 256
private const val CONTEXT_SOURCE_URL_MAX_LENGTH = 2_048
private const val CONTEXT_TITLE_MAX_LENGTH = 512
private const val CONTEXT_AUTHOR_MAX_LENGTH = 256

private val contextScopeIdPattern = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{0,255}$")
private val contextContentTypes = setOf(
    "auto",
    "novel",
    "technical",
    "localization",
    "formal_document",
    "generic",
)
private val contextRetentionPolicies = setOf("auto", "session", "scope")

private val chapterTitleSuffix = Regex(
    """(?:\s*[-|｜—–:：]\s*)?(?:chapter\s*\d+[\w.-]*|chap\.?\s*\d+[\w.-]*|episode\s*\d+[\w.-]*|volume\s*\d+[\w.-]*|第\s*[0-9０-９零〇一二三四五六七八九十百千萬]+\s*[章話回節])(?:\s*[-|｜—–:：].*)?$""",
    RegexOption.IGNORE_CASE,
)
private val chapterTitleMarker = Regex(
    """(?:\bchapter\b|\bchap\.?(?:\s|$)|\bepisode\b|\bvolume\b|第\s*[0-9０-９零〇一二三四五六七八九十百千萬]+\s*[章話回節])""",
    RegexOption.IGNORE_CASE,
)
private val chapterPathSegment = Regex(
    """^(?:(?:chapter|chap\.?|episode|volume)(?:[-_.]?\d+[\w.-]*)?|第\s*[0-9０-９零〇一二三四五六七八九十百千萬]+\s*[章話回節])$""",
    RegexOption.IGNORE_CASE,
)

enum class TranslationDisplayMode {
    ORIGINAL,
    BILINGUAL,
    TRANSLATION,
}

@Serializable
enum class TranslationCacheMode {
    @SerialName("persistent")
    PERSISTENT,

    @SerialName("ephemeral")
    EPHEMERAL,
}

fun TranslationDisplayMode.includesOriginalText(): Boolean =
    this != TranslationDisplayMode.TRANSLATION

data class TranslationOptions(
    val provider: TranslationProvider = TranslationProvider.LOCAL_SERVER,
    val model: String = DEFAULT_TRANSLATION_MODEL,
    val sourceLanguage: String = SOURCE_LANGUAGE,
    val targetLanguage: String = TARGET_LANGUAGE,
    /** Optional server profile; defaults preserve legacy auto-detection behaviour. */
    val contentType: String = "auto",
    /** Stable identifier for a glossary shared across pages or documents. */
    val scopeId: String? = null,
    /** Requested glossary retention policy. */
    val retention: String = "auto",
    /** Whether novel terminology may be retained and reused across chapters. */
    val novelTerminologyMemoryEnabled: Boolean = true,
    /** Optional work or document author used to disambiguate a persistent scope. */
    val author: String? = null,
    /** Whether translations may be read from or written to persistent caches. */
    val cacheMode: TranslationCacheMode = TranslationCacheMode.PERSISTENT,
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

    /** Paragraph hashes are shared by cache restore, candidate selection, and writes. */
    internal val sourceHashesByParagraphId: Map<String, String> by lazy {
        buildMap(paragraphs.size) {
            paragraphs.forEach { paragraph ->
                put(paragraph.id, sha256(paragraph.text))
            }
        }
    }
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
    /** Untranslated paragraphs inside the look-ahead window that this run did not take. */
    val remainingAheadCount: Int = 0,
    /** Segments the server could not translate while the rest of their batch succeeded. */
    val failedSegments: List<FailedSegment> = emptyList(),
)

/** One source text that failed; [paragraphIds] are every DOM paragraph sharing it. */
data class FailedSegment(
    val paragraphIds: List<String>,
    val code: String,
    val message: String,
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

/**
 * URL metadata sent to the translation server.
 *
 * Page identity keeps its query string in [canonicalPageUrl], but glossary
 * metadata deliberately excludes credentials, query parameters and fragments.
 * An overlong URL is omitted instead of being cut into a different document.
 */
internal fun contextSourceUrlFor(pageUrl: String): String? = runCatching {
    val canonical = URI(canonicalPageUrl(pageUrl))
    URI(
        canonical.scheme.lowercase(Locale.ROOT),
        null,
        canonical.host?.lowercase(Locale.ROOT),
        canonical.port,
        canonical.path.orEmpty().ifEmpty { "/" },
        null,
        null,
    )
        .normalize()
        .toASCIIString()
        .takeIf { it.length <= CONTEXT_SOURCE_URL_MAX_LENGTH }
}.getOrNull()

internal fun contextContentTypeFor(value: String): String = value
    .trim()
    .lowercase(Locale.ROOT)
    .takeIf { it in contextContentTypes }
    ?: "auto"

internal fun contextRetentionFor(value: String): String = value
    .trim()
    .lowercase(Locale.ROOT)
    .takeIf { it in contextRetentionPolicies }
    ?: "auto"

internal fun contextScopeIdFor(value: String?): String? = value
    ?.let { Normalizer.normalize(it, Normalizer.Form.NFKC).trim() }
    ?.takeIf { it.length <= CONTEXT_SCOPE_ID_MAX_LENGTH && contextScopeIdPattern.matches(it) }

internal fun contextTitleFor(value: String): String? {
    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).trim()
    return normalized.takeIf {
        it.isNotEmpty() && it.length <= CONTEXT_TITLE_MAX_LENGTH
    }
}

internal fun contextAuthorFor(value: String?): String? {
    val normalized = value
        ?.let { Normalizer.normalize(it, Normalizer.Form.NFKC).trim() }
        ?: return null
    return normalized.takeIf {
        it.isNotEmpty() && it.length <= CONTEXT_AUTHOR_MAX_LENGTH
    }
}

internal fun resolveContentType(contentType: String, title: String?): String {
    val normalizedContentType = contextContentTypeFor(contentType)
    if (normalizedContentType != "auto") return normalizedContentType
    val normalizedTitle = contextTitleFor(title.orEmpty()).orEmpty()
        .split(Regex("\\s+"))
        .filter(String::isNotEmpty)
        .joinToString(" ")
    val baseTitle = chapterTitleSuffix
        .replace(normalizedTitle, "")
        .trim(' ', '-', '|', '｜', '—', '–', ':', '：')
    val titleLooksLikeNovel = chapterTitleMarker.containsMatchIn(normalizedTitle) && baseTitle.isNotBlank()
    return if (titleLooksLikeNovel) "novel" else "generic"
}

/**
 * Local namespace state key for persistent glossary contexts.
 *
 * It deliberately is not the server scope ID. It only avoids treating unrelated
 * glossary scopes as one model namespace before the server returns its
 * authoritative cache namespace.
 */
fun glossaryContextStateKeyFor(
    pageUrl: String,
    title: String,
    contentType: String = "auto",
    scopeId: String? = null,
    retention: String = "auto",
    author: String? = null,
): String {
    val normalizedTitle = contextTitleFor(title).orEmpty()
        .split(Regex("\\s+"))
        .filter(String::isNotEmpty)
        .joinToString(" ")
    val baseTitle = chapterTitleSuffix
        .replace(normalizedTitle, "")
        .trim(' ', '-', '|', '｜', '—', '–', ':', '：')
    val normalizedRetention = contextRetentionFor(retention)
    val normalizedScopeId = contextScopeIdFor(scopeId)
    val normalizedAuthor = contextAuthorFor(author).orEmpty().lowercase(Locale.ROOT)
    val effectiveContentType = resolveContentType(contentType, title)
    val sessionProfileStateKey = if (effectiveContentType == "generic") {
        ""
    } else {
        "profile:$effectiveContentType"
    }
    val persists = when (normalizedRetention) {
        "scope" -> true
        "session" -> false
        else -> normalizedScopeId != null || effectiveContentType in setOf(
            "novel",
            "technical",
            "localization",
            "formal_document",
        )
    }
    if (!persists) {
        // Session-only profiles still use a distinct server prompt/cache
        // namespace, even though they never retain glossary candidates.
        return sessionProfileStateKey
    }

    if (normalizedScopeId != null) {
        return "context:${sha256("explicit:$normalizedScopeId")}"
    }

    val sourceUrl = contextSourceUrlFor(pageUrl)
    if (effectiveContentType == "novel") {
        val workIdentity = novelSourceIdentityFor(sourceUrl)
        if (baseTitle.isBlank() || workIdentity.isBlank()) return sessionProfileStateKey
        return "novel:${sha256("$effectiveContentType\u0000$workIdentity\u0000${baseTitle.lowercase(Locale.ROOT)}\u0000$normalizedAuthor")}"
    }

    // Non-novel profiles are document-scoped unless callers deliberately
    // supply scopeId. Keep the pre-response namespace state equally narrow.
    val documentIdentity = sourceUrl ?: return sessionProfileStateKey
    return "context:${sha256("$effectiveContentType\u0000document\u0000$documentIdentity")}"
}

private fun contextOriginFor(sourceUrl: String): String? = runCatching {
    val uri = URI(sourceUrl)
    val defaultPort = if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
    val port = uri.port.takeIf { it != -1 && it != defaultPort }
    val host = requireNotNull(uri.host) { "來源網址缺少主機名稱" }
        .lowercase(Locale.ROOT)
    buildString {
        append(uri.scheme.lowercase(Locale.ROOT))
        append("://")
        if (host.contains(':')) append('[').append(host).append(']') else append(host)
        port?.let { append(':').append(it) }
    }
}.getOrNull()

private fun novelSourceIdentityFor(sourceUrl: String?): String {
    if (sourceUrl == null) return ""
    val uri = runCatching { URI(sourceUrl) }.getOrNull() ?: return ""
    val origin = contextOriginFor(sourceUrl) ?: return ""
    val segments = uri.path
        .orEmpty()
        .split('/')
        .filter(String::isNotEmpty)
    val chapterIndex = segments.indexOfFirst(chapterPathSegment::matches)
    val workSegments = if (chapterIndex >= 0) segments.take(chapterIndex) else segments
    if (workSegments.isEmpty()) return ""
    val workPath = workSegments.joinToString(separator = "/", prefix = "/")
    return origin + workPath
}

fun sha256(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
    val encoded = CharArray(digest.size * 2)
    digest.forEachIndexed { index, byte ->
        val unsigned = byte.toInt() and 0xff
        encoded[index * 2] = HEX_DIGITS[unsigned ushr 4]
        encoded[index * 2 + 1] = HEX_DIGITS[unsigned and 0x0f]
    }
    return String(encoded)
}

private const val HEX_DIGITS = "0123456789abcdef"

object ParagraphPrioritizer {
    fun select(
        paragraphs: List<PageParagraph>,
        prefetchCount: Int,
    ): List<PageParagraph> {
        if (paragraphs.isEmpty()) return emptyList()

        var alreadyOrdered = true
        for (index in 1 until paragraphs.size) {
            if (paragraphs[index - 1].index > paragraphs[index].index) {
                alreadyOrdered = false
                break
            }
        }
        val ordered = if (alreadyOrdered) {
            paragraphs
        } else {
            paragraphs.sortedBy(PageParagraph::index)
        }
        val visible = ordered.filter(PageParagraph::isVisible)
        if (visible.isEmpty()) return ordered.take(prefetchCount.coerceAtLeast(1))

        val visibleIds = visible.mapTo(mutableSetOf(), PageParagraph::id)
        val lastVisibleIndex = visible.last().index
        val prefetched = ordered
            .asSequence()
            .filter { it.index > lastVisibleIndex }
            .take(prefetchCount.coerceAtLeast(0))
            .toList()

        return visible + prefetched.filterNot { it.id in visibleIds }
    }

    data class NearestSelection(
        val candidates: List<PageParagraph>,
        val remainingAheadCount: Int,
    )

    /**
     * Visible untranslated paragraphs first, then the nearest untranslated ones after the
     * viewport. Only the first [aheadWindow] paragraphs after the viewport are considered, so
     * repeated runs stop once that window is fully translated.
     */
    fun selectNearestUntranslated(
        paragraphs: List<PageParagraph>,
        isTranslated: (PageParagraph) -> Boolean,
        aheadLimit: Int,
        aheadWindow: Int,
    ): NearestSelection {
        if (paragraphs.isEmpty()) return NearestSelection(emptyList(), 0)

        val ordered = if (paragraphs.zipWithNext().all { (a, b) -> a.index <= b.index }) {
            paragraphs
        } else {
            paragraphs.sortedBy(PageParagraph::index)
        }
        val window = aheadWindow.coerceAtLeast(0)
        val visible = ordered.filter(PageParagraph::isVisible)
        if (visible.isEmpty()) {
            val untranslated = ordered.take(window).filterNot(isTranslated)
            val limit = aheadLimit.coerceAtLeast(1)
            return NearestSelection(
                candidates = untranslated.take(limit),
                remainingAheadCount = untranslated.size - minOf(limit, untranslated.size),
            )
        }

        val lastVisibleIndex = visible.last().index
        val aheadUntranslated = ordered
            .asSequence()
            .filter { it.index > lastVisibleIndex }
            .take(window)
            .filterNot(isTranslated)
            .toList()
        val limit = aheadLimit.coerceAtLeast(0)
        return NearestSelection(
            candidates = visible.filterNot(isTranslated) + aheadUntranslated.take(limit),
            remainingAheadCount = aheadUntranslated.size - minOf(limit, aheadUntranslated.size),
        )
    }
}
