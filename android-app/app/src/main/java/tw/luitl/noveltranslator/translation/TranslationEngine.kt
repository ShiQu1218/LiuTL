package tw.luitl.noveltranslator.translation

import kotlinx.coroutines.CancellationException
import tw.luitl.noveltranslator.cache.CachedTranslationEntity
import tw.luitl.noveltranslator.cache.TranslationCache
import tw.luitl.noveltranslator.local.LlamaLocalTranslator
import tw.luitl.noveltranslator.local.LocalTranslator
import tw.luitl.noveltranslator.local.linkBoundariesPreserved
import tw.luitl.noveltranslator.network.PrecedingContextItem
import tw.luitl.noveltranslator.network.TranslationApiClient
import tw.luitl.noveltranslator.network.TranslationApiException
import tw.luitl.noveltranslator.network.TranslationModelCatalog
import tw.luitl.noveltranslator.network.TranslationRequest
import tw.luitl.noveltranslator.network.TranslationRequestContext
import tw.luitl.noveltranslator.network.TranslationRequestItem
import tw.luitl.noveltranslator.network.TranslationResponse

private const val CLOUD_PREFETCH_COUNT = 6
private const val CLOUD_AHEAD_WINDOW = 12
private const val CLOUD_FIRST_BATCH_SIZE = 3
private const val CLOUD_BATCH_SIZE = 6
private const val CLOUD_MAX_BATCH_CHARS = 14_000
private const val ON_DEVICE_PREFETCH_COUNT = 2
private const val ON_DEVICE_AHEAD_WINDOW = 8
private const val ON_DEVICE_BATCH_SIZE = 4
private const val ON_DEVICE_MAX_BATCH_CHARS = 2_400
private const val MAX_PRECEDING_CONTEXT_ITEMS = 3
private const val MAX_PRECEDING_CONTEXT_ITEM_CHARS = 600
private const val MAX_PRECEDING_CONTEXT_TOTAL_CHARS = 1_500
private const val MAX_SINGLE_PARAGRAPH_CHARS = 12_000
private val LINK_MARKER_REGEX = Regex("""\[\[NT_LINK_\d+_(?:START|END)]]""")

