package tw.luitl.noveltranslator.local

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tw.luitl.noveltranslator.network.TranslationApiException
import tw.luitl.noveltranslator.network.TranslationRequest
import tw.luitl.noveltranslator.network.TranslationResponse
import tw.luitl.noveltranslator.network.TranslationResponseItem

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
            val userMessage = localUserMessage(request)
            val maxTokens = llama.countTokens(userMessage) * 2 + 256
            repeat(2) { attempt ->
                val output = llama.generate(
                    localSystemPrompt(request.context?.contentType ?: "auto"),
                    userMessage,
                    LOCAL_TRANSLATION_GRAMMAR,
                    maxTokens,
                )
                try {
                    val translations = parseLocalTranslations(output, request)
                    return@withLock TranslationResponse(
                        translations = translations,
                        model = File(model.path).name,
                        cacheNamespace = localCacheNamespace(model),
                    )
                } catch (error: IllegalArgumentException) {
                    if (attempt == 1) throw TranslationApiException("本地模型回傳的翻譯格式不正確", error)
                }
            }
            error("Translation retry exhausted")
        } catch (error: CancellationException) {
            throw error
        } catch (error: TranslationApiException) {
            throw error
        } catch (error: Exception) {
            throw TranslationApiException("本地模型翻譯失敗：${error.message}", error)
        }
    }
}

@Serializable
private data class LocalOutput(val translations: List<LocalOutputItem>)

@Serializable
private data class LocalOutputItem(val id: String, val text: String)

internal fun parseLocalTranslations(output: String, request: TranslationRequest): List<TranslationResponseItem> {
    val items = Json.decodeFromString<LocalOutput>(output).translations
    val sources = request.items.associateBy { it.id }
    require(items.size == sources.size && items.map { it.id }.toSet() == sources.keys) {
        "Translation ids do not match the request"
    }
    require(items.all { linkBoundariesPreserved(sources.getValue(it.id).text, it.text) }) {
        "Translation link boundaries do not match the source"
    }
    return items.map { TranslationResponseItem(it.id, it.text, cached = false) }
}

private val linkMarker = Regex("\\[\\[NT_LINK_(\\d+)_(START|END)\\]\\]")
private val linkPair = Regex("\\[\\[NT_LINK_(\\d+)_START\\]\\](.*?)\\[\\[NT_LINK_\\1_END\\]\\]", RegexOption.DOT_MATCHES_ALL)

internal fun linkBoundariesPreserved(source: String, translated: String): Boolean {
    val sourceMarkers = linkMarker.findAll(source).map { it.groupValues.drop(1) }.toList()
    if (sourceMarkers.isEmpty()) return true
    if (linkMarker.findAll(translated).map { it.groupValues.drop(1) }.toList() != sourceMarkers) return false
    val sourcePairs = linkPair.findAll(source).toList()
    val translatedPairs = linkPair.findAll(translated).toList()
    if (sourcePairs.size * 2 != sourceMarkers.size || translatedPairs.size != sourcePairs.size) return false
    return sourcePairs.zip(translatedPairs).all { (original, result) ->
        original.groupValues[1] == result.groupValues[1] &&
            (original.groupValues[2].isBlank() || result.groupValues[2].isNotBlank())
    }
}
