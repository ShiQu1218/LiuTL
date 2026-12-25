package tw.luitl.noveltranslator.web

import org.junit.Assert.assertEquals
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

    @Test
    fun `translation rendering indexes paragraph nodes only once`() {
        val script = WebScripts.renderTranslations("W10=")

        assertTrue(script.contains("const sourcesById = new Map()"))
        assertTrue(script.contains("const source = sourcesById.get(item.id)"))
        assertFalse(script.contains("Array.from(document.querySelectorAll('[data-nt-paragraph-id]'))"))
    }

    @Test
    fun `paragraph extraction marks source hyperlinks for translation`() {
        val script = WebScripts.extractParagraphs

        assertTrue(script.contains("clone.querySelectorAll('a[href]')"))
        assertTrue(script.contains("'[[NT_LINK_' + index + '_START]]'"))
        assertTrue(script.contains("'[[NT_LINK_' + index + '_END]]'"))
    }

    @Test
    fun `content extraction includes semantic headings tables lists and captions`() {
        val script = WebScripts.extractParagraphs

        assertTrue(script.contains("'h1', 'h2', 'h3', 'h4', 'h5', 'h6'"))
        assertTrue(script.contains("'li', 'dt', 'dd', 'figcaption', 'caption', 'th', 'td'"))
        assertTrue(script.contains("'[role=\"heading\"]'"))
        assertTrue(script.contains("'[role=\"gridcell\"]'"))
        assertTrue(script.contains("const genericContainerSelector = 'div,section'"))
        assertTrue(script.contains("data-nt-contained-source"))
        assertTrue(script.contains("const candidateSet = new Set(nodes)"))
        assertTrue(script.contains("const ancestorsWithCandidates = new Set()"))
        assertTrue(script.contains("ancestorsWithCandidates.has(node)"))
    }

    @Test
    fun `content extraction excludes chrome and css hidden blocks`() {
        val script = WebScripts.extractParagraphs

        assertTrue(script.contains("'[role=\"navigation\"]'"))
        assertTrue(script.contains("'[role=\"toolbar\"]'"))
        assertTrue(script.contains("containingHeader.closest(contentRootSelector)"))
        assertTrue(script.contains("node.getClientRects().length === 0"))
    }

    @Test
    fun `a control injected into a paragraph does not replace or join its text`() {
        val script = WebScripts.extractParagraphs

        assertTrue(
            script.contains(
                "!(node.closest('p,h1,h2,h3,h4,h5,h6,[role=\"heading\"]') && !hasTextOutsideControls(node))",
            ),
        )
        val dropsControls = script.indexOf("clone.querySelectorAll(controlSelector)")
        assertTrue(dropsControls > script.indexOf("'[[NT_LINK_' + index + '_END]]'"))
    }

    @Test
    fun `text beside a nested block is extracted instead of dropped`() {
        val script = WebScripts.extractParagraphs

        assertTrue(script.contains("nodes.push(...looseRuns.map(wrapRun))"))
        // Must run before the nodes are sorted into document order.
        assertTrue(script.indexOf("nodes.push(...looseRuns") < script.indexOf("nodes.sort("))
    }

    @Test
    fun `line clamped boxes show the inserted translation`() {
        assertTrue(WebScripts.renderTranslations("W10=").contains("-webkit-line-clamp: unset"))
        assertTrue(WebScripts.clearTranslations.contains("removeAttribute('data-nt-unclamped')"))
    }

    @Test
    fun `translation rendering recreates links from source attributes`() {
        val script = WebScripts.renderTranslations("W10=")

        assertTrue(script.contains("const completeLink"))
        assertTrue(script.contains("source.querySelectorAll('a[href]')"))
        assertTrue(script.contains("document.createElement('a')"))
        assertTrue(script.contains("link.textContent = text"))
        assertFalse(script.contains("translated.innerHTML"))
    }

    @Test
    fun `structural blocks keep translations inside their source container`() {
        val script = WebScripts.renderTranslations("W10=")

        assertTrue(script.contains("const containedSourceSelector"))
        assertTrue(script.contains("source.classList.add('nt-source-contained')"))
        assertTrue(script.contains("const wrapDirectSourceText = (source, id) =>"))
        assertTrue(script.contains("source.appendChild(translated)"))
        assertTrue(script.contains("!link.closest('.nt-translation')"))
        assertFalse(script.contains("nt-source-content"))
    }

    @Test
    fun `translation rendering copies effective typography from the original text`() {
        val script = WebScripts.renderTranslations("W10=")

        assertTrue(script.contains("const typographySource = (source) =>"))
        assertTrue(script.contains("const captureSourceTypography = (source) =>"))
        assertTrue(script.contains("const applySourceTypography = (target, typography) =>"))
        assertTrue(script.contains("window.getComputedStyle(typographySource(source))"))
        assertTrue(script.contains("'font-size', 'font-weight', 'font-style'"))
        assertTrue(script.contains("'color', 'font-family'"))
        assertTrue(script.contains("const typography = captureSourceTypography(source)"))
        assertTrue(script.contains("target.style.setProperty(property, value)"))
    }

    @Test
    fun `paragraph extraction caps work and batches layout reads after writes`() {
        val script = WebScripts.extractParagraphs

        assertTrue(script.contains("if (prepared.length >= 800) return"))
        assertTrue(script.indexOf("prepared.push") < script.indexOf("for (const item of prepared)"))
        assertTrue(
            script.indexOf("for (const item of prepared)") <
                script.indexOf("getBoundingClientRect()"),
        )
    }

    @Test
    fun `translation rendering captures typography in a read pass before DOM mutations`() {
        val script = WebScripts.renderTranslations("W10=")

        val readPassPush = script.indexOf("entries.push({ item, source, typography, clampedBox })")
        val captureCall = script.indexOf("const typography = captureSourceTypography(source)")
        val writePassLoop = script.indexOf("for (const { item, source, typography, clampedBox } of entries)")
        val firstMutation = script.indexOf("source.classList.add('nt-source-translated')")

        assertTrue(captureCall in 1 until readPassPush)
        assertTrue(readPassPush < writePassLoop)
        assertTrue(writePassLoop < firstMutation)
    }

    @Test
    fun `failed paragraphs get a retry mark that extraction and clearing treat as app output`() {
        val script = WebScripts.markFailedParagraphs("W10=")

        assertTrue(script.contains("atob('W10=')"))
        assertTrue(script.contains("'nt-translation nt-failed-retry'"))
        assertTrue(script.contains(FAILED_SEGMENT_RETRY_URL))
        assertTrue(WebScripts.clearTranslations.contains(".nt-translation[data-nt-for]"))
    }

    @Test
    fun `rendering a translation removes that paragraph's failed mark first`() {
        val script = WebScripts.renderTranslations("W10=")

        assertTrue(script.contains(".nt-failed-retry[data-nt-for]"))
        assertTrue(
            script.indexOf(".nt-failed-retry[data-nt-for]") <
                script.indexOf("source.classList.add('nt-source-translated')"),
        )
    }

    @Test
    fun `failed marks can be cleared without touching translations`() {
        val script = WebScripts.clearFailedMarks

        assertTrue(script.contains(".nt-failed-retry[data-nt-for]"))
        assertFalse(script.contains(".nt-translation[data-nt-for]"))
    }

    @Test
    fun `only a user tap on the retry url requests a retry`() {
        assertEquals(
            MainFrameNavigation.RETRY_FAILED_SEGMENTS,
            mainFrameNavigation(FAILED_SEGMENT_RETRY_URL, "noveltranslator-retry", isForMainFrame = true, hasGesture = true),
        )
        // A page script can navigate to the retry URL without a tap; it is swallowed, not blocked.
        assertEquals(
            MainFrameNavigation.IGNORE,
            mainFrameNavigation(FAILED_SEGMENT_RETRY_URL, "noveltranslator-retry", isForMainFrame = true, hasGesture = false),
        )
    }

    @Test
    fun `main frame navigation loads only http and https`() {
        assertEquals(
            MainFrameNavigation.LOAD,
            mainFrameNavigation("https://novel.example/", "https", isForMainFrame = true, hasGesture = true),
        )
        assertEquals(
            MainFrameNavigation.LOAD,
            mainFrameNavigation("HTTP://novel.example/", "HTTP", isForMainFrame = true, hasGesture = false),
        )
        assertEquals(
            MainFrameNavigation.BLOCK,
            mainFrameNavigation("intent://scan#Intent;end", "intent", isForMainFrame = true, hasGesture = true),
        )
        assertEquals(
            MainFrameNavigation.BLOCK,
            mainFrameNavigation("noveltranslator-retry:other", "noveltranslator-retry", isForMainFrame = true, hasGesture = true),
        )
        assertEquals(
            MainFrameNavigation.BLOCK,
            mainFrameNavigation("relative", null, isForMainFrame = true, hasGesture = true),
        )
    }

    @Test
    fun `subframe navigation is left to the WebView`() {
        assertEquals(
            MainFrameNavigation.LOAD,
            mainFrameNavigation(FAILED_SEGMENT_RETRY_URL, "noveltranslator-retry", isForMainFrame = false, hasGesture = true),
        )
        assertEquals(
            MainFrameNavigation.LOAD,
            mainFrameNavigation("intent://x", "intent", isForMainFrame = false, hasGesture = true),
        )
    }

    @Test
    fun `failed mark adds no text to the paragraph source hash`() {
        val mark = WebScripts.markFailedParagraphs("W10=")

        // The label lives in CSS ::after, which innerText and textContent never include.
        assertFalse(mark.contains("mark.textContent ="))
        assertTrue(mark.contains(".nt-failed-retry::after"))
        // web-tests/test_web_scripts.py checks the extracted text itself in a real browser.
    }
}
