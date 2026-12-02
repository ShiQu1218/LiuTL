package tw.luitl.noveltranslator.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import tw.luitl.noveltranslator.translation.DEFAULT_TRANSLATION_MODEL
import tw.luitl.noveltranslator.translation.TranslationCacheMode
import tw.luitl.noveltranslator.translation.TranslationProvider

@Serializable
data class PrecedingContextItem(
    val source: String,
    val translation: String? = null,
)

@Serializable
data class TranslationRequest(
    val chapterKey: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val items: List<TranslationRequestItem>,
    val model: String = DEFAULT_TRANSLATION_MODEL,
    val provider: String = TranslationProvider.LOCAL_SERVER.wireName,
    val context: TranslationRequestContext? = null,
    val cacheMode: TranslationCacheMode? = null,
    val precedingContext: List<PrecedingContextItem>? = null,
)

/**
 * Metadata used by the server to isolate a novel or persistent document glossary.
 *
 * The server retains only a derived identity hash; arbitrary web pages remain in
 * its generic/session mode unless their title and content shape identify a scope.
 */
@Serializable
data class TranslationRequestContext(
    val contentType: String = "auto",
    val scopeId: String? = null,
    val sourceUrl: String? = null,
    val title: String? = null,
    val author: String? = null,
    val retention: String = "auto",
)

@Serializable
data class TranslationRequestItem(
    val id: String,
    val text: String,
)

@Serializable
data class TranslationResponse(
    val translations: List<TranslationResponseItem>,
    val model: String,
    val cacheNamespace: String,
)

@Serializable
data class TranslationResponseItem(
    val id: String,
    /** Null only when [error] is set: this item failed while the rest of the batch succeeded. */
    val text: String?,
    val cached: Boolean,
    val error: TranslationItemError? = null,
)

@Serializable
data class TranslationItemError(val code: String, val message: String)

@Serializable
private data class ApiErrorEnvelope(val error: ApiErrorBody)

@Serializable
private data class ApiErrorBody(val code: String, val message: String)

@Serializable
data class TranslationServerHealth(
    val cacheNamespace: String,
    val model: String? = null,
)

@Serializable
data class TranslationModelCatalog(
    val defaultModel: String,
    val models: List<TranslationModelInfo>,
)

@Serializable
data class TranslationModelInfo(
    val id: String,
    val cacheNamespace: String,
)

@Serializable
data class ProviderCredentialCatalog(
    val providers: List<ProviderCredentialStatus>,
)

@Serializable
data class ProviderCredentialStatus(
    val provider: String,
    val configured: Boolean,
)

@Serializable
private data class ProviderCredentialRequest(
    val apiKey: String,
)

class TranslationApiException(
    message: String,
    cause: Throwable? = null,
    val httpStatusCode: Int? = null,
    val apiErrorCode: String? = null,
    val isConnectionFailure: Boolean = false,
) : Exception(message, cause)

class InvalidServerUrlException(message: String) : IllegalArgumentException(message)

