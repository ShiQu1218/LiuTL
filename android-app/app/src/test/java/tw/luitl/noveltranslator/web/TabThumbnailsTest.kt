package tw.luitl.noveltranslator.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabThumbnailsTest {
    @Test
    fun `size keeps the card aspect ratio`() {
        assertEquals(360 to 545, tabThumbnailSize(1080, 2200))
    }

    @Test
    fun `size never upscales a narrow view`() {
        assertEquals(200, tabThumbnailSize(200, 2000)?.first)
    }

    @Test
    fun `size is capped by a short view`() {
        val size = tabThumbnailSize(1080, 600)!!
        assertEquals(360, size.first)
        assertTrue(size.second <= 200)
        assertTrue(size.second > 0)
    }

    @Test
    fun `size is null for an unlaid-out view`() {
        assertNull(tabThumbnailSize(0, 100))
        assertNull(tabThumbnailSize(100, 0))
        assertNull(tabThumbnailSize(-1, -1))
    }

    @Test
    fun `file name keeps safe characters`() {
        assertEquals("3f2a-BC_9.jpg", tabThumbnailFileName("3f2a-BC_9"))
    }

    @Test
    fun `file name neutralises path characters`() {
        assertEquals("______etc_passwd.jpg", tabThumbnailFileName("../../etc/passwd"))
        assertEquals("a_b_c_d.jpg", tabThumbnailFileName("a/b\\c:d"))
    }

    @Test
    fun `file name is null for blank ids`() {
        assertNull(tabThumbnailFileName(""))
        assertNull(tabThumbnailFileName("   "))
    }

    @Test
    fun `source size uses the full width and the card aspect`() {
        assertEquals(1080 to 1636, tabThumbnailSourceSize(1080, 2200))
    }

    @Test
    fun `source size is capped by the view height`() {
        assertEquals(1080 to 600, tabThumbnailSourceSize(1080, 600))
    }

    @Test
    fun `source size is null for an unlaid-out view`() {
        assertNull(tabThumbnailSourceSize(0, 100))
        assertNull(tabThumbnailSourceSize(100, 0))
    }

    @Test
    fun `uniform colour detection`() {
        assertTrue(isUniformColor(intArrayOf()))
        assertTrue(isUniformColor(intArrayOf(5, 5, 5)))
        assertFalse(isUniformColor(intArrayOf(5, 5, 6)))
        assertTrue(isUniformColor(intArrayOf(7)))
    }
}
