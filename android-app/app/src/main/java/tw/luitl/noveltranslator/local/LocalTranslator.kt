package tw.luitl.noveltranslator.local

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tw.luitl.noveltranslator.network.TranslationApiException
import tw.luitl.noveltranslator.network.TranslationRequest
import tw.luitl.noveltranslator.network.TranslationRequestItem
import tw.luitl.noveltranslator.network.TranslationResponse
import tw.luitl.noveltranslator.network.TranslationResponseItem

internal const val LOCAL_CONTEXT_SIZE = 4096
private const val LOCAL_CONTEXT_SAFETY_MARGIN = 128
private const val LOCAL_MIN_OUTPUT_TOKENS = 128

interface LocalTranslator {
    suspend fun translate(request: TranslationRequest): TranslationResponse
    suspend fun cacheNamespace(): String
    fun takeNotice(): String? = null
}

data class ActiveLocalModel(val path: String, val sha256: String, val useGpu: Boolean)

internal fun localCacheNamespace(model: ActiveLocalModel): String =
    "on-device:${model.sha256.take(16)}:$LOCAL_PROMPT_VERSION"

class LlamaLocalTranslator(
    private val activeModel: suspend () -> ActiveLocalModel?,
    private val session: () -> LlamaSession = { LlamaSession.instance },
) : LocalTranslator {
    private val mutex = Mutex()
    private val cpuFallbackModels = mutableSetOf<ActiveLocalModel>()

    @Volatile
    var gpuFallbackNotice: String? = null
        private set

    override fun takeNotice(): String? = gpuFallbackNotice.also { gpuFallbackNotice = null }

    private suspend fun requireModel(): ActiveLocalModel = activeModel()
        ?: throw TranslationApiException("請先下載本地模型", apiErrorCode = "local_model_missing")

    override suspend fun cacheNamespace(): String = localCacheNamespace(requireModel())

    override suspend fun translate(request: TranslationRequest): TranslationResponse = mutex.withLock {
        val model = requireModel()
        try {
            val llama = session()
            try {
                llama.load(model.path, useGpu = model.useGpu && model !in cpuFallbackModels)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!model.useGpu || model in cpuFallbackModels) throw error
                llama.load(model.path, useGpu = false)
                cpuFallbackModels += model
                gpuFallbackNotice = "GPU 載入失敗，已改用 CPU"
            }
            val translations = translateBatch(llama, request)
            return@withLock TranslationResponse(
                translations = translations,
                model = File(model.path).name,
                cacheNamespace = localCacheNamespace(model),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: TranslationApiException) {
            throw error
        } catch (error: Exception) {
            throw TranslationApiException("本地模型翻譯失敗：${error.message}", error)
        }
    }

    private suspend fun translateBatch(
        llama: LlamaSession,
        request: TranslationRequest,
    ): List<TranslationResponseItem> {
        val contentType = resolveLocalContentType(request.context)
        val systemPrompt = localSystemPrompt(
            contentType,
            request.precedingContext,
            targetLanguage = request.targetLanguage,
        )
        val userMessage = localUserMessage(request)
        val systemTokens = llama.countTokens(systemPrompt)
        val userTokens = llama.countTokens(userMessage)
        val promptTokens = systemTokens + userTokens
        val desiredMaxTokens = userTokens * 2 + 256
        val availableOutputTokens = LOCAL_CONTEXT_SIZE - promptTokens - LOCAL_CONTEXT_SAFETY_MARGIN
        val requiredOutputTokens = maxOf(userTokens, LOCAL_MIN_OUTPUT_TOKENS)

        if (availableOutputTokens < requiredOutputTokens) {
            if (!request.precedingContext.isNullOrEmpty()) {
                return translateBatch(llama, request.copy(precedingContext = null))
            }
            if (request.items.size > 1) {
                return splitAndTranslate(llama, request)
            }
            if (availableOutputTokens < LOCAL_MIN_OUTPUT_TOKENS) {
                val item = request.items.single()
                val chunks = splitLongParagraph(item.text)
                if (chunks != null) {
                    return translateLongParagraphChunks(llama, request, item, chunks)
                }
                if (availableOutputTokens <= 0) {
                    throw TranslationApiException("本地模型翻譯失敗：段落長度超過上下文上限")
                }
            }
        }

        // Keep the safety margin: native generate also counts chat-template tokens that
        // countTokens() does not see, and rejects prompt + maxTokens > nCtx outright.
        val maxTokens = minOf(desiredMaxTokens, availableOutputTokens).coerceAtLeast(1)
        val output = llama.generate(
            systemPrompt,
            userMessage,
            LOCAL_TRANSLATION_GRAMMAR,
            maxTokens,
        )
        val parseError = try {
            return parseLocalTranslations(output, request)
        } catch (error: IllegalArgumentException) {
            error
        }

        if (request.items.size > 1) {
            val salvaged = parsePartialLocalTranslations(output, request)
            if (salvaged.isNotEmpty() && salvaged.size < request.items.size) {
                val missingItems = request.items.filter { it.id !in salvaged }
                val recovered = translateBatch(llama, request.copy(items = missingItems))
                    .associate { it.id to it.text }
                return request.items.map { item ->
                    val text = salvaged[item.id] ?: recovered.getValue(item.id)
                    TranslationResponseItem(item.id, text, cached = false)
                }
            }
            return splitAndTranslate(llama, request)
        }

        val singleItem = request.items.single()
        val repairPlan = buildLinkRepairPlan(singleItem.id, singleItem.text)
        if (repairPlan != null) {
            val translatedById = if (repairPlan.segments.isEmpty()) {
                emptyMap()
            } else {
                translateBatch(
                    llama,
                    request.copy(items = repairPlan.segments, precedingContext = null),
                ).associate { it.id to checkNotNull(it.text) { "Local translation has no text" } }
            }
            val repaired = repairPlan.render(translatedById)
            if (linkBoundariesPreserved(singleItem.text, repaired)) {
                return listOf(TranslationResponseItem(singleItem.id, repaired, cached = false))
            }
        }

        if (!request.precedingContext.isNullOrEmpty()) {
            return translateBatch(llama, request.copy(precedingContext = null))
        }

        throw TranslationApiException("本地模型回傳的翻譯格式不正確", parseError)
    }

    private suspend fun splitAndTranslate(
        llama: LlamaSession,
        request: TranslationRequest,
    ): List<TranslationResponseItem> {
        val mid = request.items.size / 2
        val left = translateBatch(llama, request.copy(items = request.items.subList(0, mid)))
        val right = translateBatch(llama, request.copy(items = request.items.subList(mid, request.items.size)))
        return left + right
    }

    private suspend fun translateLongParagraphChunks(
        llama: LlamaSession,
        request: TranslationRequest,
        item: TranslationRequestItem,
        chunks: List<ParagraphChunk>,
    ): List<TranslationResponseItem> {
        val translatedText = buildString {
            chunks.forEachIndexed { index, chunk ->
                if (chunk.text.isNotEmpty()) {
                    val subRequest = request.copy(
                        items = listOf(TranslationRequestItem("${item.id}#chunk-$index", chunk.text)),
                        precedingContext = null,
                    )
                    append(translateBatch(llama, subRequest).single().text)
                }
                append(chunk.separator)
            }
        }
        return listOf(TranslationResponseItem(item.id, translatedText, cached = false))
    }
}

