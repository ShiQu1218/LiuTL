package tw.luitl.noveltranslator.web

import java.net.URI
import java.net.URLEncoder

private const val SEARCH_ENDPOINT = "https://www.google.com/search?q="

/**
 * Where the current page sits in the tab history. `history.replaceState` changes the URL but not
 * this; `pushState` moves the index, or shifts the previous entry once the history is full.
 */
internal data class HistoryPosition(val index: Int, val previousUrl: String?)

fun browserInputToUrl(rawInput: String): String {
    val input = rawInput.trim()
    require(input.isNotEmpty()) { "請輸入網址或搜尋文字" }

    val explicit = runCatching { URI(input) }.getOrNull()
    if (explicit?.scheme.equals("http", true) || explicit?.scheme.equals("https", true)) {
        require(!explicit?.host.isNullOrBlank()) { "網址缺少主機名稱" }
        return explicit.toString()
    }

    if (!input.any(Char::isWhitespace) && looksLikeHost(input)) {
        val candidate = runCatching { URI("https://$input") }.getOrNull()
        if (!candidate?.host.isNullOrBlank()) return candidate.toString()
    }

    return SEARCH_ENDPOINT + URLEncoder.encode(input, Charsets.UTF_8.name())
}

private fun looksLikeHost(input: String): Boolean {
    val authority = input.substringBefore('/').substringBefore('?').substringBefore('#')
    val host = authority.substringBeforeLast(':', authority)
    return host.equals("localhost", true) ||
        host.contains('.') ||
        host.startsWith('[')
}
