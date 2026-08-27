package tw.luitl.noveltranslator.browser

import java.util.UUID

enum class BrowsingMode {
    PRIVATE,
    OPEN,
}

data class PrivateBrowserSession(
    val tabs: List<BrowserTab> = emptyList(),
    val activeTabId: String = "",
) {
    val activeTab: BrowserTab?
        get() = tabs.firstOrNull { it.id == activeTabId }
}

class PrivateBrowserSessionController(
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    var session: PrivateBrowserSession = PrivateBrowserSession()
        private set

    fun ensureTab(): PrivateBrowserSession {
        if (session.tabs.isEmpty()) createTab()
        return session
    }

    fun createTab(
        url: String = "",
        title: String = DEFAULT_TAB_TITLE,
    ): PrivateBrowserSession {
        val tab = BrowserTab(
            id = nextId(),
            title = title.trim().ifEmpty { url.trim().ifEmpty { DEFAULT_TAB_TITLE } },
            url = url.trim(),
        )
        session = session.copy(
            tabs = session.tabs + tab,
            activeTabId = tab.id,
        )
        return session
    }

    fun switchTab(tabId: String): PrivateBrowserSession {
        if (session.tabs.any { it.id == tabId }) {
            session = session.copy(activeTabId = tabId)
        }
        return session
    }

    fun closeTab(tabId: String): PrivateBrowserSession {
        val closingIndex = session.tabs.indexOfFirst { it.id == tabId }
        if (closingIndex < 0) return session
        val remaining = session.tabs.filterNot { it.id == tabId }
        val activeId = when {
            remaining.isEmpty() -> ""
            session.activeTabId != tabId -> session.activeTabId
            else -> remaining[closingIndex.coerceAtMost(remaining.lastIndex)].id
        }
        session = PrivateBrowserSession(remaining, activeId)
        return session
    }

    fun updateTab(tabId: String, title: String, url: String): PrivateBrowserSession {
        val cleanUrl = url.trim()
        session = session.copy(
            tabs = session.tabs.map { tab ->
                if (tab.id == tabId) {
                    tab.copy(
                        title = title.trim().ifEmpty {
                            cleanUrl.ifEmpty { DEFAULT_TAB_TITLE }
                        },
                        url = cleanUrl,
                    )
                } else {
                    tab
                }
            },
        )
        return session
    }

    fun clear() {
        session = PrivateBrowserSession()
    }

    private fun nextId(): String {
        val used = session.tabs.mapTo(mutableSetOf()) { it.id }
        repeat(8) {
            val suffix = idGenerator().trim()
            val candidate = "private-${suffix.ifEmpty { used.size + 1 }}"
            if (candidate !in used) return candidate
        }
        var suffix = used.size + 1
        while ("private-$suffix" in used) suffix += 1
        return "private-$suffix"
    }
}