private val thinkingTagPattern = Regex(
    "<(think|thinking|analysis)>.*?</\\1>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val unclosedThinkingPrefixPattern = Regex(
    "^\\s*<(think|thinking|analysis)>[\\s\\S]*?(?=[\\{\\[])",
    RegexOption.IGNORE_CASE,
)
private val markdownFencePattern = Regex(
    "^```(?:json)?\\s*([\\s\\S]*?)\\s*```$",
    RegexOption.IGNORE_CASE,
)

internal fun stripThinkingAndFences(output: String): String {
    var cleaned = thinkingTagPattern.replace(output, "")
    cleaned = unclosedThinkingPrefixPattern.replace(cleaned, "")
    cleaned = cleaned.trim()
    val fenced = markdownFencePattern.matchEntire(cleaned)
    if (fenced != null) {
        cleaned = fenced.groupValues[1].trim()
    }
    return cleaned
}

internal fun parseLocalTranslations(output: String, request: TranslationRequest): List<TranslationResponseItem> {
    val cleaned = stripThinkingAndFences(output)
    val sources = request.items.associateBy { it.id }
    val jsonElement = parseJsonElementLenient(cleaned)

    if (jsonElement == null) {
        if (request.items.size == 1 && cleaned.isNotBlank() && !looksLikeJsonPayload(cleaned)) {
            val source = request.items.single()
            require(linkBoundariesPreserved(source.text, cleaned)) {
                "Translation link boundaries do not match the source"
            }
            require(!looksLikeNonTranslation(cleaned, source.text)) {
                "Local model output is a refusal or commentary, not a translation"
            }
            return listOf(TranslationResponseItem(source.id, cleaned, cached = false))
        }
        throw IllegalArgumentException("Local model output is not valid JSON")
    }

    val parsed = extractTranslationItems(jsonElement, request)
    require(!parsed.hasMalformedEntry && !parsed.hasDuplicateId && parsed.extraIdCount == 0) {
        "Translation ids do not match the request"
    }
    require(parsed.validById.size == sources.size && parsed.validById.keys == sources.keys) {
        "Translation ids do not match the request"
    }
    require(
        parsed.validById.all { (id, text) ->
            linkBoundariesPreserved(sources.getValue(id).text, text)
        },
    ) {
        "Translation link boundaries do not match the source"
    }
    return request.items.map { item ->
        TranslationResponseItem(item.id, parsed.validById.getValue(item.id), cached = false)
    }
}

