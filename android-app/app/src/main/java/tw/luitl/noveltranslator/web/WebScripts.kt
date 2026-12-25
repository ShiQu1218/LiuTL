package tw.luitl.noveltranslator.web

import tw.luitl.noveltranslator.translation.TranslationDisplayMode

/** Link target of the in-page failed-paragraph mark; [SecureNovelWebView] intercepts it. */
internal const val FAILED_SEGMENT_RETRY_URL = "noveltranslator-retry:failed"

internal enum class MainFrameNavigation { LOAD, RETRY_FAILED_SEGMENTS, IGNORE, BLOCK }

/**
 * What the browser does with a navigation request. Page script can also open the retry URL, so
 * only a user gesture retries; a scripted one is swallowed.
 */
internal fun mainFrameNavigation(
    url: String,
    scheme: String?,
    isForMainFrame: Boolean,
    hasGesture: Boolean,
): MainFrameNavigation = when {
    !isForMainFrame -> MainFrameNavigation.LOAD
    url == FAILED_SEGMENT_RETRY_URL ->
        if (hasGesture) MainFrameNavigation.RETRY_FAILED_SEGMENTS else MainFrameNavigation.IGNORE
    scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true) ->
        MainFrameNavigation.LOAD
    else -> MainFrameNavigation.BLOCK
}

