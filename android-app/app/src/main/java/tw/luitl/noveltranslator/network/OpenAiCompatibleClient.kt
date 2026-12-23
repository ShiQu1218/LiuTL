package tw.luitl.noveltranslator.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import tw.luitl.noveltranslator.local.localSystemPrompt
import tw.luitl.noveltranslator.local.localUserMessage
import tw.luitl.noveltranslator.local.resolveLocalContentType

/** Output budget for reasoning models, which spend tokens in reasoning_content first. */
internal const val OPENAI_COMPATIBLE_MAX_TOKENS = 32768

/** Billed calls per original batch across split retries; mirrors the server's MAX_CLOUD_CALLS_PER_BATCH. */
internal const val OPENAI_COMPATIBLE_MAX_CALLS_PER_BATCH = 8
private const val OPENAI_COMPATIBLE_PROMPT_VERSION = "2"
private const val MODEL_LIST_TIMEOUT_SECONDS = 20L
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val SPLITTABLE_ERROR_CODES = setOf("invalid_model_response", "incomplete_model_response")

// Auth (403 maps to 401), no balance, wrong endpoint, rate limit.
private val BATCH_WIDE_HTTP_STATUS_CODES = setOf(401, 402, 404, 429)

/**
 * Errors that would fail every later call of the batch too. The phone's own read timeout also
 * counts: unlike the server's cloud path there is no request deadline here, so each further
 * call could wait minutes. A gateway 504/524 can be one long part, so it does not.
 */
internal fun TranslationApiException.isBatchWide(): Boolean =
    isConnectionFailure ||
        cause is InterruptedIOException ||
        httpStatusCode in BATCH_WIDE_HTTP_STATUS_CODES ||
        apiErrorCode == "retry_budget_exhausted"

/**
 * Calls an OpenAI-compatible endpoint directly from the phone, porting the LiuTL server's
 * LM Studio request, prompt and response parsing (server/app/lm_studio.py).
 */