internal fun parsePartialLocalTranslations(
    output: String,
    request: TranslationRequest,
): Map<String, String> {
    val cleaned = stripThinkingAndFences(output)
    val jsonElement = parseJsonElementLenient(cleaned) ?: return emptyMap()
    val sources = request.items.associateBy { it.id }
    val parsed = extractTranslationItems(jsonElement, request)
    return parsed.validById.filter { (id, text) ->
        val source = sources[id] ?: return@filter false
        (source.text.isBlank() || text.isNotBlank()) && linkBoundariesPreserved(source.text, text)
    }
}

private data class ExtractedTranslations(
    val validById: Map<String, String>,
    val hasDuplicateId: Boolean,
    val hasMalformedEntry: Boolean,
    val extraIdCount: Int,
)

private fun extractTranslationItems(
    element: JsonElement,
    request: TranslationRequest,
): ExtractedTranslations {
    val array: JsonArray = when (element) {
        is JsonArray -> element
        is JsonObject -> {
            val translationsField = element["translations"]
            when {
                translationsField is JsonArray -> translationsField
                translationsField != null -> return ExtractedTranslations(emptyMap(), false, true, 0)
                hasTextField(element) -> JsonArray(listOf(element))
                else -> return ExtractedTranslations(emptyMap(), false, true, 0)
            }
        }
        else -> return ExtractedTranslations(emptyMap(), false, true, 0)
    }

    if (array.isEmpty()) {
        return ExtractedTranslations(emptyMap(), false, false, 0)
    }

    if (array.all { it is JsonPrimitive && it.isString }) {
        if (array.size != request.items.size) {
            return ExtractedTranslations(emptyMap(), false, true, 0)
        }
        val mapped = linkedMapOf<String, String>()
        request.items.forEachIndexed { index, item ->
            mapped[item.id] = (array[index] as JsonPrimitive).content
        }
        return ExtractedTranslations(mapped, false, false, 0)
    }

    val sources = request.items.associateBy { it.id }
    val seenIds = mutableSetOf<String>()
    val duplicateIds = mutableSetOf<String>()
    val validById = linkedMapOf<String, String>()
    var hasMalformed = false
    var extraIds = 0

    array.forEachIndexed { index, itemElement ->
        val obj = itemElement as? JsonObject
        if (obj == null) {
            hasMalformed = true
            return@forEachIndexed
        }
        val text = extractTextString(obj)
        if (text == null) {
            hasMalformed = true
            return@forEachIndexed
        }
        val rawId = obj["id"]
        val id = when {
            rawId is JsonPrimitive && rawId.isString -> rawId.content
            rawId == null && array.size == request.items.size -> request.items[index].id
            else -> {
                hasMalformed = true
                return@forEachIndexed
            }
        }
        if (!seenIds.add(id)) {
            duplicateIds += id
            validById.remove(id)
            return@forEachIndexed
        }
        if (id !in sources) {
            extraIds++
            return@forEachIndexed
        }
        validById[id] = text
    }

    return ExtractedTranslations(
        validById = validById,
        hasDuplicateId = duplicateIds.isNotEmpty(),
        hasMalformedEntry = hasMalformed,
        extraIdCount = extraIds,
    )
}

private fun hasTextField(obj: JsonObject): Boolean =
    "text" in obj || "translation" in obj || "translatedText" in obj

private fun extractTextString(obj: JsonObject): String? {
    val field = obj["text"] ?: obj["translation"] ?: obj["translatedText"] ?: return null
    val primitive = field as? JsonPrimitive ?: return null
    return if (primitive.isString) primitive.content else null
}

