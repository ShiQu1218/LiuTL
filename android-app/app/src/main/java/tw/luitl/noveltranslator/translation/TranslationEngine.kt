package tw.luitl.noveltranslator.translation

import tw.luitl.noveltranslator.cache.CachedTranslationEntity
import tw.luitl.noveltranslator.cache.TranslationCache
import tw.luitl.noveltranslator.network.TranslationApiClient
import tw.luitl.noveltranslator.network.TranslationRequest
import tw.luitl.noveltranslator.network.TranslationRequestItem

class TranslationEngine(
    private val apiClient: TranslationApiClient,
    private val cache: TranslationCache,
    private val batchSize: Int = 8,
    private val maxBatchChars: Int = 28_000,
    private val prefetchCount: Int = 14,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val confirmedNamespaces = mutableMapOf<String, ConfirmedNamespace>()

    suspend fun restoreCached(
        snapshot: PageSnapshot,
        baseUrl: String,
        render: suspend (List<RenderedTranslation>) -> Boolean,
    ): TranslationRunResult {
        val cached = matchingCache(snapshot, baseUrl)
        val rendered = snapshot.paragraphs.mapNotNull { paragraph ->
            cached[sha256(paragraph.text)]?.let { entry ->
                RenderedTranslation(paragraph.id, entry.translatedText)
            }
        }
        if (rendered.isNotEmpty()) render(rendered)
        return TranslationRunResult(
            restoredCount = rendered.size,
            translatedCount = 0,
            candidateCount = 0,
        )
    }

    suspend fun translateViewport(
        snapshot: PageSnapshot,
        baseUrl: String,
        apiToken: String,
        render: suspend (List<RenderedTranslation>) -> Boolean,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> },
    ): TranslationRunResult {
        var namespaceRetryAvailable = true
        while (true) {
            try {
                return translateViewportOnce(
                    snapshot = snapshot,
                    baseUrl = baseUrl,
                    apiToken = apiToken,
                    render = render,
                    onProgress = onProgress,
                )
            } catch (error: CacheNamespaceChangedException) {
                if (!namespaceRetryAvailable) {
                    throw IllegalStateException(
                        "翻譯期間伺服器快取命名空間持續變更，請稍後再試",
                        error,
                    )
                }
                namespaceRetryAvailable = false
            }
        }
    }

    private suspend fun translateViewportOnce(
        snapshot: PageSnapshot,
        baseUrl: String,
        apiToken: String,
        render: suspend (List<RenderedTranslation>) -> Boolean,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): TranslationRunResult {
        val scope = resolveCacheScope(baseUrl)
        val cacheByKey = matchingCache(snapshot, scope).toMutableMap()
        val restored = snapshot.paragraphs.mapNotNull { paragraph ->
            cacheByKey[sha256(paragraph.text)]?.let { entry ->
                RenderedTranslation(paragraph.id, entry.translatedText)
            }
        }
        if (restored.isNotEmpty() && !render(restored)) {
            return TranslationRunResult(restored.size, 0, 0)
        }

        val candidates = ParagraphPrioritizer
            .select(snapshot.paragraphs, prefetchCount)
            .filterNot { paragraph -> sha256(paragraph.text) in cacheByKey }
        if (candidates.isEmpty()) {
            return TranslationRunResult(restored.size, 0, 0)
        }

        var completed = 0
        var expectedNamespace = scope.namespace
        onProgress(completed, candidates.size)
        for (batch in batchParagraphs(candidates, batchSize, maxBatchChars)) {
            val response = apiClient.translate(
                baseUrl = baseUrl,
                apiToken = apiToken,
                payload = TranslationRequest(
                    chapterKey = snapshot.chapterKey,
                    sourceLanguage = SOURCE_LANGUAGE,
                    targetLanguage = TARGET_LANGUAGE,
                    items = batch.map { TranslationRequestItem(it.id, it.text) },
                ),
            )
            if (expectedNamespace != null && response.cacheNamespace != expectedNamespace) {
                // A POST response is authoritative even when /health failed and the scope came
                // from offline Room data. Remember it so the retry cannot mix old and new scopes.
                confirmNamespace(scope.serverBaseKey, response.cacheNamespace)
                throw CacheNamespaceChangedException()
            }
            expectedNamespace = response.cacheNamespace
            confirmNamespace(scope.serverBaseKey, response.cacheNamespace)
            val sourcesById = batch.associateBy(PageParagraph::id)
            val cacheEntries = response.translations.map { translated ->
                val source = checkNotNull(sourcesById[translated.id])
                CachedTranslationEntity(
                    serverBaseKey = scope.serverBaseKey,
                    serverNamespace = response.cacheNamespace,
                    chapterKey = snapshot.chapterKey,
                    sourceHash = sha256(source.text),
                    targetLanguage = TARGET_LANGUAGE,
                    translatedText = translated.text,
                    updatedAtEpochMillis = clock(),
                )
            }

            cache.save(cacheEntries)
            cacheEntries.forEach { cacheByKey[it.sourceHash] = it }
            if (!render(
                    response.translations.map { translated ->
                        RenderedTranslation(translated.id, translated.text)
                    },
                )
            ) {
                break
            }
            completed += cacheEntries.size
            onProgress(completed, candidates.size)
        }

        return TranslationRunResult(
            restoredCount = restored.size,
            translatedCount = completed,
            candidateCount = candidates.size,
        )
    }

    suspend fun clearCache() {
        confirmedNamespaces.clear()
        cache.clear()
    }

    private suspend fun matchingCache(
        snapshot: PageSnapshot,
        baseUrl: String,
    ): Map<String, CachedTranslationEntity> = matchingCache(
        snapshot,
        resolveCacheScope(baseUrl),
    )

    private suspend fun matchingCache(
        snapshot: PageSnapshot,
        scope: CacheScope,
    ): Map<String, CachedTranslationEntity> {
        val namespace = scope.namespace ?: return emptyMap()
        val currentSourceHashes = snapshot.paragraphs
            .mapTo(mutableSetOf()) { paragraph -> sha256(paragraph.text) }
        return cache.loadChapter(
            scope.serverBaseKey,
            namespace,
            snapshot.chapterKey,
            TARGET_LANGUAGE,
        )
            .asSequence()
            .filter { it.sourceHash in currentSourceHashes }
            .associateBy(CachedTranslationEntity::sourceHash)
    }

    private suspend fun resolveCacheScope(baseUrl: String): CacheScope {
        val serverBaseKey = serverBaseKeyFor(baseUrl)
        val now = clock()
        confirmedNamespaces[serverBaseKey]
            ?.takeIf { it.expiresAtEpochMillis > now }
            ?.let { return CacheScope(serverBaseKey, it.namespace) }

        val remoteNamespace = runCatching {
            apiClient.fetchCacheNamespace(baseUrl)
        }.getOrNull()
        if (remoteNamespace != null) {
            confirmNamespace(serverBaseKey, remoteNamespace)
            return CacheScope(serverBaseKey, remoteNamespace)
        }

        return CacheScope(
            serverBaseKey = serverBaseKey,
            namespace = cache.confirmedNamespace(serverBaseKey),
        )
    }

    private suspend fun confirmNamespace(serverBaseKey: String, namespace: String) {
        val confirmedAt = clock()
        confirmedNamespaces[serverBaseKey] = ConfirmedNamespace(
            namespace = namespace,
            expiresAtEpochMillis = confirmedAt + NAMESPACE_TTL_MILLIS,
        )
        cache.saveConfirmedNamespace(serverBaseKey, namespace, confirmedAt)
    }

    private data class CacheScope(
        val serverBaseKey: String,
        val namespace: String?,
    )

    private data class ConfirmedNamespace(
        val namespace: String,
        val expiresAtEpochMillis: Long,
    )

    companion object {
        private const val NAMESPACE_TTL_MILLIS = 30_000L
    }
}

private class CacheNamespaceChangedException : Exception()

internal fun serverBaseKeyFor(baseUrl: String): String =
    "server:${sha256(baseUrl.trim().trimEnd('/') + '/')}"

internal fun batchParagraphs(
    paragraphs: List<PageParagraph>,
    maxItems: Int,
    maxChars: Int,
): List<List<PageParagraph>> {
    require(maxItems > 0 && maxChars > 0)
    val batches = mutableListOf<List<PageParagraph>>()
    var current = mutableListOf<PageParagraph>()
    var currentChars = 0

    for (paragraph in paragraphs) {
        require(paragraph.text.length <= maxChars) {
            "單一段落超過翻譯批次字數限制"
        }
        if (current.isNotEmpty() &&
            (current.size >= maxItems || currentChars + paragraph.text.length > maxChars)
        ) {
            batches += current
            current = mutableListOf()
            currentChars = 0
        }
        current += paragraph
        currentChars += paragraph.text.length
    }
    if (current.isNotEmpty()) batches += current
    return batches
}