class TranslationApiClient(
    private val client: OkHttpClient,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    },
) {
    private val openAiCompatible = OpenAiCompatibleClient(client, json)

    suspend fun fetchModelCatalog(
        baseUrl: String,
        apiToken: String = "",
        provider: TranslationProvider = TranslationProvider.LOCAL_SERVER,
    ): TranslationModelCatalog = withContext(Dispatchers.IO) {
        if (provider == TranslationProvider.OPENAI_COMPATIBLE) {
            return@withContext openAiCompatible.fetchModelCatalog(baseUrl, apiToken)
        }
        val endpointBuilder = resolveEndpoint(baseUrl, "v1/models").newBuilder()
        if (provider.usesGatewayProvider) {
            endpointBuilder.addQueryParameter("provider", provider.wireName)
        }
        val endpoint = endpointBuilder.build()
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .get()
            .header("Accept", "application/json")
        addBearerToken(requestBuilder, apiToken)
        val call = client.newCall(requestBuilder.build())
        call.timeout().timeout(
            if (provider.usesGatewayProvider) 20 else 4,
            TimeUnit.SECONDS,
        )
        call.awaitForServer(endpoint).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw TranslationApiException("模型清單讀取失敗（HTTP ${response.code}）")
            }
            val catalog = runCatching {
                json.decodeFromString(TranslationModelCatalog.serializer(), body)
            }.getOrElse {
                throw TranslationApiException("翻譯伺服器回傳的模型清單格式不正確")
            }
            validateModelCatalog(catalog)
            catalog
        }
    }

    suspend fun fetchProviderCredentialCatalog(
        baseUrl: String,
        apiToken: String,
    ): ProviderCredentialCatalog = withContext(Dispatchers.IO) {
        val endpoint = resolveEndpoint(baseUrl, "v1/providers")
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .get()
            .header("Accept", "application/json")
        addBearerToken(requestBuilder, apiToken)
        client.newCall(requestBuilder.build()).awaitForServer(endpoint).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw serverRequestError("讀取雲端 API 金鑰狀態失敗", response.code, body)
            }
            val catalog = runCatching {
                json.decodeFromString(ProviderCredentialCatalog.serializer(), body)
            }.getOrElse {
                throw TranslationApiException("翻譯伺服器回傳的雲端金鑰狀態格式不正確")
            }
            if (catalog.providers.any { status ->
                    TranslationProvider.entries.none { provider ->
                        provider.wireName == status.provider
                    }
                }
            ) {
                throw TranslationApiException("翻譯伺服器回傳未知的雲端服務")
            }
            catalog
        }
    }

    suspend fun isProviderCredentialConfigured(
        baseUrl: String,
        apiToken: String,
        provider: TranslationProvider,
    ): Boolean = fetchProviderCredentialCatalog(baseUrl, apiToken)
        .providers
        .firstOrNull { status -> status.provider == provider.wireName }
        ?.configured
        ?: false

    suspend fun saveProviderCredential(
        baseUrl: String,
        apiToken: String,
        provider: TranslationProvider,
        apiKey: String,
    ): ProviderCredentialStatus = withContext(Dispatchers.IO) {
        require(provider.usesCloudProvider) { "本機翻譯伺服器不需要雲端 API 金鑰" }
        require(apiKey.trim().isNotEmpty()) { "請輸入 ${provider.wireName} API 金鑰" }
        val endpoint = resolveEndpoint(baseUrl, "v1/providers/${provider.wireName}/credential")
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .put(
                json.encodeToString(
                    ProviderCredentialRequest.serializer(),
                    ProviderCredentialRequest(apiKey.trim()),
                ).toRequestBody(JSON_MEDIA_TYPE),
            )
            .header("Accept", "application/json")
        addBearerToken(requestBuilder, apiToken)
        client.newCall(requestBuilder.build()).awaitForServer(endpoint).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw serverRequestError("儲存雲端 API 金鑰失敗", response.code, body)
            }
            val status = runCatching {
                json.decodeFromString(ProviderCredentialStatus.serializer(), body)
            }.getOrElse {
                throw TranslationApiException("翻譯伺服器回傳的雲端金鑰狀態格式不正確")
            }
            if (status.provider != provider.wireName || !status.configured) {
                throw TranslationApiException("翻譯伺服器未確認雲端 API 金鑰")
            }
            status
        }
    }

    suspend fun fetchHealth(baseUrl: String): TranslationServerHealth = withContext(Dispatchers.IO) {
        val endpoint = resolveEndpoint(baseUrl, "health")
        val call = client.newCall(
            Request.Builder()
                .url(endpoint)
                .get()
                .header("Accept", "application/json")
                .build(),
        )
        call.timeout().timeout(4, TimeUnit.SECONDS)
        call.awaitForServer(endpoint).use { response ->
            if (!response.isSuccessful) {
                throw TranslationApiException("健康檢查失敗（HTTP ${response.code}）")
            }
            val body = response.body?.string().orEmpty()
            val health = runCatching {
                json.decodeFromString(TranslationServerHealth.serializer(), body)
            }.getOrElse {
                throw TranslationApiException("健康檢查缺少快取命名空間")
            }
            validateCacheNamespace(health.cacheNamespace)
            if (health.model != null &&
                (health.model.isBlank() || health.model.length > 256 || health.model != health.model.trim())
            ) {
                throw TranslationApiException("健康檢查回傳的模型名稱不正確")
            }
            health
        }
    }

    suspend fun translate(
        baseUrl: String,
        apiToken: String,
        payload: TranslationRequest,
    ): TranslationResponse = withContext(Dispatchers.IO) {
        require(payload.items.isNotEmpty()) { "翻譯批次不可為空" }
        require(payload.model.isNotBlank() && payload.model.length <= 256) {
            "翻譯模型名稱必須有效"
        }
        val requestIds = payload.items.map(TranslationRequestItem::id)
        require(
            requestIds.size == requestIds.toSet().size &&
                requestIds.all { it.isNotBlank() && it.length <= 256 },
        ) { "翻譯批次的段落 ID 必須有效且不可重複" }

        if (payload.provider == TranslationProvider.OPENAI_COMPATIBLE.wireName) {
            return@withContext openAiCompatible.translate(baseUrl, apiToken, payload)
                .also { validateResponse(payload, it) }
        }

        val endpoint = resolveEndpoint(baseUrl, "v1/translate")
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(
                json.encodeToString(TranslationRequest.serializer(), payload)
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .header("Accept", "application/json")

        addBearerToken(requestBuilder, apiToken)

        client.newCall(requestBuilder.build()).awaitForServer(endpoint).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val apiError = runCatching {
                    json.decodeFromString(ApiErrorEnvelope.serializer(), body).error
                }.getOrNull()
                val statusHint = when (response.code) {
                    401 -> "Token 驗證失敗"
                    413 -> "翻譯批次超過伺服器限制"
                    503 -> "${providerDisplayName(payload.provider)}目前未就緒"
                    504 -> translationTimeoutStatusHint(payload.provider)
                    else -> "翻譯請求失敗"
                }
                val errorCode = apiError?.code?.takeIf(String::isNotBlank)
                val detail = apiError?.message?.takeIf(String::isNotBlank)
                val normalizedErrorCode = when {
                    errorCode != null -> errorCode
                    isContextUnsupported(response.code, body, payload) &&
                        isPrecedingContextUnsupported(response.code, body, payload) ->
                        "context_and_preceding_context_unsupported"
                    isPrecedingContextUnsupported(response.code, body, payload) ->
                        "preceding_context_unsupported"
                    isContextUnsupported(response.code, body, payload) ->
                        "context_unsupported"
                    else -> null
                }
                throw TranslationApiException(
                    "$statusHint（HTTP ${response.code}" +
                        (normalizedErrorCode?.let { "/$it" } ?: "") + ")" +
                        (detail?.let { "：${it.take(240)}" } ?: ""),
                    httpStatusCode = response.code,
                    apiErrorCode = normalizedErrorCode,
                )
            }

            val decoded = runCatching {
                json.decodeFromString(TranslationResponse.serializer(), body)
            }.getOrElse {
                throw TranslationApiException("翻譯伺服器回傳的 JSON 格式不正確")
            }
            validateResponse(payload, decoded)
            decoded
        }
    }

    private fun serverRequestError(
        operation: String,
        responseCode: Int,
        body: String,
    ): TranslationApiException {
        val apiError = runCatching {
            json.decodeFromString(ApiErrorEnvelope.serializer(), body).error
        }.getOrNull()
        val errorCode = apiError?.code?.takeIf(String::isNotBlank)
        val detail = apiError?.message?.takeIf(String::isNotBlank)
        return TranslationApiException(
            "$operation（HTTP $responseCode" +
                (errorCode?.let { "/$it" } ?: "") + ")" +
                (detail?.let { "：${it.take(240)}" } ?: ""),
            httpStatusCode = responseCode,
            apiErrorCode = errorCode,
        )
    }

    private fun isContextUnsupported(
        responseCode: Int,
        body: String,
        payload: TranslationRequest,
    ): Boolean = responseCode == 422 &&
        payload.context != null &&
        body.contains("\"context\"") &&
        (body.contains("extra_forbidden") || body.contains("value_error.extra"))

    private fun isPrecedingContextUnsupported(
        responseCode: Int,
        body: String,
        payload: TranslationRequest,
    ): Boolean = responseCode == 422 &&
        !payload.precedingContext.isNullOrEmpty() &&
        body.contains("\"precedingContext\"") &&
        (body.contains("extra_forbidden") || body.contains("value_error.extra"))

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun validateResponse(
            request: TranslationRequest,
            response: TranslationResponse,
        ) {
            val requestedIds = request.items.map { it.id }
            val returnedIds = response.translations.map { it.id }
            if (requestedIds.size != requestedIds.toSet().size ||
                returnedIds.size != requestedIds.size ||
                returnedIds.size != returnedIds.toSet().size ||
                returnedIds.toSet() != requestedIds.toSet()
            ) {
                throw TranslationApiException("翻譯伺服器回傳的段落 ID 與請求不一致")
            }
            if (response.translations.any { item ->
                    if (item.error != null) item.text != null else item.text.isNullOrBlank()
                }
            ) {
                throw TranslationApiException("翻譯伺服器回傳空白譯文")
            }
            if (response.model.isBlank()) {
                throw TranslationApiException("翻譯伺服器未回傳模型名稱")
            }
            if (response.model != request.model) {
                throw TranslationApiException("翻譯伺服器使用的模型與請求不一致")
            }
            validateCacheNamespace(response.cacheNamespace)
        }

        internal fun validateModelCatalog(catalog: TranslationModelCatalog) {
            if (catalog.defaultModel.isBlank() ||
                catalog.defaultModel.length > 256 ||
                catalog.defaultModel != catalog.defaultModel.trim()
            ) {
                throw TranslationApiException("翻譯伺服器的預設模型名稱不正確")
            }
            val ids = catalog.models.map(TranslationModelInfo::id)
            if (catalog.defaultModel !in ids ||
                ids.size != ids.toSet().size ||
                ids.any { it.isBlank() || it.length > 256 || it != it.trim() }
            ) {
                throw TranslationApiException("翻譯伺服器的模型清單含有無效或重複項目")
            }
            catalog.models.forEach { validateCacheNamespace(it.cacheNamespace) }
        }

        private fun validateCacheNamespace(value: String) {
            if (!value.matches(Regex("^sha256:[0-9a-f]{64}$"))) {
                throw TranslationApiException("翻譯伺服器回傳的快取命名空間格式不正確")
            }
        }
    }
}

