package tw.luitl.noveltranslator.browser

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.UUID

const val DEFAULT_TAB_ID = "initial-tab"
const val DEFAULT_TAB_TITLE = "新分頁"

@Serializable
data class BrowserTab(
    val id: String,
    val title: String,
    val url: String,
)

@Serializable
data class Bookmark(
    val id: String,
    val title: String,
    val url: String,
)

@Serializable
data class BrowserSession(
    val tabs: List<BrowserTab> = emptyList(),
    val activeTabId: String = "",
    val bookmarks: List<Bookmark> = emptyList(),
) {
    val activeTab: BrowserTab?
        get() = tabs.firstOrNull { it.id == activeTabId }
}

private val Context.browserDataStore by preferencesDataStore(name = "browser_session")

private val browserJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal interface BrowserSessionStore {
    val encodedSession: Flow<String?>

    /** Atomically transforms the persisted JSON and returns the new encoded value. */
    suspend fun update(transform: (String?) -> String): String
}

private class DataStoreBrowserSessionStore(context: Context) : BrowserSessionStore {
    private val dataStore = context.browserDataStore

    private object Keys {
        val session = stringPreferencesKey("session_json")
    }

    override val encodedSession: Flow<String?> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { preferences -> runCatching { preferences[Keys.session] }.getOrNull() }

    override suspend fun update(transform: (String?) -> String): String {
        var updated = ""
        dataStore.edit { preferences ->
            updated = transform(runCatching { preferences[Keys.session] }.getOrNull())
            preferences[Keys.session] = updated
        }
        return updated
    }
}

class BrowserRepository private constructor(
    private val store: BrowserSessionStore,
    private val idGenerator: () -> String,
) {
    constructor(context: Context) : this(
        DataStoreBrowserSessionStore(context.applicationContext),
        { UUID.randomUUID().toString() },
    )

    internal constructor(
        store: BrowserSessionStore,
        idGenerator: () -> String = { UUID.randomUUID().toString() },
        testOnly: Unit = Unit,
    ) : this(store, idGenerator)

    val session: Flow<BrowserSession> = store.encodedSession
        .map(::decodeBrowserSession)
        .distinctUntilChanged()

    suspend fun createTab(
        url: String = "",
        title: String = DEFAULT_TAB_TITLE,
    ): BrowserSession = mutate { current ->
        val tab = BrowserTab(
            id = nextId("tab", current.tabs.mapTo(mutableSetOf()) { it.id }),
            title = normalizedTitle(title, url),
            url = url.trim(),
        )
        current.copy(
            tabs = current.tabs + tab,
            activeTabId = tab.id,
        )
    }

    suspend fun switchTab(tabId: String): BrowserSession = mutate { current ->
        if (current.tabs.any { it.id == tabId }) {
            current.copy(activeTabId = tabId)
        } else {
            current
        }
    }

    suspend fun closeTab(tabId: String): BrowserSession = mutate { current ->
        val closingIndex = current.tabs.indexOfFirst { it.id == tabId }
        if (closingIndex < 0) return@mutate current

        val remaining = current.tabs.filterNot { it.id == tabId }.toMutableList()
        if (remaining.isEmpty()) {
            remaining += blankTab(nextId("tab", emptySet()))
        }
        val activeId = if (current.activeTabId != tabId) {
            current.activeTabId
        } else {
            remaining[closingIndex.coerceAtMost(remaining.lastIndex)].id
        }
        current.copy(tabs = remaining, activeTabId = activeId)
    }

    suspend fun updateTab(
        tabId: String,
        title: String,
        url: String,
    ): BrowserSession = mutate { current ->
        val cleanUrl = url.trim()
        current.copy(
            tabs = current.tabs.map { tab ->
                if (tab.id == tabId) {
                    tab.copy(title = normalizedTitle(title, cleanUrl), url = cleanUrl)
                } else {
                    tab
                }
            },
        )
    }

    suspend fun addBookmark(title: String, url: String): BrowserSession {
        val cleanUrl = url.trim()
        require(cleanUrl.isNotEmpty()) { "書籤網址不可空白" }
        return mutate { current ->
            val cleanTitle = normalizedTitle(title, cleanUrl)
            val existing = current.bookmarks.firstOrNull { it.url == cleanUrl }
            if (existing != null) {
                current.copy(
                    bookmarks = current.bookmarks.map { bookmark ->
                        if (bookmark.id == existing.id) bookmark.copy(title = cleanTitle) else bookmark
                    },
                )
            } else {
                current.copy(
                    bookmarks = current.bookmarks + Bookmark(
                        id = nextId(
                            prefix = "bookmark",
                            usedIds = current.bookmarks.mapTo(mutableSetOf()) { it.id },
                        ),
                        title = cleanTitle,
                        url = cleanUrl,
                    ),
                )
            }
        }
    }

    suspend fun removeBookmark(bookmarkId: String): BrowserSession = mutate { current ->
        current.copy(bookmarks = current.bookmarks.filterNot { it.id == bookmarkId })
    }

    suspend fun toggleBookmark(title: String, url: String): BrowserSession {
        val cleanUrl = url.trim()
        require(cleanUrl.isNotEmpty()) { "書籤網址不可空白" }
        return mutate { current ->
            if (current.bookmarks.any { it.url == cleanUrl }) {
                current.copy(bookmarks = current.bookmarks.filterNot { it.url == cleanUrl })
            } else {
                current.copy(
                    bookmarks = current.bookmarks + Bookmark(
                        id = nextId(
                            prefix = "bookmark",
                            usedIds = current.bookmarks.mapTo(mutableSetOf()) { it.id },
                        ),
                        title = normalizedTitle(title, cleanUrl),
                        url = cleanUrl,
                    ),
                )
            }
        }
    }

    private suspend fun mutate(
        transform: (BrowserSession) -> BrowserSession,
    ): BrowserSession {
        var updated: BrowserSession? = null
        val encoded = store.update { currentJson ->
            val sanitized = sanitizeBrowserSession(transform(decodeBrowserSession(currentJson))).also {
                updated = it
            }
            browserJson.encodeToString(sanitized)
        }
        return updated ?: decodeBrowserSession(encoded)
    }

    private fun nextId(prefix: String, usedIds: Set<String>): String {
        repeat(8) {
            val candidate = idGenerator().trim()
            if (candidate.isNotEmpty() && candidate !in usedIds) return candidate
        }
        var suffix = usedIds.size + 1
        while ("$prefix-$suffix" in usedIds) suffix += 1
        return "$prefix-$suffix"
    }
}

