package tw.luitl.noveltranslator.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebScriptsTest {
    @Test
    fun `cookie consent script reveals choices without selecting one`() {
        val script = WebScripts.revealCookieConsent

        assertTrue(script.contains("isAcceptControl"))
        assertTrue(script.contains("isRejectControl"))
        assertTrue(script.contains("position', 'fixed"))
        assertFalse(script.contains(".click("))
    }

    @Test
    fun `translation output has no badge border or background`() {
        val script = WebScripts.renderTranslations("W10=")

        assertTrue(script.contains(".nt-translation"))
        assertFalse(script.contains("border-left:"))
        assertFalse(script.contains("background:"))
        assertFalse(script.contains("::before"))
        assertFalse(script.contains("content: '譯'"))
    }
}