internal object WebScripts {
    /**
     * Static script only: no URL, paragraph text, token, or other untrusted value is interpolated.
     * The result is read by evaluateJavascript; the page receives no Android bridge object.
     */
    val extractParagraphs = """
        (() => {
          const unique = (items) => Array.from(new Set(items));
          const query = (selector) => Array.from(document.querySelectorAll(selector));
          const blockSelector = [
            'p', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'blockquote',
            'li', 'dt', 'dd', 'figcaption', 'caption', 'th', 'td',
            '[role="heading"]', '[role="cell"]', '[role="gridcell"]',
            '[role="columnheader"]', '[role="rowheader"]'
          ].join(',');
          const contentRootSelector = [
            'article', 'main', '[role="main"]',
            '[class*="chapter-content"]', '[id*="chapter-content"]',
            '[class*="read-content"]', '[class*="entry-content"]',
            '[class*="article-content"]', '[class*="post-content"]'
          ].join(',');
          const controlSelector = 'button,[role="button"]';
          const hasTextOutsideControls = (node) => {
            const walker = document.createTreeWalker(node, NodeFilter.SHOW_TEXT);
            while (walker.nextNode()) {
              const text = walker.currentNode;
              if ((text.nodeValue || '').trim() && !text.parentElement.closest(controlSelector)) return true;
            }
            return false;
          };
          const roots = query(contentRootSelector);
          const genericContainerSelector = 'div,section';
          const genericSearchRoots = roots.length > 0
            ? roots
            : (document.body ? [document.body] : []);
          const genericLeafNodes = unique(genericSearchRoots.flatMap(root => [
            ...(root.matches(genericContainerSelector) ? [root] : []),
            ...Array.from(root.querySelectorAll(genericContainerSelector))
          ])).filter(node =>
            !node.closest('.nt-translation,.nt-source-content') &&
            !node.querySelector(
              blockSelector + ',div,section,article,main,table,ul,ol,dl,figure'
            ) &&
            (node.textContent || '').trim().length > 0 &&
            // A widget injected into a paragraph (Wattpad's comment button) is not the
            // innermost text block; taking it as one would drop the paragraph itself.
            !(node.closest('p,h1,h2,h3,h4,h5,h6,[role="heading"]') && !hasTextOutsideControls(node))
          );
          const genericLeafSet = new Set(genericLeafNodes);
          let nodes = unique(roots.flatMap(root => [
            ...(root.matches(blockSelector) ? [root] : []),
            ...Array.from(root.querySelectorAll(blockSelector))
          ]));
          if (nodes.length < 3) nodes = query(blockSelector);
          nodes = unique([
            ...nodes,
            ...genericLeafNodes,
            ...query('[data-nt-paragraph-id]')
          ]);

          // Prefer the innermost text block. A cell, list item, or generic layout
          // container with nested candidates must not be translated again as one block.
          const candidateSet = new Set(nodes);
          const ancestorsWithCandidates = new Set();
          for (const node of nodes) {
            let ancestor = node.parentElement;
            while (ancestor && !ancestorsWithCandidates.has(ancestor)) {
              ancestorsWithCandidates.add(ancestor);
              ancestor = ancestor.parentElement;
            }
          }
          nodes = nodes.filter(node => !ancestorsWithCandidates.has(node));

          const blocked = [
            'nav', 'footer', 'aside', 'form', 'dialog', 'menu', 'template',
            '[hidden]', '[aria-hidden="true"]',
            '[role="navigation"]', '[role="banner"]', '[role="contentinfo"]',
            '[role="complementary"]', '[role="dialog"]', '[role="menu"]',
            '[role="menubar"]', '[role="tablist"]', '[role="toolbar"]'
          ].join(',');
          const isExcluded = (node) => {
            if (node.closest(blocked)) return true;
            const containingHeader = node.closest('header');
            if (containingHeader && !containingHeader.closest(contentRootSelector)) return true;
            return node.closest('button,[role="button"],[contenteditable="true"],.nt-translation') !== null;
          };
          // Text placed directly beside a nested block (a story description followed by a
          // copyright <div>) belongs to no innermost block. Wrap each such run on its own.
          const runBreakSelector = blockSelector + ',' + controlSelector +
            ',div,section,article,main,table,ul,ol,dl,figure,script,style,template,.nt-translation';
          const looseRuns = [];
          for (const parent of ancestorsWithCandidates) {
            if (roots.length > 0 && !parent.closest(contentRootSelector)) continue;
            if (isExcluded(parent)) continue;
            let run = [];
            const endRun = () => {
              if (run.some(child => child.nodeType === Node.TEXT_NODE && /\p{L}/u.test(child.nodeValue))) {
                looseRuns.push(run);
              }
              run = [];
            };
            for (const child of parent.childNodes) {
              if (child.nodeType === Node.TEXT_NODE) {
                run.push(child);
              } else if (child.nodeType === Node.ELEMENT_NODE) {
                if (candidateSet.has(child) || ancestorsWithCandidates.has(child) ||
                    child.matches(runBreakSelector)) {
                  endRun();
                } else {
                  run.push(child);
                }
              }
            }
            endRun();
          }
          const wrapRun = (run) => {
            const part = document.createElement('span');
            run[0].before(part);
            part.append(...run);
            return part;
          };
          nodes.push(...looseRuns.map(wrapRun));
          nodes.sort((left, right) => {
            if (left === right) return 0;
            return left.compareDocumentPosition(right) & Node.DOCUMENT_POSITION_PRECEDING
              ? 1
              : -1;
          });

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

          const normalizeText = (value) => (value || '')
            .replace(/\u00a0/g, ' ')
            .replace(/[ \t]+/g, ' ')
            .replace(/\n{3,}/g, '\n\n')
            .trim();
          // innerText needs a rendered node, and a translated node also contains our own text.
          // Rebuild the text of a detached copy with the same line breaks innerText gives.
          const textOfDetachedCopy = (clone, node) => {
            const keepsLineBreaks = getComputedStyle(node).whiteSpace.startsWith('pre');
            const walker = document.createTreeWalker(clone, NodeFilter.SHOW_TEXT);
            while (!keepsLineBreaks && walker.nextNode()) {
              walker.currentNode.nodeValue = walker.currentNode.nodeValue.replace(/[ \t\r\n\f]+/g, ' ');
            }
            clone.querySelectorAll('script,style,template').forEach(hidden => hidden.remove());
            clone.querySelectorAll('br').forEach(br => br.replaceWith('\n'));
            const text = clone.textContent || '';
            return keepsLineBreaks ? text : text.replace(/ *\n */g, '\n');
          };
          // Text read before our translation was inserted. Reading it again must give the same
          // text, because its hash identifies the paragraph in every cache.
          const knownTexts = window.__ntKnownTexts || (window.__ntKnownTexts = new WeakMap());
          const textForTranslation = (node) => {
            // A failed mark has no text of its own, so it must not force the clone path.
            const isTranslated = node.querySelector('.nt-translation:not(.nt-failed-retry)') !== null;
            // Control labels such as a comment count change over time and are not story text.
            const dropsControls = node.querySelector(controlSelector) !== null &&
              hasTextOutsideControls(node);
            if (!isTranslated && !dropsControls && !node.querySelector('a[href]:not(.nt-failed-retry)')) {
              const text = normalizeText(node.innerText || node.textContent || '');
              knownTexts.set(node, { raw: node.textContent, text });
              return text;
            }
            const clone = node.cloneNode(true);
            clone.querySelectorAll('.nt-translation').forEach(translated => translated.remove());
            const known = knownTexts.get(node);
            if (isTranslated && known && known.raw === clone.textContent) return known.text;
            clone.querySelectorAll('a[href]').forEach((link, index) => {
              link.before(document.createTextNode('[[NT_LINK_' + index + '_START]]'));
              link.after(document.createTextNode('[[NT_LINK_' + index + '_END]]'));
            });
            // After the links are numbered: the renderer counts links inside controls too.
            if (dropsControls) {
              clone.querySelectorAll(controlSelector).forEach(control => control.remove());
            }
            return normalizeText(textOfDetachedCopy(clone, node));
          };
          const maxParagraphChars = 12000;
          // Some sites put a whole chapter in one element and separate paragraphs with <br><br>.
          // Wrap each run between those breaks so it can be translated on its own.
          // shortcut: a run with no <br> at all stays too long and is skipped; split sentences if seen.
          const splitAtLineBreaks = (node) => {
            let container = node;
            while (container.children.length === 1 && container.firstElementChild.tagName !== 'BR' &&
                Array.from(container.childNodes).every(child =>
                  child === container.firstElementChild || !(child.nodeValue || '').trim())) {
              container = container.firstElementChild;
            }
            const runsBetween = (minimumBreaks) => {
              const runs = [[]];
              let separator = [];
              let breaks = 0;
              for (const child of Array.from(container.childNodes)) {
                const isBreak = child.nodeName === 'BR';
                if (isBreak || (child.nodeType !== Node.ELEMENT_NODE && !(child.nodeValue || '').trim())) {
                  separator.push(child);
                  if (isBreak) breaks += 1;
                  continue;
                }
                const run = runs[runs.length - 1];
                if (breaks >= minimumBreaks && run.length > 0) {
                  runs.push([child]);
                } else {
                  run.push(...(run.length > 0 ? separator : []), child);
                }
                separator = [];
                breaks = 0;
              }
              return runs;
            };
            let runs = runsBetween(2);
            if (runs.length < 2) runs = runsBetween(1);
            if (runs.length < 2) return [];
            return runs.map(wrapRun);
          };
          const prepared = [];
          const seenIds = new Set();
          const prepare = (node) => {
            if (prepared.length >= 800) return;
            const text = textForTranslation(node);
            if (text.length === 0) return;
            if (text.length > maxParagraphChars) {
              splitAtLineBreaks(node).forEach(prepare);
              return;
            }
            let id = node.getAttribute('data-nt-paragraph-id');
            if (!id || !validParagraphId.test(id) || seenIds.has(id) ||
                assignedIdCounts.get(id) !== 1) {
              id = allocateParagraphId();
              node.setAttribute('data-nt-paragraph-id', id);
            }
            if (genericLeafSet.has(node)) {
              node.setAttribute('data-nt-contained-source', 'true');
            }
            seenIds.add(id);
            prepared.push({ node, id, text });
          };
          for (const node of nodes) {
            if (!isExcluded(node)) prepare(node);
          }

          // Finish all DOM writes before reading layout. Interleaving setAttribute with
          // getBoundingClientRect forces Chromium to repeatedly flush style and layout.
          const paragraphs = [];
          for (const item of prepared) {
            const node = item.node;
            if (node.getClientRects().length === 0) continue;
            const containedTranslation = Array.from(node.children).find(child =>
              child.classList.contains('nt-translation') &&
              child.getAttribute('data-nt-for') === item.id
            );
            const possibleSibling = node.nextElementSibling;
            const siblingTranslation = possibleSibling?.classList.contains('nt-translation') &&
              possibleSibling.getAttribute('data-nt-for') === item.id
              ? possibleSibling
              : null;
            const renderedNode = document.documentElement.dataset.ntDisplayMode === 'translation' &&
              node.classList.contains('nt-source-translated')
                ? (containedTranslation || siblingTranslation || node)
                : node;
            const rect = renderedNode.getBoundingClientRect();
            paragraphs.push({
              id: item.id,
              text: item.text,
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
              const sourceLinks = Array.from(source.querySelectorAll('a[href]'))
                .filter(link => !link.closest('.nt-translation'));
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
            const typographyProperties = [
              'color', 'font-family', 'font-size', 'font-weight', 'font-style',
              'font-variant', 'font-stretch', 'font-kerning', 'font-feature-settings',
              'font-variation-settings', 'line-height', 'letter-spacing', 'word-spacing',
              'text-transform', 'text-decoration-line', 'text-decoration-style',
              'text-decoration-color', 'text-decoration-thickness', 'text-align', 'direction'
            ];
            const typographySource = (source) => {
              let current = source;
              // A page commonly applies typography to a single span/strong wrapper instead
              // of its paragraph, heading, or cell. Follow that sole text carrier so the
              // translated block uses the same effective typography.
              while (true) {
                const hasDirectText = Array.from(current.childNodes).some(child =>
                  child.nodeType === Node.TEXT_NODE && (child.nodeValue || '').trim().length > 0
                );
                const contentChildren = Array.from(current.children).filter(child =>
                  !child.classList.contains('nt-translation') &&
                  !child.matches('br,script,style,template')
                );
                if (hasDirectText || contentChildren.length !== 1) return current;
                current = contentChildren[0];
              }
            };
            const captureSourceTypography = (source) => {
              const sourceStyle = window.getComputedStyle(typographySource(source));
              return typographyProperties.map(property => [
                property,
                sourceStyle.getPropertyValue(property)
              ]);
            };
            const applySourceTypography = (target, typography) => {
              for (const [property, value] of typography) {
                target.style.setProperty(property, value);
              }
            };
            const wrapDirectSourceText = (source, id) => {
              for (const child of Array.from(source.childNodes)) {
                if (child.nodeType !== Node.TEXT_NODE || !(child.nodeValue || '').trim()) continue;
                const wrapper = document.createElement('span');
                wrapper.className = 'nt-source-text';
                wrapper.setAttribute('data-nt-for', id);
                child.before(wrapper);
                wrapper.appendChild(child);
              }
            };

            let applied = 0;
            const containedSourceSelector = [
              'li', 'dt', 'dd', 'figcaption', 'caption', 'th', 'td',
              '[role="cell"]', '[role="gridcell"]',
              '[role="columnheader"]', '[role="rowheader"]'
            ].join(',');
            const sourcesById = new Map();
            document.querySelectorAll('[data-nt-paragraph-id]').forEach(source => {
              const id = source.getAttribute('data-nt-paragraph-id');
              if (id && !sourcesById.has(id)) sourcesById.set(id, source);
            });
            // Pass 1 (Read): capture computed typography for every target before mutating
            // the DOM so Chromium does not flush style and layout on every iteration.
            const entries = [];
            for (const item of items) {
              // IDs are allocated by extractParagraphs. A single map avoids rescanning the DOM
              // for every cached paragraph and does not depend on CSS.escape support.
              const source = sourcesById.get(item.id);
              if (!source) continue;
              const typography = captureSourceTypography(source);
              const clampedBox = [source, source.parentElement].find(box =>
                box && !['', 'none'].includes(getComputedStyle(box).webkitLineClamp)
              );
              entries.push({ item, source, typography, clampedBox });
            }
            // Pass 2 (Write): apply DOM classes, insert translation elements, styles, and text.
            // A failed mark also carries .nt-translation, so drop it before the lookups below.
            const renderedIds = new Set(entries.map(entry => entry.item.id));
            document.querySelectorAll('.nt-failed-retry[data-nt-for]').forEach(mark => {
              if (renderedIds.has(mark.getAttribute('data-nt-for'))) mark.remove();
            });
            for (const { item, source, typography, clampedBox } of entries) {
              source.classList.add('nt-source-translated');
              // "Read more" boxes cut off after a few lines, which would hide the translation.
              if (clampedBox) clampedBox.setAttribute('data-nt-unclamped', 'true');
              let translated;
              if (source.matches(containedSourceSelector) ||
                  source.getAttribute('data-nt-contained-source') === 'true') {
                source.classList.add('nt-source-contained');
                translated = Array.from(source.children).find(child =>
                  child.classList.contains('nt-translation') &&
                  child.getAttribute('data-nt-for') === item.id
                );
                if (!translated) {
                  // Keep source elements as direct children: wrapping all of them changes
                  // selectors such as `td > span` and alters the page's original typography.
                  wrapDirectSourceText(source, item.id);
                  translated = document.createElement('div');
                  translated.className = 'nt-translation';
                  translated.setAttribute('data-nt-for', item.id);
                  source.appendChild(translated);
                }
              } else {
                translated = source.nextElementSibling;
                if (!translated || !translated.classList.contains('nt-translation') ||
                    translated.getAttribute('data-nt-for') !== item.id) {
                  translated = document.createElement('div');
                  translated.className = 'nt-translation';
                  translated.setAttribute('data-nt-for', item.id);
                  source.insertAdjacentElement('afterend', translated);
                }
              }
              applySourceTypography(translated, typography);
              renderTranslatedText(translated, item.text, source);
              applied += 1;
            }
            return applied;
          } catch (_) {
            return -1;
          }
        })();
    """.trimIndent()

