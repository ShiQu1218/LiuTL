package tw.luitl.noveltranslator.web

import tw.luitl.noveltranslator.translation.TranslationDisplayMode

internal object WebScripts {
    /**
     * Static script only: no URL, paragraph text, token, or other untrusted value is interpolated.
     * The result is read by evaluateJavascript; the page receives no Android bridge object.
     */
    val extractParagraphs = """
        (() => {
          const unique = (items) => Array.from(new Set(items));
          const query = (selector) => Array.from(document.querySelectorAll(selector));
          let nodes = unique([
            ...query('article p'),
            ...query('main p'),
            ...query('[class*="chapter-content"] p'),
            ...query('[id*="chapter-content"] p'),
            ...query('[class*="read-content"] p'),
            ...query('[class*="entry-content"] p')
          ]);
          if (nodes.length < 3) nodes = query('p');
          if (nodes.length === 0) {
            nodes = unique([
              ...query('[class*="chapter-content"] > div'),
              ...query('[id*="chapter-content"] > div'),
              ...query('[class*="read-content"] > div')
            ]);
          }

          const validParagraphId = /^nt-p-(?:[0-9a-f]{32}|f(?:0|[1-9]\d{0,9}))$/;
          const allocatedIds = new Set();
          const assignedIdCounts = new Map();
          for (const assigned of query('[data-nt-paragraph-id]')) {
            const assignedId = assigned.getAttribute('data-nt-paragraph-id') || '';
            if (validParagraphId.test(assignedId)) {
              allocatedIds.add(assignedId);
              assignedIdCounts.set(assignedId, (assignedIdCounts.get(assignedId) || 0) + 1);
            }
          }
          let fallbackCounter = 0;
          const allocateParagraphId = () => {
            for (let attempt = 0; attempt < 8; attempt += 1) {
              try {
                const bytes = new Uint8Array(16);
                window.crypto.getRandomValues(bytes);
                const suffix = Array.from(bytes, byte =>
                  byte.toString(16).padStart(2, '0')
                ).join('');
                const candidate = `nt-p-${'$'}{suffix}`;
                if (!allocatedIds.has(candidate)) {
                  allocatedIds.add(candidate);
                  return candidate;
                }
              } catch (_) {
                break;
              }
            }
            let candidate;
            do {
              candidate = `nt-p-f${'$'}{fallbackCounter++}`;
            } while (allocatedIds.has(candidate));
            allocatedIds.add(candidate);
            return candidate;
          };

          const blocked = 'nav,header,footer,aside,form,[hidden],[aria-hidden="true"]';
          const paragraphs = [];
          const seenIds = new Set();
          for (const node of nodes) {
            if (paragraphs.length >= 800 || node.closest(blocked)) continue;
            if (node.classList.contains('nt-translation') || node.closest('.nt-translation')) continue;
            const text = (node.innerText || node.textContent || '')
              .replace(/\u00a0/g, ' ')
              .replace(/[ \t]+/g, ' ')
              .replace(/\n{3,}/g, '\n\n')
              .trim();
            if (text.length < 2 || text.length > 12000) continue;
            let id = node.getAttribute('data-nt-paragraph-id');
            if (!id || !validParagraphId.test(id) || seenIds.has(id) ||
                assignedIdCounts.get(id) !== 1) {
              id = allocateParagraphId();
              node.setAttribute('data-nt-paragraph-id', id);
            }
            seenIds.add(id);
            const renderedNode =
              document.documentElement.dataset.ntDisplayMode === 'translation' &&
              node.classList.contains('nt-source-translated') &&
              node.nextElementSibling?.classList.contains('nt-translation')
                ? node.nextElementSibling
                : node;
            const rect = renderedNode.getBoundingClientRect();
            paragraphs.push({
              id,
              text,
              index: paragraphs.length,
              visible: rect.bottom > 0 && rect.top < window.innerHeight
            });
          }

          return JSON.stringify({
            url: location.href,
            title: document.title || '',
            paragraphs
          });
        })();
    """.trimIndent()

    /** Payload must be a base64-encoded UTF-8 JSON array, never raw page/server text. */
    fun renderTranslations(base64Payload: String): String = """
        (() => {
          const bytes = Uint8Array.from(atob('$base64Payload'), c => c.charCodeAt(0));
          const items = JSON.parse(new TextDecoder('utf-8').decode(bytes));
          let style = document.getElementById('nt-translation-style');
          if (!style) {
            style = document.createElement('style');
            style.id = 'nt-translation-style';
            style.textContent = `$translationStyles`;
            (document.head || document.documentElement).appendChild(style);
          }
          if (!document.documentElement.dataset.ntDisplayMode) {
            document.documentElement.dataset.ntDisplayMode = 'bilingual';
          }

          let applied = 0;
          for (const item of items) {
            const source = document.querySelector(
              `[data-nt-paragraph-id="${'$'}{CSS.escape(item.id)}"]`
            );
            if (!source) continue;
            source.classList.add('nt-source-translated');
            let translated = source.nextElementSibling;
            if (!translated || !translated.classList.contains('nt-translation')) {
              translated = document.createElement('div');
              translated.className = 'nt-translation';
              translated.setAttribute('data-nt-for', item.id);
              source.insertAdjacentElement('afterend', translated);
            }
            translated.textContent = item.text;
            applied += 1;
          }
          return applied;
        })();
    """.trimIndent()

    fun applyDisplayMode(mode: TranslationDisplayMode): String {
        val value = when (mode) {
            TranslationDisplayMode.ORIGINAL -> "original"
            TranslationDisplayMode.BILINGUAL -> "bilingual"
            TranslationDisplayMode.TRANSLATION -> "translation"
        }
        return """
            (() => {
              let style = document.getElementById('nt-translation-style');
              if (!style) {
                style = document.createElement('style');
                style.id = 'nt-translation-style';
                style.textContent = `$translationStyles`;
                (document.head || document.documentElement).appendChild(style);
              }
              document.documentElement.dataset.ntDisplayMode = '$value';
              return document.documentElement.dataset.ntDisplayMode;
            })();
        """.trimIndent()
    }

    val clearTranslations = """
        (() => {
          document.querySelectorAll('.nt-translation[data-nt-for]').forEach((node) => {
            node.remove();
          });
          document.querySelectorAll('[data-nt-paragraph-id].nt-source-translated').forEach((node) => {
            node.classList.remove('nt-source-translated');
          });
          return true;
        })();
    """.trimIndent()

    private val translationStyles = """
        .nt-translation {
          box-sizing: border-box;
          margin: .45em 0 1em;
          padding: .7em .85em;
          border-left: 3px solid #b6672f;
          border-radius: 0 .45em .45em 0;
          background: rgba(182, 103, 47, .09);
          color: inherit;
          font: inherit;
          line-height: 1.75;
          white-space: pre-wrap;
        }
        .nt-translation::before {
          content: '譯';
          display: inline-block;
          margin-right: .6em;
          color: #b6672f;
          font-size: .72em;
          font-weight: 700;
          letter-spacing: .08em;
          vertical-align: .12em;
        }
        html[data-nt-display-mode="original"] .nt-translation {
          display: none !important;
        }
        html[data-nt-display-mode="translation"] [data-nt-paragraph-id].nt-source-translated {
          display: none !important;
        }
        html[data-nt-display-mode="translation"] .nt-translation {
          display: block !important;
        }
    """.trimIndent()
}
