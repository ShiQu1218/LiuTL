package tw.luitl.noveltranslator.translation

import kotlinx.coroutines.CancellationException
import tw.luitl.noveltranslator.cache.CachedTranslationEntity
import tw.luitl.noveltranslator.cache.TranslationCache
import tw.luitl.noveltranslator.network.TranslationApiClient
import tw.luitl.noveltranslator.network.TranslationApiException
import tw.luitl.noveltranslator.network.TranslationModelCatalog
import tw.luitl.noveltranslator.network.TranslationRequest
import tw.luitl.noveltranslator.network.TranslationRequestContext
import tw.luitl.noveltranslator.network.TranslationRequestItem
import tw.luitl.noveltranslator.network.TranslationResponse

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
        apiToken: String = "",
        options: TranslationOptions = TranslationOptions(),
        render: suspend (List<RenderedTranslation>) -> Boolean,
    ): TranslationRunResult {
        val cached = matchingCache(snapshot, baseUrl, apiToken, options)
        val rendered = snapshot.paragraphs.mapNotNull { paragraph ->
            cached[sha256(paragraph.text)]?.let { entry ->
                RenderedTranslation(paragraph.id, entry.translatedText)
            }
        }
        val applied = rendered.isEmpty() || render(rendered)
        return TranslationRunResult(
            restoredCount = if (applied) rendered.size else 0,
            translatedCount = 0,
            candidateCount = 0,
            deferredRenderCount = if (applied) 0 else rendered.size,
        )
    }

    suspend fun translateViewport(
        snapshot: PageSnapshot,
        baseUrl: String,
        apiToken: String,
        render: suspend (List<RenderedTranslation>) -> Boolean,
        options: TranslationOptions = TranslationOptions(),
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
                    options = options,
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
        options: TranslationOptions,
        onProgress: (completed: Int, total: Int) -> Unit,
    ): TranslationRunResult {
        val requestContext = translationRequestContextFor(snapshot, options)
        val scope = resolveCacheScope(
            baseUrl,
            apiToken,
            options,
            contextStateKeyFor(snapshot, requestContext),
        )
        val cacheByKey = matchingCache(snapshot, scope).toMutableMap()
        val restored = snapshot.paragraphs.mapNotNull { paragraph ->
            cacheByKey[sha256(paragraph.text)]?.let { entry ->
                RenderedTranslation(paragraph.id, entry.translatedText)
            }
        }
        if (restored.isNotEmpty() && !render(restored)) {
            return TranslationRunResult(
                restoredCount = 0,
                translatedCount = 0,
                candidateCount = 0,
                deferredRenderCount = restored.size,
            )
        }

        val candidates = ParagraphPrioritizer
            .select(snapshot.paragraphs, prefetchCount)
            .filterNot { paragraph -> sha256(paragraph.text) in cacheByKey }
        if (candidates.isEmpty()) {
            return TranslationRunResult(restored.size, 0, 0)
        }

        var completed = 0
        var deferredRenderCount = 0
        var cacheWarning: String? = null
        var expectedNamespace = scope.namespace
        onProgress(completed, candidates.size)
        for (batch in batchParagraphs(candidates, batchSize, maxBatchChars)) {
            val payload = TranslationRequest(
                chapterKey = snapshot.chapterKey,
                sourceLanguage = options.sourceLanguage,
                targetLanguage = options.targetLanguage,
                items = batch.map { TranslationRequestItem(it.id, it.text) },
                model = options.model,
                provider = options.provider.wireName,
                context = requestContext,
            )
            val response = translateWithContextFallback(
                baseUrl = baseUrl,
                apiToken = apiToken,
                payload = payload,
            )
            if (expectedNamespace != null && response.cacheNamespace != expectedNamespace) {
                // A POST response is authoritative even when /health failed and the scope came
                // from offline Room data. Remember it so the retry cannot mix old and new scopes.
                confirmNamespace(scope.namespaceStateKey, response.cacheNamespace)
                throw CacheNamespaceChangedException()
            }
            expectedNamespace = response.cacheNamespace
            cacheWarning = confirmNamespace(scope.namespaceStateKey, response.cacheNamespace)
                ?: cacheWarning
            val sourcesById = batch.associateBy(PageParagraph::id)
            val cacheEntries = response.translations.map { translated ->
                val source = sourcesById[translated.id]
                    ?: throw TranslationApiException(
                        "翻譯伺服器回傳目前批次不存在的段落 ID：${translated.id}",
                    )
                CachedTranslationEntity(
                    serverBaseKey = scope.serverBaseKey,
                    serverNamespace = response.cacheNamespace,
                    chapterKey = snapshot.chapterKey,
                    sourceHash = sha256(source.text),
                    targetLanguage = scope.languageCacheKey,
                    translatedText = translated.text,
                    updatedAtEpochMillis = clock(),
                )
            }

            val renderedTranslations = response.translations.map { translated ->
                RenderedTranslation(translated.id, translated.text)
            }
            // Prefer showing a successful LLM response immediately. A damaged or full local
            // cache must not make the current page look as though the LLM did not translate it.
            val applied = render(renderedTranslations)
            val saveWarning = cacheTranslations(cacheEntries)
            cacheWarning = saveWarning ?: cacheWarning
            if (saveWarning == null) {
                cacheEntries.forEach { cacheByKey[it.sourceHash] = it }
            }
            if (!applied) {
                if (saveWarning == null) deferredRenderCount += cacheEntries.size
                break
            }
            completed += cacheEntries.size
            onProgress(completed, candidates.size)
        }

        return TranslationRunResult(
            restoredCount = restored.size,
            translatedCount = completed,
            candidateCount = candidates.size,
            deferredRenderCount = deferredRenderCount,
            cacheWarning = cacheWarning,
        )
    }

    suspend fun clearCache() {
        confirmedNamespaces.clear()
        cache.clear()
    }

    suspend fun fetchModelCatalog(
        baseUrl: String,
        apiToken: String = "",
        provider: TranslationProvider = TranslationProvider.LOCAL_SERVER,
    ): TranslationModelCatalog = apiClient.fetchModelCatalog(baseUrl, apiToken, provider)

    suspend fun isProviderCredentialConfigured(
        provider: TranslationProvider,
        baseUrl: String,
        apiToken: String,
    ): Boolean = apiClient.isProviderCredentialConfigured(baseUrl, apiToken, provider)

    suspend fun saveProviderCredential(
        provider: TranslationProvider,
        baseUrl: String,
        apiToken: String,
        apiKey: String,
    ) = apiClient.saveProviderCredential(baseUrl, apiToken, provider, apiKey)

    private suspend fun matchingCache(
        snapshot: PageSnapshot,
        baseUrl: String,
        apiToken: String,
        options: TranslationOptions,
    ): Map<String, CachedTranslationEntity> = matchingCache(
        snapshot,
        resolveCacheScope(
            baseUrl,
            apiToken,
            options,
            contextStateKeyFor(snapshot, translationRequestContextFor(snapshot, options)),
        ),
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
            scope.languageCacheKey,
        )
            .asSequence()
            .filter { it.sourceHash in currentSourceHashes }
            .associateBy(CachedTranslationEntity::sourceHash)
    }

    private suspend fun resolveCacheScope(
        baseUrl: String,
        apiToken: String,
        options: TranslationOptions,
        contextStateKey: String,
    ): CacheScope {
        val serverBaseKey = serverBaseKeyFor(baseUrl)
        val namespaceStateKey = namespaceStateKeyFor(
            serverBaseKey,
            options.provider,
            options.model,
            contextStateKey,
        )
        val languageCacheKey = languageCacheKeyFor(
            options.sourceLanguage,
            options.targetLanguage,
        )
        val now = clock()
        confirmedNamespaces[namespaceStateKey]
            ?.takeIf { it.expiresAtEpochMillis > now }
            ?.let {
                return CacheScope(
                    serverBaseKey,
                    namespaceStateKey,
                    languageCacheKey,
                    it.namespace,
                )
            }

        val remoteNamespace = if (contextStateKey.isNotEmpty()) {
            null
        } else if (
            options.provider == TranslationProvider.LOCAL_SERVER &&
            options.model == DEFAULT_TRANSLATION_MODEL
        ) {
            val health = runCatching { apiClient.fetchHealth(baseUrl) }.getOrNull()
            when {
                health == null -> null
                health.model == options.model -> health.cacheNamespace
                else -> {
                    val catalog = runCatching {
                        apiClient.fetchModelCatalog(baseUrl, apiToken, options.provider)
                    }.getOrNull()
                    catalog?.models
                        ?.firstOrNull { it.id == options.model }
                        ?.cacheNamespace
                }
            }
        } else {
            runCatching {
                apiClient.fetchModelCatalog(baseUrl, apiToken, options.provider)
            }
                .getOrNull()
                ?.models
                ?.firstOrNull { it.id == options.model }
                ?.cacheNamespace
        }
        if (remoteNamespace != null) {
            confirmNamespace(namespaceStateKey, remoteNamespace)
            return CacheScope(
                serverBaseKey,
                namespaceStateKey,
                languageCacheKey,
                remoteNamespace,
            )
        }

        val persistedNamespace = cache.confirmedNamespace(namespaceStateKey)
        if (persistedNamespace != null) {
            confirmedNamespaces[namespaceStateKey] = ConfirmedNamespace(
                namespace = persistedNamespace,
                expiresAtEpochMillis = now + NAMESPACE_TTL_MILLIS,
            )
        }
        return CacheScope(
            serverBaseKey = serverBaseKey,
            namespaceStateKey = namespaceStateKey,
            languageCacheKey = languageCacheKey,
            namespace = persistedNamespace,
        )
    }

    private suspend fun confirmNamespace(namespaceStateKey: String, namespace: String): String? {
        val confirmedAt = clock()
        confirmedNamespaces[namespaceStateKey] = ConfirmedNamespace(
            namespace = namespace,
            expiresAtEpochMillis = confirmedAt + NAMESPACE_TTL_MILLIS,
        )
        return try {
            cache.saveConfirmedNamespace(namespaceStateKey, namespace, confirmedAt)
            null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            cacheWarningMessage(error)
        }
    }

    private suspend fun translateWithContextFallback(
        baseUrl: String,
        apiToken: String,
        payload: TranslationRequest,
    ): TranslationResponse = try {
        apiClient.translate(baseUrl, apiToken, payload)
    } catch (error: TranslationApiException) {
        if (payload.context != null && error.apiErrorCode == "context_unsupported") {
            apiClient.translate(baseUrl, apiToken, payload.copy(context = null))
        } else {
            throw error
        }
    }

    private fun translationRequestContextFor(
        snapshot: PageSnapshot,
        options: TranslationOptions,
    ): TranslationRequestContext {
        val contentType = contextContentTypeFor(options.contentType)
        val retention = if (
            !options.novelTerminologyMemoryEnabled && contentType in setOf("auto", "novel")
        ) {
            "session"
        } else {
            contextRetentionFor(options.retention)
        }
        return TranslationRequestContext(
            contentType = contentType,
            scopeId = contextScopeIdFor(options.scopeId),
            sourceUrl = contextSourceUrlFor(snapshot.pageUrl),
            title = contextTitleFor(snapshot.title),
            author = contextAuthorFor(options.author),
            retention = retention,
        )
    }

    private fun contextStateKeyFor(
        snapshot: PageSnapshot,
        context: TranslationRequestContext,
    ): String = glossaryContextStateKeyFor(
        pageUrl = snapshot.pageUrl,
        title = context.title.orEmpty(),
        contentType = context.contentType,
        scopeId = context.scopeId,
        retention = context.retention,
        author = context.author,
    )

    private suspend fun cacheTranslations(entries: List<CachedTranslationEntity>): String? = try {
        cache.save(entries)
        null
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        cacheWarningMessage(error)
    }

    private fun cacheWarningMessage(error: Throwable): String =
        "本機翻譯快取寫入失敗（${error::class.simpleName ?: "未知錯誤"}）"

    private data class CacheScope(
        val serverBaseKey: String,
        val namespaceStateKey: String,
        val languageCacheKey: String,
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

internal fun namespaceStateKeyFor(
    serverBaseKey: String,
    model: String,
    contextStateKey: String = "",
): String {
    val identity = if (contextStateKey.isBlank()) {
        "$serverBaseKey\u0000${model.trim()}"
    } else {
        "$serverBaseKey\u0000${model.trim()}\u0000$contextStateKey"
    }
    return "scope:${sha256(identity)}"
}

internal fun namespaceStateKeyFor(
    serverBaseKey: String,
    provider: TranslationProvider,
    model: String,
    contextStateKey: String = "",
): String = if (provider == TranslationProvider.LOCAL_SERVER) {
    namespaceStateKeyFor(serverBaseKey, model, contextStateKey)
} else {
    val identity = if (contextStateKey.isBlank()) {
        "$serverBaseKey\u0000${provider.wireName}\u0000${model.trim()}"
    } else {
        "$serverBaseKey\u0000${provider.wireName}\u0000${model.trim()}\u0000$contextStateKey"
    }
    "scope:${sha256(identity)}"
}

internal fun languageCacheKeyFor(sourceLanguage: String, targetLanguage: String): String =
    if (sourceLanguage == SOURCE_LANGUAGE) {
        targetLanguage
    } else {
        "source:${sourceLanguage.trim()}|target:${targetLanguage.trim()}"
    }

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
