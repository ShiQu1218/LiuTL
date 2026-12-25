"""Runs the scripts from WebScripts.kt in headless Chromium.

Usage: python android-app/web-tests/test_web_scripts.py
Needs: pip install playwright, then `playwright install chromium` (or an installed Chrome).
"""

from __future__ import annotations

import base64
import json
from pathlib import Path

from playwright.sync_api import Error, Page, sync_playwright

SOURCE = (
    Path(__file__).parents[1]
    / "app/src/main/java/tw/luitl/noveltranslator/web/WebScripts.kt"
).read_text(encoding="utf-8")


def script(declaration: str) -> str:
    """Return a Kotlin raw string with its only escape, ``${'$'}``, resolved."""

    body = SOURCE.split(declaration, 1)[1].split('"""', 2)[1]
    return body.replace("${'$'}", "$")


EXTRACT = script("val extractParagraphs")
STYLES = script("private val translationStyles")
RENDER = script("fun renderTranslations").replace("$translationStyles", STYLES)
MARK_FAILED = script("fun markFailedParagraphs").replace("$translationStyles", STYLES)


def extract(page: Page) -> list[dict]:
    return json.loads(page.evaluate(EXTRACT))["paragraphs"]


def mark_failed(page: Page, paragraphs: list[dict]) -> int:
    payload = base64.b64encode(json.dumps([p["id"] for p in paragraphs]).encode()).decode()
    return page.evaluate(MARK_FAILED.replace("$base64Payload", payload))


def render(page: Page, paragraphs: list[dict]) -> int:
    items = [{"id": p["id"], "text": "譯文" + p["text"]} for p in paragraphs]
    payload = base64.b64encode(json.dumps(items).encode()).decode()
    return page.evaluate(RENDER.replace("$base64Payload", payload))


def texts(paragraphs: list[dict]) -> list[str]:
    return [p["text"] for p in paragraphs]


def test_text_is_the_same_before_and_after_rendering(page: Page) -> None:
    page.set_content(
        """<article>
        <p>Plain paragraph.</p>
        <p>Before <a href="/x">the link</a> here.<br>After
           a wrapped break.</p>
        <div>First line<br>Second line</div>
        <ul><li>Wrapped
            list <b>source</b> text</li>
            <li>See <a href="/y">this</a><br>now</li></ul>
        <div><span style="display:block">Block one</span><span style="display:block">Block two</span></div>
        </article>"""
    )
    first = extract(page)
    assert texts(first) == [
        "Plain paragraph.",
        "Before [[NT_LINK_0_START]]the link[[NT_LINK_0_END]] here.\nAfter a wrapped break.",
        "First line\nSecond line",
        "Wrapped list source text",
        "See [[NT_LINK_0_START]]this[[NT_LINK_0_END]]\nnow",
        "Block one\nBlock two",
    ]
    assert render(page, first) == len(first)
    assert [(p["id"], p["text"]) for p in extract(page)] == [
        (p["id"], p["text"]) for p in first
    ]


def test_failed_mark_does_not_change_the_text(page: Page) -> None:
    page.set_content(
        """<article><p>Plain<br>text</p><div>First<br>second</div>
        <ul><li>See <a href="/y">this</a><br>now</li></ul></article>"""
    )
    first = extract(page)
    assert mark_failed(page, first) == len(first) == 3
    assert [(p["id"], p["text"]) for p in extract(page)] == [
        (p["id"], p["text"]) for p in first
    ]


def test_changed_source_text_is_noticed_after_rendering(page: Page) -> None:
    page.set_content("<article><div id=d>Old<br>text</div></article>")
    render(page, extract(page))
    page.evaluate("document.querySelector('#d .nt-source-text').textContent = 'New'")
    assert texts(extract(page)) == ["New\ntext"]


def test_comment_button_does_not_replace_the_paragraph(page: Page) -> None:
    page.set_content("<article><p id=p>She replied.</p><h3><button>Chapter list</button></h3></article>")
    # Wattpad adds the widget by script; the HTML parser would move a <div> out of the <p>.
    page.evaluate(
        """() => {
          const widget = document.createElement('div');
          widget.innerHTML = '<button><span>5</span></button>';
          document.querySelector('#p').append(widget);
        }"""
    )
    first = extract(page)
    assert texts(first) == ["She replied.", "Chapter list"]
    assert render(page, first) == len(first)
    page.evaluate("document.querySelector('#p button span').textContent = '6'")
    assert [(p["id"], p["text"]) for p in extract(page)] == [
        (p["id"], p["text"]) for p in first
    ]


def test_text_beside_a_nested_block_is_extracted_and_not_clamped(page: Page) -> None:
    page.set_content(
        """<nav>Menu <div>Item</div></nav>
        <main><div id=box style="display:-webkit-box;-webkit-box-orient:vertical;overflow:hidden;
          -webkit-line-clamp:2;white-space:pre-wrap;width:200px">Story <i>description</i> text.

Second part of it.<div>All Rights Reserved</div></div></main>"""
    )
    first = extract(page)
    assert texts(first) == [
        "Story description text.\n\nSecond part of it.",
        "All Rights Reserved",
    ]
    assert render(page, first) == len(first)
    assert page.evaluate(
        "() => { const b = document.querySelector('#box'); return b.offsetHeight >= b.scrollHeight }"
    )
    assert [(p["id"], p["text"]) for p in extract(page)] == [
        (p["id"], p["text"]) for p in first
    ]


def test_whole_chapter_in_one_element_is_split(page: Page) -> None:
    paragraphs = [f"Paragraph {i} " + "word " * 60 + "end." for i in range(50)]
    for separator in ("<br><br>", "<br>\n<br>", "<br>"):
        for wrapper in ("{}", "<span>{}</span>"):
            body = separator.join(paragraphs)
            page.set_content(f"<article><div>{wrapper.format(body)}</div></article>")
            before = page.evaluate("document.querySelector('div').innerText")
            first = extract(page)
            assert texts(first) == paragraphs, (separator, wrapper)
            assert page.evaluate("document.querySelector('div').innerText") == before
            assert render(page, first) == len(first)
            assert texts(extract(page)) == paragraphs, (separator, wrapper)


def main() -> None:
    tests = [value for name, value in globals().items() if name.startswith("test_")]
    with sync_playwright() as playwright:
        try:
            browser = playwright.chromium.launch()
        except Error:
            browser = playwright.chromium.launch(channel="chrome")
        for test in tests:
            page = browser.new_page()
            test(page)
            page.close()
            print("ok", test.__name__)
        browser.close()


if __name__ == "__main__":
    main()