internal fun defaultBrowserSession(): BrowserSession = BrowserSession(
    tabs = listOf(blankTab(DEFAULT_TAB_ID)),
    activeTabId = DEFAULT_TAB_ID,
)

internal fun decodeBrowserSession(encoded: String?): BrowserSession {
    if (encoded.isNullOrBlank()) return defaultBrowserSession()
    return runCatching {
        browserJson.decodeFromString<BrowserSession>(encoded)
    }.map(::sanitizeBrowserSession)
        .getOrElse { defaultBrowserSession() }
}

internal fun sanitizeBrowserSession(session: BrowserSession): BrowserSession {
    val usedTabIds = mutableSetOf<String>()
    val tabs = session.tabs.mapIndexed { index, tab ->
        val preferredId = tab.id.trim().ifEmpty { "restored-tab-${index + 1}" }
        val id = uniqueRestoredId(preferredId, usedTabIds)
        BrowserTab(
            id = id,
            title = normalizedTitle(tab.title, tab.url),
            url = tab.url.trim(),
        )
    }.ifEmpty { listOf(blankTab(DEFAULT_TAB_ID)) }

    val usedBookmarkIds = mutableSetOf<String>()
    val seenUrls = mutableSetOf<String>()
    val bookmarks = session.bookmarks.mapIndexedNotNull { index, bookmark ->
        val cleanUrl = bookmark.url.trim()
        if (cleanUrl.isEmpty() || !seenUrls.add(cleanUrl)) return@mapIndexedNotNull null
        val preferredId = bookmark.id.trim().ifEmpty { "restored-bookmark-${index + 1}" }
        Bookmark(
            id = uniqueRestoredId(preferredId, usedBookmarkIds),
            title = normalizedTitle(bookmark.title, cleanUrl),
            url = cleanUrl,
        )
    }

    val activeTabId = session.activeTabId.takeIf { candidate ->
        tabs.any { it.id == candidate }
    } ?: tabs.first().id
    return BrowserSession(tabs, activeTabId, bookmarks)
}

private fun blankTab(id: String) = BrowserTab(
    id = id,
    title = DEFAULT_TAB_TITLE,
    url = "",
)

private fun normalizedTitle(title: String, url: String): String {
    return title.trim().ifEmpty { url.trim().ifEmpty { DEFAULT_TAB_TITLE } }
}

private fun uniqueRestoredId(preferred: String, usedIds: MutableSet<String>): String {
    if (usedIds.add(preferred)) return preferred
    var suffix = 2
    while (!usedIds.add("$preferred-$suffix")) suffix += 1
    return "$preferred-$suffix"
}