class TranslationEngine(
    private val apiClient: TranslationApiClient,
    private val cache: TranslationCache,
    private val batchSize: Int = 8,
    private val maxBatchChars: Int = 28_000,
    private val prefetchCount: Int = 14,
    private val aheadWindow: Int = 14,
    private val clock: () -> Long = System::currentTimeMillis,
    private val localTranslator: LocalTranslator = LlamaLocalTranslator(activeModel = { null }),
) {
    fun takeLocalNotice(): String? = localTranslator.takeNotice()

    private val confirmedNamespaces = mutableMapOf<String, ConfirmedNamespace>()
    private val ephemeralTranslations = linkedMapOf<String, MutableMap<String, String>>()
    private val recentPersistentTranslations =
        linkedMapOf<String, MutableMap<String, RecentTranslation>>()
    // Failed segments are skipped by later runs until retryFailedSegments(), so look-ahead
    // chaining cannot bill the same failing text again and again.
    private val failedSourceKeys = mutableSetOf<String>()

    /** Lets the next run send previously failed segments again; successes stay cached. */
    fun retryFailedSegments() {
        failedSourceKeys.clear()
    }

    suspend fun restoreCached(
        snapshot: PageSnapshot,
        baseUrl: String,
        apiToken: String = "",
        options: TranslationOptions = TranslationOptions(),
        render: suspend (List<RenderedTranslation>) -> Boolean,
    ): TranslationRunResult {
        if (options.cacheMode == TranslationCacheMode.EPHEMERAL) {
            return TranslationRunResult(0, 0, 0)
        }
        val sourceHashesById = snapshot.sourceHashesByParagraphId
        val cached = matchingCache(
            snapshot,
            baseUrl,
            apiToken,
            options,
            sourceHashesById.values,
        )
        val rendered = snapshot.paragraphs.mapNotNull { paragraph ->
            cached[sourceHashesById.getValue(paragraph.id)]?.let { entry ->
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
        val sourceHashesById = snapshot.sourceHashesByParagraphId
        val requestContext = translationRequestContextFor(snapshot, options)
        val scope = if (options.cacheMode == TranslationCacheMode.PERSISTENT) {
            resolveCacheScope(
                baseUrl,
                apiToken,
                options,
                contextStateKeyFor(snapshot, requestContext),
            )
        } else {
            null
        }
        val cacheByKey: MutableMap<String, String> = if (scope != null) {
            matchingCache(snapshot, scope, sourceHashesById.values)
                .mapValues { (_, entry) -> entry.translatedText }
                .toMutableMap()
                .apply {
                    val namespace = scope.namespace
                    if (namespace != null) {
                        recentPersistentCacheFor(recentPersistentCacheKey(snapshot, scope))
                            .forEach { (sourceHash, recent) ->
                                if (recent.namespace == namespace) {
                                    put(sourceHash, recent.translatedText)
                                }
                            }
                    }
                }
        } else {
            ephemeralCacheFor(ephemeralCacheKey(snapshot, baseUrl, options, requestContext))
        }
        val restored = snapshot.paragraphs.mapNotNull { paragraph ->
            cacheByKey[sourceHashesById.getValue(paragraph.id)]?.let { translatedText ->
                RenderedTranslation(paragraph.id, translatedText)
            }
        }
        if (restored.isNotEmpty() && !render(restored)) {
            return TranslationRunResult(
                restoredCount = 0,
                translatedCount = 0,
                candidateCount = 0,
                deferredRenderCount = if (scope != null) restored.size else 0,
            )
        }

        val isOnDevice = options.provider == TranslationProvider.ON_DEVICE
        val isCloud = options.provider.usesCloudProvider ||
            options.provider == TranslationProvider.OPENAI_COMPATIBLE ||
            options.provider == TranslationProvider.CHATGPT_WEB
        val aheadLimit = when {
            isOnDevice -> minOf(prefetchCount, ON_DEVICE_PREFETCH_COUNT)
            isCloud -> minOf(prefetchCount, CLOUD_PREFETCH_COUNT)
            else -> prefetchCount
        }
        val effectiveAheadWindow = when {
            isOnDevice -> maxOf(minOf(aheadWindow, ON_DEVICE_AHEAD_WINDOW), aheadLimit)
            isCloud -> maxOf(minOf(aheadWindow, CLOUD_AHEAD_WINDOW), aheadLimit)
            else -> maxOf(aheadWindow, aheadLimit)
        }
        val selection = ParagraphPrioritizer.selectNearestUntranslated(
            snapshot.paragraphs,
            isTranslated = { paragraph ->
                val sourceHash = sourceHashesById.getValue(paragraph.id)
                sourceHash in cacheByKey ||
                    failedSourceKeyFor(snapshot.chapterKey, options, sourceHash) in failedSourceKeys ||
                    !isTranslatableParagraph(paragraph.text)
            },
            aheadLimit = aheadLimit,
            aheadWindow = effectiveAheadWindow,
        )
        val selectedCandidates = selection.candidates
        if (selectedCandidates.isEmpty()) {
            return TranslationRunResult(
                restoredCount = restored.size,
                translatedCount = 0,
                candidateCount = 0,
                remainingAheadCount = selection.remainingAheadCount,
            )
        }
        val candidatesBySourceHash = linkedMapOf<String, MutableList<PageParagraph>>()
        selectedCandidates.forEach { paragraph ->
            candidatesBySourceHash
                .getOrPut(sourceHashesById.getValue(paragraph.id)) { mutableListOf() }
                .add(paragraph)
        }
        val candidates = candidatesBySourceHash.values.map { it.first() }

        var completed = 0
        var deferredRenderCount = 0
        var cacheWarning: String? = null
        var remainingAheadCount = selection.remainingAheadCount
        var expectedNamespace = scope?.namespace
        val failedSegments = mutableListOf<FailedSegment>()
        // Committed only when the run returns; if a later batch throws, the caller never sees
        // these failures, so the segments must stay eligible instead of being skipped silently.
        val newFailedSourceKeys = mutableSetOf<String>()
        onProgress(completed, selectedCandidates.size)
        val effectiveBatchSize = when {
            isOnDevice -> minOf(batchSize, ON_DEVICE_BATCH_SIZE)
            isCloud -> minOf(batchSize, CLOUD_BATCH_SIZE)
            else -> batchSize
        }
        val effectiveFirstBatchSize = if (isCloud) {
            minOf(effectiveBatchSize, CLOUD_FIRST_BATCH_SIZE)
        } else {
            effectiveBatchSize
        }
        val effectiveMaxBatchChars = when {
            isOnDevice -> minOf(maxBatchChars, ON_DEVICE_MAX_BATCH_CHARS)
            isCloud -> minOf(maxBatchChars, CLOUD_MAX_BATCH_CHARS)
            else -> maxBatchChars
        }
        val orderedParagraphs = if (
            snapshot.paragraphs.zipWithNext().all { (a, b) -> a.index <= b.index }
        ) {
            snapshot.paragraphs
        } else {
            snapshot.paragraphs.sortedBy(PageParagraph::index)
        }
        val batches = batchParagraphs(
            paragraphs = candidates,
            maxItems = effectiveBatchSize,
            maxChars = effectiveMaxBatchChars,
            firstBatchMaxItems = effectiveFirstBatchSize,
        )
        for (batch in batches) {
            val precedingContext = collectPrecedingContext(
                orderedParagraphs = orderedParagraphs,
                batch = batch,
                sourceHashesById = sourceHashesById,
                cacheByKey = cacheByKey,
            )
            val payload = TranslationRequest(
                chapterKey = snapshot.chapterKey,
                sourceLanguage = options.sourceLanguage,
                targetLanguage = options.targetLanguage,
                items = batch.map { TranslationRequestItem(it.id, it.text) },
                model = options.model,
                provider = options.provider.wireName,
                context = requestContext,
                cacheMode = options.cacheMode.takeIf {
                    it == TranslationCacheMode.EPHEMERAL
                },
                precedingContext = precedingContext.takeIf { it.isNotEmpty() },
            )
            val response = if (isOnDevice) {
                localTranslator.translate(payload)
            } else {
                translateWithContextFallback(
                    baseUrl = baseUrl,
                    apiToken = apiToken,
                    payload = payload,
                )
            }
            if (scope != null && expectedNamespace != null &&
                response.cacheNamespace != expectedNamespace
            ) {
                if (restored.isNotEmpty() && completed == 0) {
                    // A POST response is authoritative even when /health failed and the scope came
                    // from offline Room data. Remember it so the retry cannot mix old and new scopes.
                    confirmNamespace(scope.namespaceStateKey, response.cacheNamespace)
                    throw CacheNamespaceChangedException()
                }
                // No stale cached paragraphs were rendered from the old namespace; adopt the new
                // authoritative namespace and keep this valid freshly-translated batch.
                expectedNamespace = response.cacheNamespace
                cacheWarning = confirmNamespace(scope.namespaceStateKey, response.cacheNamespace)
                    ?: cacheWarning
            } else if (scope != null) {
                expectedNamespace = response.cacheNamespace
                cacheWarning = confirmNamespace(scope.namespaceStateKey, response.cacheNamespace)
                    ?: cacheWarning
            }
            val sourcesById = batch.associateBy(PageParagraph::id)
            val returnedIds = response.translations.map { it.id }
            if (returnedIds.size != sourcesById.size || returnedIds.toSet() != sourcesById.keys) {
                throw TranslationApiException("翻譯伺服器回傳的段落 ID 與目前批次不一致")
            }
            response.translations.forEach { item ->
                val error = item.error ?: return@forEach
                val sourceHash = sourceHashesById.getValue(item.id)
                newFailedSourceKeys += failedSourceKeyFor(snapshot.chapterKey, options, sourceHash)
                failedSegments += FailedSegment(
                    paragraphIds = candidatesBySourceHash.getValue(sourceHash).map(PageParagraph::id),
                    code = error.code,
                    message = error.message,
                )
            }
            val succeeded = response.translations.mapNotNull { item ->
                item.text?.takeIf { item.error == null }?.let { TranslatedItem(item.id, it) }
            }
            // A translation that lost link markers was already paid for: show it (the renderer
            // drops stray markers) and keep it for this session, but never persist it, so a
            // later session gets a chance at a translation that keeps the links.
            val (persistable, linkBroken) = succeeded.partition {
                linkBoundariesPreserved(sourcesById.getValue(it.id).text, it.text)
            }
            val cacheEntries = scope?.let { cacheScope ->
                val updatedAtEpochMillis = clock()
                persistable.map { translated ->
                    val source = sourcesById.getValue(translated.id)
                    CachedTranslationEntity(
                        serverBaseKey = cacheScope.serverBaseKey,
                        serverNamespace = response.cacheNamespace,
                        chapterKey = snapshot.chapterKey,
                        sourceHash = sourceHashesById.getValue(source.id),
                        targetLanguage = cacheScope.languageCacheKey,
                        translatedText = translated.text,
                        updatedAtEpochMillis = updatedAtEpochMillis,
                    )
                }
            }.orEmpty()

            val renderedTranslations = succeeded.flatMap { translated ->
                val sourceHash = sourceHashesById.getValue(translated.id)
                candidatesBySourceHash.getValue(sourceHash).map { matchingParagraph ->
                    RenderedTranslation(matchingParagraph.id, translated.text)
                }
            }
            // Prefer showing a successful LLM response immediately. A damaged or full local
            // cache must not make the current page look as though the LLM did not translate it.
            val applied = renderedTranslations.isEmpty() || render(renderedTranslations)
            val saveWarning = if (scope != null) cacheTranslations(cacheEntries) else null
            cacheWarning = saveWarning ?: cacheWarning
            if (scope != null) {
                val recentCache = recentPersistentCacheFor(
                    recentPersistentCacheKey(snapshot, scope),
                )
                val sessionEntries = cacheEntries.map { it.sourceHash to it.translatedText } +
                    linkBroken.map { sourceHashesById.getValue(it.id) to it.text }
                sessionEntries.forEach { (sourceHash, translatedText) ->
                    cacheByKey[sourceHash] = translatedText
                    putRecentTranslation(
                        recentCache,
                        sourceHash,
                        RecentTranslation(response.cacheNamespace, translatedText),
                    )
                }
            } else {
                succeeded.forEach { translated ->
                    val source = sourcesById.getValue(translated.id)
                    cacheByKey[sourceHashesById.getValue(source.id)] = translated.text
                }
            }
            if (!applied) {
                if (scope != null && saveWarning == null) {
                    deferredRenderCount += renderedTranslations.size
                }
                // The page changed; a later scan recomputes what is still missing.
                remainingAheadCount = 0
                break
            }
            completed += renderedTranslations.size
            onProgress(completed, selectedCandidates.size)
        }

        failedSourceKeys += newFailedSourceKeys
        return TranslationRunResult(
            restoredCount = restored.size,
            translatedCount = completed,
            candidateCount = selectedCandidates.size,
            deferredRenderCount = deferredRenderCount,
            cacheWarning = cacheWarning,
            remainingAheadCount = remainingAheadCount,
            failedSegments = failedSegments,
        )
    }

    suspend fun clearCache() {
        failedSourceKeys.clear()
        confirmedNamespaces.clear()
        ephemeralTranslations.clear()
        recentPersistentTranslations.clear()
        cache.clear()
    }

    fun clearEphemeralCache() {
        ephemeralTranslations.clear()
    }

    suspend fun fetchModelCatalog(
        baseUrl: String,
        apiToken: String = "",
        provider: TranslationProvider = TranslationProvider.LOCAL_SERVER,
    ): TranslationModelCatalog = if (provider == TranslationProvider.ON_DEVICE) {
        TranslationModelCatalog(provider.defaultModel, emptyList())
    } else {
        apiClient.fetchModelCatalog(baseUrl, apiToken, provider)
    }

    suspend fun isProviderCredentialConfigured(
        provider: TranslationProvider,
        baseUrl: String,
        apiToken: String,
    ): Boolean = apiClient.isProviderCredentialConfigured(baseUrl, apiToken, provider)

    suspend fun configuredCloudProviders(
        baseUrl: String,
        apiToken: String,
    ): Set<TranslationProvider> {
        val statusesByWireName = apiClient.fetchProviderCredentialCatalog(baseUrl, apiToken)
            .providers
            .associate { status -> status.provider to status.configured }
        return TranslationProvider.entries.filterTo(linkedSetOf()) { provider ->
            provider.usesCloudProvider && statusesByWireName[provider.wireName] == true
        }
    }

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
        currentSourceHashes: Collection<String>,
    ): Map<String, CachedTranslationEntity> = matchingCache(
        snapshot,
        resolveCacheScope(
            baseUrl,
            apiToken,
            options,
            contextStateKeyFor(snapshot, translationRequestContextFor(snapshot, options)),
        ),
        currentSourceHashes,
    )

    private suspend fun matchingCache(
        snapshot: PageSnapshot,
        scope: CacheScope,
        currentSourceHashes: Collection<String>,
    ): Map<String, CachedTranslationEntity> {
        val namespace = scope.namespace ?: return emptyMap()
        val currentSourceHashSet = currentSourceHashes.toHashSet()
        val sourceTextsByHash = snapshot.paragraphs.associate { paragraph ->
            snapshot.sourceHashesByParagraphId.getValue(paragraph.id) to paragraph.text
        }
        return cache.loadChapter(
            scope.serverBaseKey,
            namespace,
            snapshot.chapterKey,
            scope.languageCacheKey,
        )
            .asSequence()
            .filter { it.sourceHash in currentSourceHashSet }
            // Rows written before the app validated link markers must not be restored.
            .filter { entry ->
                sourceTextsByHash[entry.sourceHash]
                    ?.let { linkBoundariesPreserved(it, entry.translatedText) } == true
            }
            .associateBy(CachedTranslationEntity::sourceHash)
    }

    private suspend fun resolveCacheScope(
        baseUrl: String,
        apiToken: String,
        options: TranslationOptions,
        contextStateKey: String,
    ): CacheScope {
        if (options.provider == TranslationProvider.ON_DEVICE) {
            val namespace = localTranslator.cacheNamespace()
            return CacheScope(
                serverBaseKey = "on-device",
                namespaceStateKey = namespaceStateKeyFor("on-device", options.provider, namespace, contextStateKey),
                languageCacheKey = languageCacheKeyFor(options.sourceLanguage, options.targetLanguage),
                namespace = namespace,
            )
        }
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

        val remoteNamespace = if (
            contextStateKey.isNotEmpty() || !options.provider.supportsModelCatalog
        ) {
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
        when {
            error.apiErrorCode == "context_and_preceding_context_unsupported" ->
                apiClient.translate(baseUrl, apiToken, payload.copy(context = null, precedingContext = null))
            !payload.precedingContext.isNullOrEmpty() &&
                error.apiErrorCode == "preceding_context_unsupported" ->
                translateWithContextFallback(baseUrl, apiToken, payload.copy(precedingContext = null))
            payload.context != null && error.apiErrorCode == "context_unsupported" ->
                translateWithContextFallback(baseUrl, apiToken, payload.copy(context = null))
            else -> throw error
        }
    }

    private fun translationRequestContextFor(
        snapshot: PageSnapshot,
        options: TranslationOptions,
    ): TranslationRequestContext {
        val contentType = contextContentTypeFor(options.contentType)
        val retention = if (options.cacheMode == TranslationCacheMode.EPHEMERAL) {
            "session"
        } else if (!options.novelTerminologyMemoryEnabled &&
            contentType in setOf("auto", "novel")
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

    private suspend fun ephemeralCacheKey(
        snapshot: PageSnapshot,
        baseUrl: String,
        options: TranslationOptions,
        context: TranslationRequestContext,
    ): String {
        val identity = listOf(
            if (options.provider == TranslationProvider.ON_DEVICE) {
                localTranslator.cacheNamespace()
            } else {
                serverBaseKeyFor(baseUrl)
            },
            options.provider.wireName,
            options.model,
            options.sourceLanguage,
            options.targetLanguage,
            snapshot.chapterKey,
            context.contentType,
            context.scopeId.orEmpty(),
            context.sourceUrl.orEmpty(),
            context.title.orEmpty(),
            context.author.orEmpty(),
        ).joinToString("\u0000")
        return "ephemeral:${sha256(identity)}"
    }

    private fun ephemeralCacheFor(cacheKey: String): MutableMap<String, String> =
        ephemeralTranslations[cacheKey] ?: mutableMapOf<String, String>().also { entries ->
            while (ephemeralTranslations.size >= MAX_EPHEMERAL_CACHE_SCOPES) {
                ephemeralTranslations.remove(ephemeralTranslations.keys.first())
            }
            ephemeralTranslations[cacheKey] = entries
        }

    private fun recentPersistentCacheKey(snapshot: PageSnapshot, scope: CacheScope): String =
        listOf(
            scope.namespaceStateKey,
            scope.languageCacheKey,
            snapshot.chapterKey,
        ).joinToString("\u0000")

    private fun recentPersistentCacheFor(
        cacheKey: String,
    ): MutableMap<String, RecentTranslation> = recentPersistentTranslations[cacheKey]
        ?: linkedMapOf<String, RecentTranslation>().also { entries ->
            while (recentPersistentTranslations.size >= MAX_RECENT_PERSISTENT_CACHE_SCOPES) {
                recentPersistentTranslations.remove(recentPersistentTranslations.keys.first())
            }
            recentPersistentTranslations[cacheKey] = entries
        }

    private fun putRecentTranslation(
        cache: MutableMap<String, RecentTranslation>,
        sourceHash: String,
        translation: RecentTranslation,
    ) {
        cache[sourceHash] = translation
        while (cache.size > MAX_RECENT_TRANSLATIONS_PER_SCOPE) {
            cache.remove(cache.keys.first())
        }
    }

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

    private data class RecentTranslation(
        val namespace: String,
        val translatedText: String,
    )

    companion object {
        private const val NAMESPACE_TTL_MILLIS = 30_000L
        private const val MAX_EPHEMERAL_CACHE_SCOPES = 8
        private const val MAX_RECENT_PERSISTENT_CACHE_SCOPES = 12
        private const val MAX_RECENT_TRANSLATIONS_PER_SCOPE = 1_200
    }
}

private class CacheNamespaceChangedException : Exception()

private data class TranslatedItem(val id: String, val text: String)

/** Keyed by provider and model too, so switching either sends failed segments again. */
private fun failedSourceKeyFor(
    chapterKey: String,
    options: TranslationOptions,
    sourceHash: String,
): String = listOf(chapterKey, options.provider.wireName, options.model, sourceHash)
    .joinToString("\u0000")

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

internal fun collectPrecedingContext(
    orderedParagraphs: List<PageParagraph>,
    batch: List<PageParagraph>,
    sourceHashesById: Map<String, String>,
    cacheByKey: Map<String, String>,
): List<PrecedingContextItem> {
    if (batch.isEmpty() || orderedParagraphs.isEmpty()) return emptyList()
    val firstBatchIndex = batch.minOf(PageParagraph::index)
    val candidates = orderedParagraphs
        .asSequence()
        .filter { it.index < firstBatchIndex }
        .toList()
        .takeLast(MAX_PRECEDING_CONTEXT_ITEMS)
    if (candidates.isEmpty()) return emptyList()

    val collectedReversed = mutableListOf<PrecedingContextItem>()
    var remainingChars = MAX_PRECEDING_CONTEXT_TOTAL_CHARS
    for (paragraph in candidates.asReversed()) {
        val source = paragraph.text.trim().take(MAX_PRECEDING_CONTEXT_ITEM_CHARS)
        if (source.isEmpty()) continue
        val translation = sourceHashesById[paragraph.id]
            ?.let(cacheByKey::get)
            ?.trim()
            ?.take(MAX_PRECEDING_CONTEXT_ITEM_CHARS)
            ?.takeIf(String::isNotEmpty)
        val itemChars = source.length + (translation?.length ?: 0)
        if (collectedReversed.isNotEmpty() && itemChars > remainingChars) {
            break
        }
        val effectiveTranslation = if (itemChars > remainingChars && translation != null) {
            val allowedTranslation = (remainingChars - source.length).coerceAtLeast(0)
            translation.take(allowedTranslation).takeIf(String::isNotEmpty)
        } else {
            translation
        }
        val finalSource = if (source.length > remainingChars) {
            source.take(remainingChars)
        } else {
            source
        }
        if (finalSource.isEmpty()) break
        collectedReversed += PrecedingContextItem(
            source = finalSource,
            translation = effectiveTranslation,
        )
        remainingChars -= finalSource.length + (effectiveTranslation?.length ?: 0)
        if (remainingChars <= 0) break
    }
    return collectedReversed.asReversed()
}

internal fun isTranslatableParagraph(text: String): Boolean =
    text.replace(LINK_MARKER_REGEX, "").any(Char::isLetter)

internal fun batchParagraphs(
    paragraphs: List<PageParagraph>,
    maxItems: Int,
    maxChars: Int,
    maxSingleParagraphChars: Int = maxOf(maxChars, MAX_SINGLE_PARAGRAPH_CHARS),
    firstBatchMaxItems: Int = maxItems,
): List<List<PageParagraph>> {
    require(maxItems > 0 && firstBatchMaxItems > 0 && maxChars > 0)
    val batches = mutableListOf<List<PageParagraph>>()
    var current = mutableListOf<PageParagraph>()
    var currentChars = 0

    for (paragraph in paragraphs) {
        require(paragraph.text.length <= maxSingleParagraphChars) {
            "單一段落超過翻譯批次字數限制"
        }
        if (paragraph.text.length > maxChars) {
            if (current.isNotEmpty()) {
                batches += current
                current = mutableListOf()
                currentChars = 0
            }
            batches += listOf(paragraph)
            continue
        }
        val activeMaxItems = if (batches.isEmpty()) firstBatchMaxItems else maxItems
        if (current.isNotEmpty() &&
            (current.size >= activeMaxItems || currentChars + paragraph.text.length > maxChars)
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