    /**
     * Payload must be a base64-encoded JSON array of paragraph IDs. The mark carries
     * .nt-translation so extraction, hashing and clearTranslations ignore or remove it.
     */
    fun markFailedParagraphs(base64Payload: String): String = """
        (() => {
          try {
            const ids = JSON.parse(atob('$base64Payload'));
            let style = document.getElementById('nt-translation-style');
            if (!style) {
              style = document.createElement('style');
              style.id = 'nt-translation-style';
              style.textContent = `$translationStyles`;
              (document.head || document.documentElement).appendChild(style);
            }
            const containedSourceSelector = [
              'li', 'dt', 'dd', 'figcaption', 'caption', 'th', 'td',
              '[role="cell"]', '[role="gridcell"]',
              '[role="columnheader"]', '[role="rowheader"]'
            ].join(',');
            const sourcesById = new Map();
            document.querySelectorAll('[data-nt-paragraph-id]').forEach(source => {
              const id = source.getAttribute('data-nt-paragraph-id');
              if (id && !sourcesById.has(id)) sourcesById.set(id, source);
            });
            const marked = new Set();
            document.querySelectorAll('.nt-failed-retry[data-nt-for]').forEach(mark => {
              marked.add(mark.getAttribute('data-nt-for'));
            });
            let applied = 0;
            for (const id of ids) {
              const source = sourcesById.get(id);
              if (!source || source.classList.contains('nt-source-translated')) continue;
              applied += 1;
              if (marked.has(id)) continue;
              const mark = document.createElement('a');
              mark.className = 'nt-translation nt-failed-retry';
              mark.setAttribute('data-nt-for', id);
              mark.setAttribute('href', '$FAILED_SEGMENT_RETRY_URL');
              mark.setAttribute('aria-label', '翻譯失敗，點此重試');
              if (source.matches(containedSourceSelector) ||
                  source.getAttribute('data-nt-contained-source') === 'true') {
                source.appendChild(mark);
              } else {
                source.insertAdjacentElement('afterend', mark);
              }
              marked.add(id);
            }
            return applied;
          } catch (_) {
            return -1;
          }
        })();
    """.trimIndent()