// Plain-text output has no JSON structure to vouch for it, so a refusal or commentary
// would otherwise be cached as the translation. Mirrors server/app/lm_studio.py.
private val REFUSAL_PATTERNS = listOf(
    "\\bI\\s*(?:['’]m|am)?\\s*(?:can(?:not|['’]t)|unable to|not able to|won['’]t|" +
        "will not|must decline)\\b.{0,60}?\\b(?:translat\\w*|" +
        "(?:this|that|your|the) (?:request|content|text|passage)|" +
        "(?:help|assist) (?:you )?with (?:that|this)|guidelines|polic(?:y|ies))\\b",
    "\\bas an AI (?:language )?model\\b",
    "我(?:無法|无法|不能|沒辦法|没办法)(?:為你|为你|為您|为您)?.{0,8}?" +
        "(?:翻譯|翻译|(?:這個|这个|此|該|该|您的|你的)(?:請求|请求|要求|內容|内容)|" +
        "(?:這段|这段)(?:內容|内容|文字))",
    "(?:作為|作为)(?:一個|一个)?(?:AI|人工智慧|人工智能)?(?:語言模型|语言模型)",
).map { Regex(it, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) }
private const val PLAIN_TEXT_MAX_LENGTH_RATIO = 4
private const val PLAIN_TEXT_LENGTH_SLACK = 40

private fun looksLikeRefusal(text: String): Boolean = REFUSAL_PATTERNS.any { it.containsMatchIn(text) }

private fun looksLikeNonTranslation(translated: String, source: String): Boolean {
    if (translated.length > source.trim().length * PLAIN_TEXT_MAX_LENGTH_RATIO + PLAIN_TEXT_LENGTH_SLACK) {
        return true
    }
    // A source that itself apologises (dialogue) may legitimately translate to one.
    return looksLikeRefusal(translated) && !looksLikeRefusal(source)
}

private fun looksLikeJsonPayload(text: String): Boolean =
    text.startsWith("{") || text.startsWith("[") || text.contains("\"translations\"")

private fun parseJsonElementLenient(text: String): JsonElement? {
    if (text.isBlank()) return null
    runCatching { Json.parseToJsonElement(text) }
        .getOrNull()
        ?.takeIf { it is JsonObject || it is JsonArray }
        ?.let { return it }
    var searchFrom = 0
    while (searchFrom < text.length) {
        val start = text.indexOfAny(charArrayOf('{', '['), startIndex = searchFrom)
        if (start < 0) return null
        val candidate = extractBalancedJson(text, start)
        if (candidate != null) {
            runCatching { Json.parseToJsonElement(candidate) }
                .getOrNull()
                ?.takeIf { it is JsonObject || it is JsonArray }
                ?.let { return it }
        }
        searchFrom = start + 1
    }
    return null
}

private fun extractBalancedJson(text: String, startIndex: Int): String? {
    val openChar = text[startIndex]
    val closeChar = if (openChar == '{') '}' else ']'
    var depth = 0
    var inString = false
    var escaped = false
    for (index in startIndex until text.length) {
        val ch = text[index]
        if (inString) {
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                inString = false
            }
            continue
        }
        when (ch) {
            '"' -> inString = true
            openChar -> depth++
            closeChar -> {
                depth--
                if (depth == 0) {
                    return text.substring(startIndex, index + 1)
                }
            }
        }
    }
    return null
}

private data class ParagraphChunk(val text: String, val separator: String)

private fun splitLongParagraph(text: String): List<ParagraphChunk>? {
    if (text.length < 2 || linkMarker.containsMatchIn(text)) return null
    val newlineIndex = findSplitNearMidpoint(text, charArrayOf('\n'))
    if (newlineIndex > 0) {
        return listOf(
            ParagraphChunk(text.substring(0, newlineIndex), "\n"),
            ParagraphChunk(text.substring(newlineIndex + 1), ""),
        )
    }
    val sentenceIndex = findSplitNearMidpoint(text, charArrayOf('。', '！', '？', '.', '!', '?'))
    if (sentenceIndex > 0 && sentenceIndex < text.length - 1) {
        return listOf(
            ParagraphChunk(text.substring(0, sentenceIndex + 1), ""),
            ParagraphChunk(text.substring(sentenceIndex + 1), ""),
        )
    }
    // Never cut a surrogate pair in half; that would corrupt the character on both sides.
    val mid = (text.length / 2).let { if (text[it - 1].isHighSurrogate()) it - 1 else it }
    if (mid <= 0) return null
    return listOf(
        ParagraphChunk(text.substring(0, mid), ""),
        ParagraphChunk(text.substring(mid), ""),
    )
}