private fun addBearerToken(requestBuilder: Request.Builder, apiToken: String) {
    apiToken.trim().takeIf(String::isNotEmpty)?.let { token ->
        requestBuilder.header("Authorization", "Bearer $token")
    }
}

private fun translationTimeoutStatusHint(provider: String): String = when (provider) {
    TranslationProvider.GEMINI.wireName -> "Gemini API 翻譯逾時"
    TranslationProvider.OPENAI.wireName -> "OpenAI GPT API 翻譯逾時"
    TranslationProvider.GROK.wireName -> "xAI Grok API 翻譯逾時"
    TranslationProvider.OPENROUTER.wireName -> "OpenRouter API 翻譯逾時"
    TranslationProvider.CHATGPT_WEB.wireName -> "ChatGPT Web 翻譯逾時"
    TranslationProvider.OPENAI_COMPATIBLE.wireName -> "OpenAI 相容 API 翻譯逾時"
    else -> "本機翻譯伺服器逾時"
}

private fun providerDisplayName(wireName: String): String =
    TranslationProvider.entries.firstOrNull { it.wireName == wireName }?.displayName ?: "翻譯服務"

private fun resolveEndpoint(baseUrl: String, relativePath: String): HttpUrl {
    val parsed = baseUrl.trim().toHttpUrlOrNull()
        ?: throw InvalidServerUrlException(
            if (baseUrl.isBlank()) {
                "尚未設定翻譯伺服器 URL；請輸入翻譯主機的 Tailscale Serve HTTPS 位址"
            } else {
                "翻譯伺服器網址格式不正確；請輸入完整的 HTTP 或 HTTPS API URL"
            },
        )
    return parsed.resolve(relativePath)
        ?: throw InvalidServerUrlException("翻譯伺服器網址無法組成 API 路徑")
}

private suspend fun Call.awaitForServer(endpoint: HttpUrl): Response = try {
    await()
} catch (error: IOException) {
    throw describeConnectionFailure(endpoint, error)
}

internal fun describeConnectionFailure(
    endpoint: HttpUrl,
    error: IOException,
): TranslationApiException {
    val serverUrl = endpoint.newBuilder()
        .username("")
        .password("")
        .encodedPath("/")
        .query(null)
        .fragment(null)
        .build()
        .toString()
    val reason = when (error) {
        is SocketTimeoutException -> "連線逾時"
        is UnknownHostException -> "找不到主機"
        is NoRouteToHostException -> "Tailscale／網路沒有通往該主機的路由"
        is ConnectException -> "連線遭拒"
        else -> "網路連線失敗"
    }
    return TranslationApiException(
        "$reason：$serverUrl 請確認手機 Tailscale 已連線、MagicDNS 主機名稱正確，" +
            "且翻譯主機的 Tailscale Serve 正在將 HTTPS 轉送至 loopback API；" +
            "目標連線埠為 TCP ${endpoint.port}。",
        error,
        isConnectionFailure = true,
    )
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isCancelled) return
                continuation.resumeWithException(error)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response)
                } else {
                    response.close()
                }
            }
        },
    )
}
