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
          const normalizeText = (value) => (value || '')
            .replace(/\u00a0/g, ' ')
            .replace(/[ \t]+/g, ' ')
            .replace(/\n{3,}/g, '\n\n')
            .trim();
          const textForTranslation = (node) => {
            if (!node.querySelector('a[href]')) {
              return normalizeText(node.innerText || node.textContent || '');
            }
            const clone = node.cloneNode(true);
            clone.querySelectorAll('a[href]').forEach((link, index) => {
              link.before(document.createTextNode('[[NT_LINK_' + index + '_START]]'));
              link.after(document.createTextNode('[[NT_LINK_' + index + '_END]]'));
            });
            return normalizeText(clone.innerText || clone.textContent || '');
          };
          const prepared = [];
          const seenIds = new Set();
          for (const node of nodes) {
            if (prepared.length >= 800) break;
            if (node.closest(blocked)) continue;
            if (node.classList.contains('nt-translation') || node.closest('.nt-translation')) continue;
            const text = textForTranslation(node);
            if (text.length < 2 || text.length > 12000) continue;
            let id = node.getAttribute('data-nt-paragraph-id');
            if (!id || !validParagraphId.test(id) || seenIds.has(id) ||
                assignedIdCounts.get(id) !== 1) {
              id = allocateParagraphId();
              node.setAttribute('data-nt-paragraph-id', id);
            }
            seenIds.add(id);
            prepared.push({ node, id, text, index: prepared.length });
          }

          // Finish all DOM writes before reading layout. Interleaving setAttribute with
          // getBoundingClientRect forces Chromium to repeatedly flush style and layout.
          const paragraphs = [];
          for (const item of prepared) {
            const node = item.node;
            const renderedNode =
              document.documentElement.dataset.ntDisplayMode === 'translation' &&
              node.classList.contains('nt-source-translated') &&
              node.nextElementSibling?.classList.contains('nt-translation')
                ? node.nextElementSibling
                : node;
            const rect = renderedNode.getBoundingClientRect();
            paragraphs.push({
              id: item.id,
              text: item.text,
              index: item.index,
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

    /**
     * Brings a website's own cookie-consent action into the visible WebView viewport.
     * It is static, makes no network request, and does not accept or reject anything on behalf
     * of the user.  It is used only for the known mobile consent dialog whose buttons otherwise
     * render below the browser chrome.
     */
    val revealCookieConsent = """
        (() => {
          const normalize = (value) => (value || '')
            .replace(/\s+/g, ' ')
            .trim()
            .toLowerCase();
          const controls = Array.from(document.querySelectorAll(
            'button, [role="button"], input[type="button"], input[type="submit"]'
          ));
          const isAcceptControl = (node) => {
            const label = normalize(
              node.innerText || node.textContent || node.value || node.getAttribute('aria-label')
            );
            return /^(accept|allow)( all)? cookies$/.test(label) ||
              /^(接受|允許)(全部|所有)?\s*(cookie|cookies)/.test(label);
          };
          const isRejectControl = (node) => /^(reject|decline)( optional)? cookies$/.test(
            normalize(node.innerText || node.textContent || node.value || node.getAttribute('aria-label'))
          );
          const control = controls.find(isAcceptControl);
          if (!control) return false;
          const reveal = (node, bottom) => {
            const style = node.style;
            style.setProperty('position', 'fixed', 'important');
            style.setProperty('left', '18px', 'important');
            style.setProperty('right', '18px', 'important');
            style.setProperty('bottom', bottom + 'px', 'important');
            style.setProperty('width', 'calc(100vw - 36px)', 'important');
            style.setProperty('min-height', '44px', 'important');
            style.setProperty('z-index', '2147483647', 'important');
            style.setProperty('visibility', 'visible', 'important');
            style.setProperty('opacity', '1', 'important');
          };
          reveal(control, 14);
          const reject = controls.find(isRejectControl);
          if (reject) reveal(reject, 66);
          return true;
        })();
    """.trimIndent()

    /** Payload must be a base64-encoded UTF-8 JSON array, never raw page/server text. */
    fun renderTranslations(base64Payload: String): String = """
        (() => {
          try {
            const bytes = Uint8Array.from(atob('$base64Payload'), c => c.charCodeAt(0));
            const decoded = typeof TextDecoder === 'function'
              ? new TextDecoder('utf-8').decode(bytes)
              : decodeURIComponent(Array.from(bytes, byte =>
                  `%${'$'}{byte.toString(16).padStart(2, '0')}`
                ).join(''));
            const items = JSON.parse(decoded);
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

            const completeLink = /\[\[NT_LINK_(\d+)_START\]\]([\s\S]*?)\[\[NT_LINK_\1_END\]\]/g;
            const stripLinkMarkers = (text) => text.replace(
              /\[\[NT_LINK_\d+_(?:START|END)\]\]/g,
              ''
            );
            const appendText = (target, text) => {
              const visibleText = stripLinkMarkers(text);
              if (visibleText) target.appendChild(document.createTextNode(visibleText));
            };
            const createSourceLink = (sourceLink, text) => {
              const link = document.createElement('a');
              for (const attribute of ['href', 'target', 'rel', 'title', 'class']) {
                const value = sourceLink.getAttribute(attribute);
                if (value !== null) link.setAttribute(attribute, value);
              }
              link.textContent = text;
              return link;
            };
            const renderTranslatedText = (target, text, source) => {
              const sourceLinks = Array.from(source.querySelectorAll('a[href]'));
              if (sourceLinks.length === 0) {
                target.textContent = text;
                return;
              }
              target.textContent = '';
              completeLink.lastIndex = 0;
              let offset = 0;
              let match;
              const renderedLinks = new Set();
              while ((match = completeLink.exec(text)) !== null) {
                appendText(target, text.slice(offset, match.index));
                const index = Number(match[1]);
                const sourceLink = sourceLinks[index];
                const linkText = stripLinkMarkers(match[2]);
                if (sourceLink && !renderedLinks.has(index)) {
                  target.appendChild(createSourceLink(sourceLink, linkText));
                  renderedLinks.add(index);
                } else {
                  appendText(target, linkText);
                }
                offset = completeLink.lastIndex;
              }
              appendText(target, text.slice(offset));
            };

            let applied = 0;
            const sourcesById = new Map();
            document.querySelectorAll('[data-nt-paragraph-id]').forEach(source => {
              const id = source.getAttribute('data-nt-paragraph-id');
              if (id && !sourcesById.has(id)) sourcesById.set(id, source);
            });
            for (const item of items) {
              // IDs are allocated by extractParagraphs. A single map avoids rescanning the DOM
              // for every cached paragraph and does not depend on CSS.escape support.
              const source = sourcesById.get(item.id);
              if (!source) continue;
              source.classList.add('nt-source-translated');
              let translated = source.nextElementSibling;
              if (!translated || !translated.classList.contains('nt-translation')) {
                translated = document.createElement('div');
                translated.className = 'nt-translation';
                translated.setAttribute('data-nt-for', item.id);
                source.insertAdjacentElement('afterend', translated);
              }
              renderTranslatedText(translated, item.text, source);
              applied += 1;
            }
            return applied;
          } catch (_) {
            return -1;
          }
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
          margin: .45em 0 1em;
          color: inherit;
          font: inherit;
          line-height: 1.75;
          white-space: pre-wrap;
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