    val clearFailedMarks = """
        (() => {
          document.querySelectorAll('.nt-failed-retry[data-nt-for]').forEach(mark => mark.remove());
          return true;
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
          document.querySelectorAll('.nt-source-text[data-nt-for]').forEach((sourceText) => {
            const source = sourceText.parentElement;
            if (!source) return;
            while (sourceText.firstChild) {
              source.insertBefore(sourceText.firstChild, sourceText);
            }
            sourceText.remove();
          });
          document.querySelectorAll('[data-nt-unclamped]').forEach((box) => {
            box.removeAttribute('data-nt-unclamped');
          });
          document.querySelectorAll('[data-nt-paragraph-id].nt-source-translated').forEach((node) => {
            node.classList.remove('nt-source-translated');
            node.classList.remove('nt-source-contained');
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
        html:not([data-nt-display-mode="original"]) [data-nt-unclamped] {
          -webkit-line-clamp: unset !important;
        }
        html[data-nt-display-mode="original"] .nt-translation {
          display: none !important;
        }
        html[data-nt-display-mode="translation"]
          [data-nt-paragraph-id].nt-source-translated:not(.nt-source-contained) {
          display: none !important;
        }
        html[data-nt-display-mode="translation"]
          [data-nt-paragraph-id].nt-source-contained > :not(.nt-translation) {
          display: none !important;
        }
        html[data-nt-display-mode="translation"] .nt-translation {
          display: block !important;
        }
        .nt-failed-retry {
          display: block;
          margin: .3em 0 .8em;
          color: #b3261e !important;
          font-size: .9em;
          text-decoration: underline;
          white-space: normal;
        }
        .nt-failed-retry::after {
          content: '⚠ 翻譯失敗，點此重試';
        }
    """.trimIndent()
}
