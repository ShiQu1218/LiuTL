package tw.luitl.noveltranslator.browser

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserRepositoryTest {
    @Test
    fun `new install starts with one active blank tab`() = runTest {
        val session = BrowserRepository(MemoryBrowserSessionStore()).session.first()

        assertEquals(1, session.tabs.size)
        assertEquals(DEFAULT_TAB_ID, session.activeTabId)
        assertEquals(DEFAULT_TAB_TITLE, session.activeTab?.title)
        assertEquals("", session.activeTab?.url)
        assertTrue(session.bookmarks.isEmpty())
    }

    @Test
    fun `tabs metadata and active tab survive repository recreation`() = runTest {
        val store = MemoryBrowserSessionStore()
        val ids = ArrayDeque(listOf("tab-one", "tab-two"))
        val repository = BrowserRepository(store, idGenerator = { ids.removeFirst() })

        repository.updateTab(DEFAULT_TAB_ID, "首頁", "https://example.com/")
        repository.createTab("https://example.com/chapter-1", "第一章")
        repository.createTab()
        repository.switchTab("tab-one")

        val recreated = BrowserRepository(store).session.first()
        assertEquals(3, recreated.tabs.size)
        assertEquals("tab-one", recreated.activeTabId)
        assertEquals("第一章", recreated.activeTab?.title)
        assertEquals("https://example.com/chapter-1", recreated.activeTab?.url)
        assertEquals("首頁", recreated.tabs.first().title)
    }

    @Test
    fun `closing tabs selects a neighbor and always leaves a blank tab`() = runTest {
        val store = MemoryBrowserSessionStore()
        val ids = ArrayDeque(listOf("second", "replacement"))
        val repository = BrowserRepository(store, idGenerator = { ids.removeFirst() })
        repository.createTab("https://example.com", "Example")

        var session = repository.closeTab("second")
        assertEquals(DEFAULT_TAB_ID, session.activeTabId)

        session = repository.closeTab(DEFAULT_TAB_ID)
        assertEquals(1, session.tabs.size)
        assertEquals("replacement", session.activeTabId)
        assertEquals("", session.activeTab?.url)
    }

    @Test
    fun `bookmarks can be added updated removed and toggled`() = runTest {
        val store = MemoryBrowserSessionStore()
        val ids = ArrayDeque(listOf("bookmark-one", "bookmark-two"))
        val repository = BrowserRepository(store, idGenerator = { ids.removeFirst() })

        var session = repository.addBookmark("第一章", "https://example.com/chapter-1")
        assertEquals(1, session.bookmarks.size)
        assertEquals("bookmark-one", session.bookmarks.single().id)

        session = repository.addBookmark("更新標題", "https://example.com/chapter-1")
        assertEquals(1, session.bookmarks.size)
        assertEquals("更新標題", session.bookmarks.single().title)

        session = repository.toggleBookmark("第一章", "https://example.com/chapter-1")
        assertTrue(session.bookmarks.isEmpty())

        session = repository.toggleBookmark("第二章", "https://example.com/chapter-2")
        assertEquals("bookmark-two", session.bookmarks.single().id)

        session = repository.removeBookmark("bookmark-two")
        assertTrue(session.bookmarks.isEmpty())
    }

    @Test
    fun `invalid JSON safely reloads the default session`() = runTest {
        val store = MemoryBrowserSessionStore("{ definitely-not-json")

        val reloaded = BrowserRepository(store).session.first()

        assertEquals(defaultBrowserSession(), reloaded)
    }

    @Test
    fun `malformed fields are sanitized while unknown fields are ignored`() {
        val decoded = decodeBrowserSession(
            """
                {
                  "tabs": [
                    {"id":"same", "title":"", "url":" https://example.com/one "},
                    {"id":"same", "title":"Two", "url":"https://example.com/two"}
                  ],
                  "activeTabId":"missing",
                  "bookmarks": [
                    {"id":"", "title":"", "url":" https://example.com/one "},
                    {"id":"duplicate", "title":"Duplicate", "url":"https://example.com/one"},
                    {"id":"empty", "title":"Empty", "url":""}
                  ],
                  "futureField": true
                }
            """.trimIndent(),
        )

        assertEquals(listOf("same", "same-2"), decoded.tabs.map { it.id })
        assertEquals("same", decoded.activeTabId)
        assertEquals("https://example.com/one", decoded.tabs.first().title)
        assertEquals(1, decoded.bookmarks.size)
        assertEquals("restored-bookmark-1", decoded.bookmarks.single().id)
        assertFalse(decoded.bookmarks.single().url.startsWith(" "))
    }
}

private class MemoryBrowserSessionStore(initial: String? = null) : BrowserSessionStore {
    private val state = MutableStateFlow(initial)
    private val mutex = Mutex()

    override val encodedSession: Flow<String?> = state

    override suspend fun update(transform: (String?) -> String): String = mutex.withLock {
        transform(state.value).also { state.value = it }
    }
}