internal class OpenAiCompatibleClient(
    private val client: OkHttpClient,
    private val json: Json,
) {
    suspend fun fetchModelCatalog(baseUrl: String, apiKey: String): TranslationModelCatalog {
        val root = openAiApiRoot(baseUrl)
        val body = execute(root, "models", apiKey, null)
        val ids = runCatching {
            json.parseToJsonElement(body).jsonObject.getValue("data").jsonArray
                .mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull?.trim() }
                .filter { it.isNotEmpty() && it.length <= 256 }
                .distinct()
        }.getOrElse { throw TranslationApiException("API 回傳的模型清單格式不正確") }
        val default = if ("default" in ids || ids.isEmpty()) "default" else ids.first()
        val models = (listOf(default) + ids).distinct()
        return TranslationModelCatalog(
            defaultModel = default,
            models = models.map { TranslationModelInfo(it, openAiCacheNamespace(root, it)) },
        )
    }

    suspend fun translate(
        baseUrl: String,
        apiKey: String,
        payload: TranslationRequest,
    ): TranslationResponse {
        val root = openAiApiRoot(baseUrl)
        val result = SplitResult()
        translateSplitting(root, apiKey, payload, payload.items, SplitState(), result)
        // Like the server's PartialBatchTranslator: fail as a whole only when nothing was translated.
        if (result.translations.isEmpty()) result.failures.values.firstOrNull()?.let { throw it }
        return TranslationResponse(
            translations = payload.items.map { item ->
                val failure = result.failures[item.id]
                TranslationResponseItem(
                    id = item.id,
                    text = result.translations[item.id],
                    cached = false,
                    error = failure?.let {
                        TranslationItemError(it.apiErrorCode ?: "openai_compatible_error", it.message.orEmpty())
                    },
                )
            },
            model = payload.model,
            cacheNamespace = openAiCacheNamespace(root, payload.model),
        )
    }

    /**
     * Halves a batch when output is incomplete or malformed, like the server's
     * PartialBatchTranslator: a part that still fails becomes per-segment failures, so the
     * segments already translated (and billed) are kept.
     */
    private suspend fun translateSplitting(
        root: HttpUrl,
        apiKey: String,
        payload: TranslationRequest,
        items: List<TranslationRequestItem>,
        state: SplitState,
        result: SplitResult,
    ) {
        val error = try {
            state.consume()
            result.translations += translateOnce(root, apiKey, payload.copy(items = items))
            return
        } catch (error: TranslationApiException) {
            error
        }
        if (items.size > 1 && error.apiErrorCode in SPLITTABLE_ERROR_CODES) {
            val middle = (items.size + 1) / 2
            translateSplitting(root, apiKey, payload, items.subList(0, middle), state, result)
            translateSplitting(root, apiKey, payload, items.subList(middle, items.size), state, result)
            return
        }
        // Like the server's aborting_codes: only errors that would fail every later call too
        // stop the batch; others (gateway 5xx, 400, 413) fail just this part.
        if (error.isBatchWide()) state.abort = error
        items.forEach { result.failures[it.id] = error }
    }

    private class SplitResult {
        val translations = mutableMapOf<String, String>()
        val failures = linkedMapOf<String, TranslationApiException>()
    }

    /** Shared across one batch's split recursion on purpose. */
    private class SplitState(private var remaining: Int = OPENAI_COMPATIBLE_MAX_CALLS_PER_BATCH) {
        var abort: TranslationApiException? = null

        fun consume() {
            abort?.let { throw it }
            if (remaining <= 0) {
                throw TranslationApiException(
                    "模型持續回傳無法使用的內容，已達重試上限",
                    httpStatusCode = 502,
                    apiErrorCode = "retry_budget_exhausted",
                )
            }
            remaining--
        }
    }

    private suspend fun translateOnce(
        root: HttpUrl,
        apiKey: String,
        payload: TranslationRequest,
    ): Map<String, String> {
        val content = execute(root, "chat/completions", apiKey, chatCompletionRequest(payload).toString()) {
            readChatCompletion(it, json)
        }
        return parseOpenAiTranslations(content, payload.items.associate { it.id to it.text })
    }

    private suspend fun execute(
        root: HttpUrl,
        path: String,
        apiKey: String,
        postBody: String?,
        readBody: suspend (Response) -> String = { it.body?.string().orEmpty() },
    ): String {
        val endpoint = root.newBuilder().addPathSegments(path).build()
        val builder = Request.Builder().url(endpoint)
            .header("Accept", if (postBody == null) "application/json" else "text/event-stream, application/json")
        apiKey.trim().takeIf(String::isNotEmpty)?.let { builder.header("Authorization", "Bearer $it") }
        if (postBody != null) builder.post(postBody.toRequestBody(JSON_MEDIA_TYPE))
        val response = try {
            client.newCall(builder.build())
                .apply { if (postBody == null) timeout().timeout(MODEL_LIST_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
                .await()
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            throw describeOpenAiConnectionFailure(root, error)
        }
        response.use {
            if (!it.isSuccessful) throw openAiHttpError(it.code, endpoint)
            return try {
                readBody(it)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                throw describeOpenAiConnectionFailure(root, error)
            }
        }
    }
}

/** Accepts the base URL with or without the /v1 suffix and trailing slash. */
internal fun openAiApiRoot(baseUrl: String): HttpUrl {
    val parsed = baseUrl.trim().toHttpUrlOrNull()
        ?: throw InvalidServerUrlException("API Base URL 格式不正確；請輸入例如 https://example.com/v1")
    val segments = parsed.pathSegments.filter(String::isNotEmpty)
    val withV1 = if (segments.lastOrNull() == "v1") segments else segments + "v1"
    return parsed.newBuilder().encodedPath("/").apply { withV1.forEach(::addPathSegment) }.build()
}

internal fun openAiCacheNamespace(root: HttpUrl, model: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("openai_compatible\n$root\n$model\n$OPENAI_COMPATIBLE_PROMPT_VERSION".toByteArray())
    return "sha256:" + digest.joinToString("") { "%02x".format(it) }
}

internal fun chatCompletionRequest(payload: TranslationRequest): JsonObject = buildJsonObject {
    put("model", payload.model)
    put("temperature", 0.1)
    put("max_tokens", OPENAI_COMPATIBLE_MAX_TOKENS)
    // Streaming keeps bytes flowing so proxies such as Cloudflare (100 s idle limit) do not
    // cut off slow reasoning models.
    put("stream", true)
    putJsonObject("response_format") {
        put("type", "json_schema")
        putJsonObject("json_schema") {
            put("name", "translation_response")
            put("strict", true)
            put("schema", TRANSLATION_RESPONSE_SCHEMA)
        }
    }
    putJsonArray("messages") {
        add(buildJsonObject {
            put("role", "system")
            put(
                "content",
                localSystemPrompt(
                    resolveLocalContentType(payload.context),
                    payload.precedingContext,
                    targetLanguage = payload.targetLanguage,
                ),
            )
        })
        add(buildJsonObject {
            put("role", "user")
            put("content", localUserMessage(payload))
        })
    }
}

private val TRANSLATION_RESPONSE_SCHEMA: JsonElement = Json.parseToJsonElement(
    """{"type":"object","properties":{"translations":{"type":"array","items":{"type":"object",""" +
        """"properties":{"id":{"type":"string"},"text":{"type":"string"}},"required":["id","text"],""" +
        """"additionalProperties":false}}},"required":["translations"],"additionalProperties":false}""",
)

/**
 * Reads a streamed (SSE) chat completion, or a plain JSON one from servers that ignore
 * stream=true. Okio decodes each complete line as UTF-8, so multi-byte characters split
 * across network chunks are never decoded piecemeal.
 */
internal suspend fun readChatCompletion(response: Response, json: Json): String {
    val body = response.body ?: throw invalidResponse("API 回應沒有內容")
    val isStream = body.contentType()?.subtype == "event-stream"
    if (!isStream) {
        val text = body.string()
        val parsed = runCatching { json.parseToJsonElement(text) }.getOrElse {
            throw invalidResponse("API 回傳非預期內容（不是 JSON 或串流）：${text.trim().take(120)}")
        }
        streamError(parsed)?.let { throw it }
        return extractMessageContent(parsed)
    }
    val source = body.source()
    val content = StringBuilder()
    var finishReason: String? = null
    while (true) {
        currentCoroutineContext().ensureActive()
        val line = source.readUtf8Line() ?: break
        if (!line.startsWith("data:")) continue
        val data = line.removePrefix("data:").trim()
        if (data == "[DONE]") break
        if (data.isEmpty()) continue
        val event = runCatching { json.parseToJsonElement(data) }.getOrElse {
            throw invalidResponse("API 串流含有非 JSON 資料：${data.take(120)}")
        }
        streamError(event)?.let { throw it }
        val choice = (event as? JsonObject)?.get("choices")?.let { it as? JsonArray }
            ?.firstOrNull() as? JsonObject ?: continue
        // reasoning_content deltas are ignored; only answer content is kept.
        ((choice["delta"] as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull
            ?.let(content::append)
        (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { finishReason = it }
    }
    return checkedContent(finishReason, content.toString())
}

private fun streamError(event: JsonElement): TranslationApiException? {
    val error = (event as? JsonObject)?.get("error") ?: return null
    val message = ((error as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull
        ?: (error as? JsonPrimitive)?.contentOrNull ?: error.toString()
    return TranslationApiException(
        "API 回報錯誤：${message.take(240)}",
        httpStatusCode = 502,
        apiErrorCode = "openai_compatible_upstream_error",
    )
}

/** Reads choices[0].message.content; reasoning_content is deliberately ignored. */
internal fun extractMessageContent(payload: JsonElement): String {
    val choice = runCatching { payload.jsonObject.getValue("choices").jsonArray[0].jsonObject }
        .getOrElse { throw invalidResponse("API 回應沒有助理內容") }
    val content = (choice["message"] as? JsonObject)?.get("content")
    val text = when (content) {
        is JsonPrimitive -> content.contentOrNull.orEmpty()
        is JsonArray -> content.joinToString("") {
            ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull.orEmpty()
        }
        else -> ""
    }
    return checkedContent((choice["finish_reason"] as? JsonPrimitive)?.contentOrNull, text)
}

private fun checkedContent(finishReason: String?, text: String): String {
    if (finishReason != "stop") {
        if (finishReason == "length") {
            throw TranslationApiException(
                "模型在完成翻譯前就達到輸出上限（推理模型可能把 token 用在思考上）",
                httpStatusCode = 502,
                apiErrorCode = "incomplete_model_response",
            )
        }
        throw invalidResponse("模型未正常結束回應（finish_reason=$finishReason）")
    }
    if (text.isBlank()) throw invalidResponse("模型回傳空白內容")
    return text
}

private fun invalidResponse(message: String) =
    TranslationApiException(message, httpStatusCode = 502, apiErrorCode = "invalid_model_response")

internal fun openAiHttpError(code: Int, endpoint: HttpUrl): TranslationApiException {
    val message = when (code) {
        401, 403 -> "API 金鑰不正確或沒有權限（HTTP $code）"
        404 -> "找不到 API 端點 $endpoint（HTTP 404）；請確認 Base URL 是 OpenAI 相容 API 的位址，例如 https://example.com/v1"
        408, 504 -> "API 翻譯逾時（HTTP $code）"
        429 -> "API 已達速率或額度上限（HTTP 429）"
        502, 503, 524 -> "API 閘道錯誤（HTTP $code）：上游模型節點可能逾時或忙碌；長段落可能超過節點的單次請求時限"
        else -> "API 請求失敗（HTTP $code）"
    }
    return TranslationApiException(
        message,
        httpStatusCode = if (code == 403) 401 else code,
        apiErrorCode = when (code) {
            404 -> "openai_compatible_not_found"
            502, 503, 524 -> "openai_compatible_upstream_error"
            else -> null
        },
    )
}

internal fun describeOpenAiConnectionFailure(root: HttpUrl, error: IOException): TranslationApiException =
    when (error) {
        is InterruptedIOException -> TranslationApiException(
            "API 翻譯逾時：$root 在時限內沒有回應；推理模型較慢，可重試或減少段落。",
            error,
            httpStatusCode = 504,
        )
        is UnknownHostException, is ConnectException -> TranslationApiException(
            "連不到 API：$root（${error::class.simpleName}）",
            error,
            isConnectionFailure = true,
        )
        else -> TranslationApiException("連線 API 失敗：$root", error, isConnectionFailure = true)
    }

// --- Port of server/app/lm_studio.py parse_translation_result (no term candidates). ---

private val THINK_BLOCK = Regex("<(think|analysis)>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val JSON_FENCE = Regex("```(?:json)?\\s*(.*?)```", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val TRANSLATION_KEYS = listOf("translations", "items", "results", "data")
private val TEXT_KEYS = listOf("text", "translation", "translatedText")

internal fun parseOpenAiTranslations(content: String, expected: Map<String, String>): Map<String, String> {
    val cleaned = THINK_BLOCK.replace(content, "").trim()
    val candidates = listOf(cleaned) + JSON_FENCE.findAll(cleaned).map { it.groupValues[1].trim() }
    val parsedValues = candidates.flatMap { candidate ->
        runCatching { listOf(Json.parseToJsonElement(candidate)) }.getOrElse {
            candidate.indices.filter { candidate[it] == '{' || candidate[it] == '[' }
                .mapNotNull { start -> decodeJsonPrefix(candidate, start) }
        }
    }
    for (value in parsedValues) {
        val translations = normaliseTranslationPayload(value) ?: continue
        if (translations.keys != expected.keys) continue
        val cleanedTranslations = translations.mapValues { (id, text) ->
            cleanTranslationText(text, expected.getValue(id))
        }
        if (cleanedTranslations.any { (id, text) -> expected.getValue(id).isNotBlank() && text.isBlank() }) continue
        return expected.keys.associateWith(cleanedTranslations::getValue)
    }
    parseLabelledTranslations(cleaned, expected)?.let { return it }
    throw invalidResponse("模型輸出缺少部分段落 ID 的翻譯")
}

/** Equivalent of json.JSONDecoder.raw_decode: parses the balanced value starting at [start]. */
private fun decodeJsonPrefix(text: String, start: Int): JsonElement? {
    var depth = 0
    var inString = false
    var escaped = false
    for (index in start until text.length) {
        val char = text[index]
        if (inString) {
            when {
                escaped -> escaped = false
                char == '\\' -> escaped = true
                char == '"' -> inString = false
            }
            continue
        }
        when (char) {
            '"' -> inString = true
            '{', '[' -> depth++
            '}', ']' -> {
                depth--
                if (depth == 0) {
                    return runCatching { Json.parseToJsonElement(text.substring(start, index + 1)) }.getOrNull()
                }
            }
        }
    }
    return null
}

private fun normaliseTranslationPayload(value: JsonElement): Map<String, String>? {
    if (value is JsonObject) {
        TRANSLATION_KEYS.firstOrNull { it in value }?.let { key ->
            normaliseTranslationValues(value.getValue(key))?.let { return it }
        }
        return stringMap(value)
    }
    return normaliseTranslationValues(value)
}

private fun normaliseTranslationValues(value: JsonElement): Map<String, String>? {
    if (value is JsonObject) {
        TRANSLATION_KEYS.firstOrNull { it in value }?.let { return normaliseTranslationValues(value.getValue(it)) }
        return stringMap(value)
    }
    if (value !is JsonArray) return null
    val translations = linkedMapOf<String, String>()
    for (item in value) {
        val id = ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val text = TEXT_KEYS.firstNotNullOfOrNull { key ->
            (item[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
        if (text == null || id in translations) return null
        translations[id] = text
    }
    return translations
}

private fun stringMap(value: JsonObject): Map<String, String>? {
    if (value.isEmpty()) return null
    return value.mapValues { (_, item) ->
        (item as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    }
}

private fun parseLabelledTranslations(content: String, expected: Map<String, String>): Map<String, String>? {
    if (expected.isEmpty()) return null
    val idPattern = expected.keys.sortedByDescending(String::length).joinToString("|") { Regex.escape(it) }
    val linePattern = Regex("^\\s*(?:[-*]\\s*)?[`\"']?(?<id>$idPattern)[`\"']?\\s*[:：=]\\s*(?<text>.+?)\\s*$")
    val translations = linkedMapOf<String, String>()
    for (line in content.lines()) {
        val match = linePattern.matchEntire(line) ?: continue
        val id = match.groups["id"]?.value ?: continue
        if (id in translations) return null
        var text = match.groups["text"]?.value?.trim() ?: continue
        if (text.length >= 2 && text.first() == text.last() && text.first() in "\"'") {
            text = text.substring(1, text.length - 1)
        }
        translations[id] = cleanTranslationText(text, expected.getValue(id))
    }
    if (translations.keys != expected.keys) return null
    if (translations.any { (id, text) -> expected.getValue(id).isNotBlank() && text.isBlank() }) return null
    return expected.keys.associateWith(translations::getValue)
}

private val LEADING_TRANSLATION_LABEL = Regex(
    "^\\s*(?:(?:以下(?:是|為)?\\s*)?(?:翻譯(?:結果|內容|文本)?|譯文)|translation|translated\\s+text)\\s*[:：]\\s*",
    RegexOption.IGNORE_CASE,
)
/** A source such as "Interpreter: Hello" legitimately translates to "翻譯：你好". */
private val SOURCE_LABEL = Regex("^\\s*[^\\n:：]{1,40}[:：]")
private val TRAILING_TRANSLATOR_NOTE = Regex(
    "(?:\\r?\\n)+\\s*(?:[（(【\\[]\\s*)?(?:譯者?註|翻譯註解|translator['’]?s\\s+note)\\s*[:：]",
    RegexOption.IGNORE_CASE,
)
private val TRANSLATION_FENCE = Regex(
    "^\\s*```(?:text|plaintext|markdown)?\\s*\\n?(.*?)\\n?```\\s*$",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

/** Removes unmistakable assistant framing while preserving ordinary translated prose. */
internal fun cleanTranslationText(translated: String, source: String): String {
    var text = translated
    val fenced = TRANSLATION_FENCE.matchEntire(text)
    if (fenced != null && TRANSLATION_FENCE.matchEntire(source) == null) text = fenced.groupValues[1]
    if (SOURCE_LABEL.find(source) == null) {
        text = LEADING_TRANSLATION_LABEL.find(text)?.takeIf { it.range.first == 0 }
            ?.let { text.removeRange(it.range) } ?: text
    }
    if (TRAILING_TRANSLATOR_NOTE.find(source) == null) {
        TRAILING_TRANSLATOR_NOTE.find(text)?.let { text = text.substring(0, it.range.first).trimEnd() }
    }
    return text
}