private fun findSplitNearMidpoint(text: String, delimiters: CharArray): Int {
    val mid = text.length / 2
    val minPos = text.length / 4
    val maxPos = (text.length * 3) / 4
    var bestIndex = -1
    var bestDistance = Int.MAX_VALUE
    for (index in minPos..maxPos.coerceAtMost(text.lastIndex)) {
        if (text[index] in delimiters) {
            val distance = kotlin.math.abs(index - mid)
            if (distance < bestDistance) {
                bestDistance = distance
                bestIndex = index
            }
        }
    }
    return bestIndex
}

private val linkMarker = Regex("\\[\\[NT_LINK_(\\d+)_(START|END)\\]\\]")
private val linkPair = Regex("\\[\\[NT_LINK_(\\d+)_START\\]\\](.*?)\\[\\[NT_LINK_\\1_END\\]\\]", RegexOption.DOT_MATCHES_ALL)

/**
 * Whitespace as the server's link rules see it (Python str.isspace / Unicode regex \s). A JVM regex
 * \s is ASCII-only and once folded ideographic-space indentation into the text sent for
 * translation; Char.isWhitespace matches Python except for U+0085.
 */
private fun isLinkWhitespace(char: Char): Boolean = char.isWhitespace() || char == ''

internal data class LinkRepairPart(
    val literal: String = "",
    val segmentId: String? = null,
)

internal data class LinkRepairPlan(
    val parts: List<LinkRepairPart>,
    val segments: List<TranslationRequestItem>,
) {
    fun render(translatedById: Map<String, String>): String = buildString {
        for (part in parts) {
            if (part.segmentId != null) {
                append(translatedById.getValue(part.segmentId))
            } else {
                append(part.literal)
            }
        }
    }
}

internal fun buildLinkRepairPlan(segmentId: String, sourceText: String): LinkRepairPlan? {
    val markers = linkMarker.findAll(sourceText).toList()
    val pairs = linkPair.findAll(sourceText).toList()
    if (pairs.isEmpty() || pairs.size * 2 != markers.size) return null

    val parts = mutableListOf<LinkRepairPart>()
    val segments = mutableListOf<TranslationRequestItem>()
    var nextPartIndex = 0

    fun appendText(value: String) {
        if (value.isEmpty()) return
        val core = value.trim(::isLinkWhitespace)
        val leading = value.takeWhile(::isLinkWhitespace)
        val trailing = value.substring(leading.length + core.length)
        if (leading.isNotEmpty()) {
            parts += LinkRepairPart(literal = leading)
        }
        if (core.isNotEmpty()) {
            val partId = "$segmentId#link-repair-$nextPartIndex"
            nextPartIndex++
            parts += LinkRepairPart(segmentId = partId)
            segments += TranslationRequestItem(id = partId, text = core)
        }
        if (trailing.isNotEmpty()) {
            parts += LinkRepairPart(literal = trailing)
        }
    }

    var offset = 0
    for (pair in pairs) {
        val index = pair.groupValues[1]
        appendText(sourceText.substring(offset, pair.range.first))
        parts += LinkRepairPart(literal = "[[NT_LINK_${index}_START]]")
        appendText(pair.groupValues[2])
        parts += LinkRepairPart(literal = "[[NT_LINK_${index}_END]]")
        offset = pair.range.last + 1
    }
    appendText(sourceText.substring(offset))
    return LinkRepairPlan(parts = parts, segments = segments)
}

internal fun linkBoundariesPreserved(source: String, translated: String): Boolean {
    val sourceMarkers = linkMarker.findAll(source).map { it.groupValues.drop(1) }.toList()
    if (sourceMarkers.isEmpty()) return true
    if (linkMarker.findAll(translated).map { it.groupValues.drop(1) }.toList() != sourceMarkers) return false
    val sourcePairs = linkPair.findAll(source).toList()
    val translatedPairs = linkPair.findAll(translated).toList()
    if (sourcePairs.size * 2 != sourceMarkers.size || translatedPairs.size != sourcePairs.size) return false
    return sourcePairs.zip(translatedPairs).all { (original, result) ->
        original.groupValues[1] == result.groupValues[1] &&
            (original.groupValues[2].all(::isLinkWhitespace) || !result.groupValues[2].all(::isLinkWhitespace))
    }
}
