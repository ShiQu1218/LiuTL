package tw.luitl.noveltranslator.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.network.TranslationApiException
import tw.luitl.noveltranslator.network.TranslationRequest
import tw.luitl.noveltranslator.network.TranslationRequestContext
import tw.luitl.noveltranslator.network.TranslationRequestItem

class LocalTranslatorTest {
    private val model = ActiveLocalModel("/models/test.gguf", "0123456789abcdef".repeat(4), useGpu = false)
    private val request = TranslationRequest("chapter", "ja", "zh-Hant-TW", listOf(TranslationRequestItem("a", "source")))

    @Test
    fun `missing model is distinct and never creates a native session`(): Unit = runBlocking {
        val translator = LlamaLocalTranslator(activeModel = { null }, session = { error("Unexpected native session") })
        val error = assertThrows(TranslationApiException::class.java) { runBlocking { translator.translate(request) } }
        assertEquals("local_model_missing", error.apiErrorCode)
        assertEquals("請先下載本地模型", error.message)
        assertThrows(TranslationApiException::class.java) { runBlocking { translator.cacheNamespace() } }
    }

    @Test
    fun `translation loads lazily and passes prompt grammar and token budget`() = runBlocking {
        val native = FakeNative()
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        assertEquals("on-device:0123456789abcdef:1", translator.cacheNamespace())
        assertTrue(native.loads.isEmpty())
        val response = translator.translate(request.copy(context = TranslationRequestContext(contentType = "novel")))
        assertEquals("test.gguf", response.model)
        assertEquals(translator.cacheNamespace(), response.cacheNamespace)
        assertFalse(response.translations.single().cached)
        assertEquals(localSystemPrompt("novel"), native.system)
        assertEquals(localUserMessage(request), native.user)
        assertEquals(LOCAL_TRANSLATION_GRAMMAR, native.grammar)
        assertEquals(276, native.maxTokens)
        translator.translate(request)
        assertEquals(listOf(0), native.loads)
    }

    @Test
    fun `GPU failure falls back once and survives model changes`() = runBlocking {
        val native = FakeNative().apply { failGpu = true }
        val llama = LlamaSession(native)
        var active = model.copy(useGpu = true)
        val translator = LlamaLocalTranslator(activeModel = { active }, session = { llama })
        translator.translate(request)
        translator.translate(request)
        assertEquals(listOf(99, 0), native.loads)
        assertNotNull(translator.gpuFallbackNotice)
        assertEquals("GPU 載入失敗，已改用 CPU", translator.takeNotice())
        assertEquals(null, translator.takeNotice())
        translator.translate(request)
        assertEquals(null, translator.takeNotice())
        active = model.copy(path = "/models/other.gguf", sha256 = "b".repeat(64))
        assertEquals("on-device:${"b".repeat(16)}:1", translator.cacheNamespace())
        translator.translate(request)
        assertEquals(listOf(99, 0, 0), native.loads)
    }

    @Test
    fun `invalid JSON and ids retry exactly once`() = runBlocking {
        val native = FakeNative().apply { outputs = listOf("invalid", valid) }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        translator.translate(request)
        assertEquals(2, native.generations)
        native.outputs = listOf("""{"translations":[{"id":"extra","text":"bad"}]}""")
        assertThrows(TranslationApiException::class.java) { runBlocking { translator.translate(request) } }
        assertEquals(4, native.generations)
    }

    @Test
    fun `load and generation failures are surfaced without output retries`() = runBlocking {
        val native = FakeNative().apply { failLoad = true }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        assertThrows(TranslationApiException::class.java) { runBlocking { translator.translate(request) } }
        assertEquals(0, native.generations)
        native.failLoad = false
        native.failGenerate = true
        assertThrows(TranslationApiException::class.java) { runBlocking { translator.translate(request) } }
        assertEquals(1, native.generations)
        native.failGenerate = false
        native.cancel = true
        assertThrows(CancellationException::class.java) { runBlocking { translator.translate(request) } }
        assertEquals(2, native.generations)
    }

    @Test
    fun `output requires exact unique ids and preserved links`() {
        listOf(
            """{"translations":[]}""",
            """{"translations":[{"id":"a","text":"x"},{"id":"a","text":"y"}]}""",
            """{"translations":[{"id":"extra","text":"x"}]}""",
            """{"translations":[{"id":"a","text":1}]}""",
        ).forEach { output ->
            assertThrows(IllegalArgumentException::class.java) { parseLocalTranslations(output, request) }
        }
        val linked = request.copy(items = listOf(TranslationRequestItem("a", "[[NT_LINK_1_START]]link[[NT_LINK_1_END]]")))
        assertThrows(IllegalArgumentException::class.java) { parseLocalTranslations(FakeNative().valid, linked) }
        val source = "[[NT_LINK_1_START]]link[[NT_LINK_1_END]]"
        assertTrue(linkBoundariesPreserved(source, "[[NT_LINK_1_START]]translated[[NT_LINK_1_END]]"))
        assertFalse(linkBoundariesPreserved(source, "[[NT_LINK_1_START]] \n[[NT_LINK_1_END]]"))
        assertFalse(linkBoundariesPreserved(source, "[[NT_LINK_1_END]]text[[NT_LINK_1_START]]"))
        assertFalse(linkBoundariesPreserved(source, source + source))
        assertFalse(linkBoundariesPreserved("[[NT_LINK_1_START]]broken", source))
        assertTrue(linkBoundariesPreserved("[[NT_LINK_1_START]][[NT_LINK_1_END]]", source))
        assertTrue(linkBoundariesPreserved("plain", "plain"))
    }

    private class FakeNative : LlamaNativeApi {
        val valid = """{"translations":[{"id":"a","text":"translated"}]}"""
        var outputs = listOf(valid)
        val loads = mutableListOf<Int>()
        var failGpu = false
        var failLoad = false
        var failGenerate = false
        var cancel = false
        var generations = 0
        var system = ""
        var user = ""
        var grammar = ""
        var maxTokens = 0
        override fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nGpuLayers: Int): Long {
            loads += nGpuLayers
            check(!failLoad && !(failGpu && nGpuLayers > 0)) { "Model load failed" }
            return 1L
        }
        override fun nativeFree(handle: Long) = Unit
        override fun nativeGenerate(handle: Long, systemPrompt: String, userMessage: String, grammar: String, maxTokens: Int): String {
            generations++
            if (cancel) throw CancellationException("Cancelled")
            check(!failGenerate) { "Generation failed" }
            system = systemPrompt
            user = userMessage
            this.grammar = grammar
            this.maxTokens = maxTokens
            val output = outputs.first()
            if (outputs.size > 1) outputs = outputs.drop(1)
            return output
        }
        override fun nativeCancel(handle: Long) = Unit
        override fun nativeResetCancel(handle: Long) = Unit
        override fun nativeLastStats(handle: Long) = DoubleArray(4)
        override fun nativeCountTokens(handle: Long, text: String) = 10
    }
}
