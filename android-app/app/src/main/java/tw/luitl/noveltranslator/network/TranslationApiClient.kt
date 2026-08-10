package tw.luitl.noveltranslator.network

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import tw.luitl.noveltranslator.translation.DEFAULT_TRANSLATION_MODEL

@Serializable
data class TranslationRequest(
    val chapterKey: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val items: List<TranslationRequestItem>,
    val model: String = DEFAULT_TRANSLATION_MODEL,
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
    val text: String,
    val cached: Boolean,
)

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

class TranslationApiException(message: String) : Exception(message)

class TranslationApiClient(
    private val client: OkHttpClient,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    },
) {
    suspend fun fetchModelCatalog(baseUrl: String): TranslationModelCatalog {
        val endpoint = baseUrl.toHttpUrl().resolve("v1/models")
            ?: throw IllegalArgumentException("伺服器網址格式不正確")
        val call = client.newCall(
            Request.Builder()
                .url(endpoint)
                .get()
                .header("Accept", "application/json")
                .build(),
        )
        call.timeout().timeout(4, TimeUnit.SECONDS)
        return call.await().use { response ->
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

    suspend fun fetchHealth(baseUrl: String): TranslationServerHealth {
        val endpoint = baseUrl.toHttpUrl().resolve("health")
            ?: throw IllegalArgumentException("伺服器網址格式不正確")
        val call = client.newCall(
            Request.Builder()
                .url(endpoint)
                .get()
                .header("Accept", "application/json")
                .build(),
        )
        call.timeout().timeout(4, TimeUnit.SECONDS)
        return call.await().use { response ->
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

    suspend fun fetchCacheNamespace(baseUrl: String): String =
        fetchHealth(baseUrl).cacheNamespace

    suspend fun translate(
        baseUrl: String,
        apiToken: String,
        payload: TranslationRequest,
    ): TranslationResponse {
        require(payload.items.isNotEmpty()) { "翻譯批次不可為空" }
        require(payload.model.isNotBlank() && payload.model.length <= 256) {
            "翻譯模型名稱必須有效"
        }
        val requestIds = payload.items.map(TranslationRequestItem::id)
        require(
            requestIds.size == requestIds.toSet().size &&
                requestIds.all { it.isNotBlank() && it.length <= 256 },
        ) { "翻譯批次的段落 ID 必須有效且不可重複" }

        val endpoint = baseUrl.toHttpUrl().resolve("v1/translate")
            ?: throw IllegalArgumentException("伺服器網址格式不正確")
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(
                json.encodeToString(TranslationRequest.serializer(), payload)
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .header("Accept", "application/json")

        apiToken.trim().takeIf(String::isNotEmpty)?.let { token ->
            requestBuilder.header("Authorization", "Bearer $token")
        }

        return client.newCall(requestBuilder.build()).await().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val apiError = runCatching {
                    json.decodeFromString(ApiErrorEnvelope.serializer(), body).error
                }.getOrNull()
                val statusHint = when (response.code) {
                    401 -> "Token 驗證失敗"
                    413 -> "翻譯批次超過伺服器限制"
                    503 -> "本地 LLM 目前未就緒"
                    504 -> "本地 LLM 翻譯逾時"
                    else -> "翻譯請求失敗"
                }
                val errorCode = apiError?.code?.takeIf(String::isNotBlank)
                val detail = apiError?.message?.takeIf(String::isNotBlank)
                throw TranslationApiException(
                    "$statusHint（HTTP ${response.code}" +
                        (errorCode?.let { "/$it" } ?: "") + ")" +
                        (detail?.let { "：${it.take(240)}" } ?: ""),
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
            if (response.translations.any { it.text.isBlank() }) {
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

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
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
