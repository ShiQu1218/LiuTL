package tw.luitl.noveltranslator.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.luitl.noveltranslator.network.PrecedingContextItem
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
        assertEquals("on-device:0123456789abcdef:$LOCAL_PROMPT_VERSION", translator.cacheNamespace())
        assertTrue(native.loads.isEmpty())
        val response = translator.translate(request.copy(context = TranslationRequestContext(contentType = "novel")))
        assertEquals("test.gguf", response.model)
        assertEquals(translator.cacheNamespace(), response.cacheNamespace)
        assertFalse(response.translations.single().cached)
        assertEquals(localSystemPrompt("novel", targetLanguage = "zh-Hant-TW"), native.system)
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
        assertEquals("on-device:${"b".repeat(16)}:$LOCAL_PROMPT_VERSION", translator.cacheNamespace())
        translator.translate(request)
        assertEquals(listOf(99, 0, 0), native.loads)
    }

    @Test
    fun `single item wrong id fails without useless identical retry`() = runBlocking {
        val native = FakeNative().apply {
            outputs = listOf("""{"translations":[{"id":"extra","text":"bad"}]}""")
        }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        assertThrows(TranslationApiException::class.java) { runBlocking { translator.translate(request) } }
        assertEquals(1, native.generations)
    }

    @Test
    fun `auto content type with novel title uses novel system prompt`() = runBlocking {
        val native = FakeNative()
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        translator.translate(
            request.copy(
                context = TranslationRequestContext(contentType = "auto", title = "Starlight — Chapter 3"),
            ),
        )
        assertEquals(localSystemPrompt("novel", targetLanguage = "zh-Hant-TW"), native.system)
    }

    @Test
    fun `partial salvage keeps valid items and retries only missing or broken ones`() = runBlocking {
        val multiRequest = TranslationRequest(
            "chapter", "ja", "zh-Hant-TW",
            listOf(
                TranslationRequestItem("a", "first"),
                TranslationRequestItem("b", "second"),
                TranslationRequestItem("c", "third"),
            ),
        )
        val native = FakeNative().apply {
            outputs = listOf(
                """{"translations":[{"id":"a","text":"第一"},{"id":"c","text":"第三"}]}""",
                """{"translations":[{"id":"b","text":"第二"}]}""",
            )
        }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        val response = translator.translate(multiRequest)
        assertEquals(2, native.generations)
        assertEquals(listOf("a" to "第一", "b" to "第二", "c" to "第三"), response.translations.map { it.id to it.text })
    }

    @Test
    fun `complete multi-item failure splits batch in half recursively`() = runBlocking {
        val multiRequest = TranslationRequest(
            "chapter", "ja", "zh-Hant-TW",
            listOf(
                TranslationRequestItem("a", "first"),
                TranslationRequestItem("b", "second"),
            ),
        )
        val native = FakeNative().apply {
            outputs = listOf(
                """{"translations":[{"id":"wrong","text":"bad"}]}""",
                """{"translations":[{"id":"a","text":"第一"}]}""",
                """{"translations":[{"id":"b","text":"第二"}]}""",
            )
        }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        val response = translator.translate(multiRequest)
        assertEquals(3, native.generations)
        assertEquals(listOf("a" to "第一", "b" to "第二"), response.translations.map { it.id to it.text })
    }

    @Test
    fun `broken link boundaries trigger deterministic link repair fallback`() = runBlocking {
        val linkedRequest = TranslationRequest(
            "chapter", "ja", "zh-Hant-TW",
            listOf(
                TranslationRequestItem(
                    "a",
                    "Read [[NT_LINK_0_START]]next chapter[[NT_LINK_0_END]] now.",
                ),
            ),
        )
        val native = FakeNative().apply {
            outputs = listOf(
                """{"translations":[{"id":"a","text":"現在閱讀下一章。"}]}""",
                """{"translations":[{"id":"a#link-repair-0","text":"閱讀"},{"id":"a#link-repair-1","text":"下一章"},{"id":"a#link-repair-2","text":"現在。"}]}""",
            )
        }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        val response = translator.translate(linkedRequest)
        assertEquals(2, native.generations)
        assertEquals(
            "閱讀 [[NT_LINK_0_START]]下一章[[NT_LINK_0_END]] 現在。",
            response.translations.single().text,
        )
    }

    @Test
    fun `context overflow automatically splits multi-item batch and caps maxTokens`() = runBlocking {
        val multiRequest = TranslationRequest(
            "chapter", "ja", "zh-Hant-TW",
            listOf(
                TranslationRequestItem("a", "first"),
                TranslationRequestItem("b", "second"),
            ),
        )
        val native = FakeNative().apply {
            tokenCounter = { text ->
                if (text.contains("\"a\"") && text.contains("\"b\"")) 2200 else 300
            }
            outputs = listOf(
                """{"translations":[{"id":"a","text":"第一"}]}""",
                """{"translations":[{"id":"b","text":"第二"}]}""",
            )
        }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        val response = translator.translate(multiRequest)
        assertEquals(2, native.generations)
        assertEquals(listOf("a" to "第一", "b" to "第二"), response.translations.map { it.id to it.text })
        assertTrue(native.maxTokens <= LOCAL_CONTEXT_SIZE)
    }

    @Test
    fun `maxTokens keeps safety margin for chat template tokens`() = runBlocking {
        val native = FakeNative().apply { tokenCounter = { 1500 } }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        translator.translate(request)
        // 4096 context - 3000 counted prompt tokens - 128 safety margin.
        assertEquals(968, native.maxTokens)
    }

    @Test
    fun `context overflow drops preceding context before splitting single item`() = runBlocking {
        val withContext = request.copy(
            precedingContext = listOf(PrecedingContextItem("prev", "前文")),
        )
        val native = FakeNative().apply {
            tokenCounter = { text ->
                if (text.contains("Preceding context")) 3800 else 200
            }
            outputs = listOf("""{"translations":[{"id":"a","text":"譯文"}]}""")
        }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        val response = translator.translate(withContext)
        assertEquals(1, native.generations)
        assertFalse(native.system.contains("Preceding context"))
        assertEquals("譯文", response.translations.single().text)
    }

    @Test
    fun `oversized single paragraph is split into chunks to stay within context window`() = runBlocking {
        val longText = "First sentence here。\nSecond sentence here。"
        val longRequest = TranslationRequest(
            "chapter", "ja", "zh-Hant-TW",
            listOf(TranslationRequestItem("a", longText)),
        )
        val native = FakeNative().apply {
            tokenCounter = { text ->
                if (text.contains("First sentence") && text.contains("Second sentence")) 3900 else 200
            }
            outputs = listOf(
                """{"translations":[{"id":"a#chunk-0","text":"第一句。"}]}""",
                """{"translations":[{"id":"a#chunk-1","text":"第二句。"}]}""",
            )
        }
        val llama = LlamaSession(native)
        val translator = LlamaLocalTranslator(activeModel = { model }, session = { llama })
        val response = translator.translate(longRequest)
        assertEquals(2, native.generations)
        assertEquals("第一句。\n第二句。", response.translations.single().text)
    }

    @Test
    fun `lenient parser handles thinking tags fences alternate fields arrays and single plain text`() {
        val multi = TranslationRequest(
            "chapter", "ja", "zh-Hant-TW",
            listOf(
                TranslationRequestItem("a", "first"),
                TranslationRequestItem("b", "second"),
            ),
        )
        assertEquals(
            "譯文",
            parseLocalTranslations(
                "<think>reasoning</think>\n```json\n{\"translations\":[{\"id\":\"a\",\"translation\":\"譯文\"}]}\n```",
                request,
            ).single().text,
        )
        assertEquals(
            "譯文",
            parseLocalTranslations(
                "<analysis>check</analysis> Here is the result: {\"translations\":[{\"id\":\"a\",\"translatedText\":\"譯文\"}]}",
                request,
            ).single().text,
        )
        assertEquals(
            listOf("第一", "第二"),
            parseLocalTranslations("""["第一","第二"]""", multi).map { it.text },
        )
        assertEquals(
            listOf("第一", "第二"),
            parseLocalTranslations("""{"translations":["第一","第二"]}""", multi).map { it.text },
        )
        assertEquals(
            "純文字譯文",
            parseLocalTranslations("<thinking>hmm</thinking>\n純文字譯文", request).single().text,
        )
    }

    @Test
    fun `single plain text refusal or commentary is rejected instead of cached as translation`() {
        listOf(
            "I'm sorry, but I can't help with that request.",
            "As an AI language model, I must decline.",
            "抱歉，我無法翻譯這段內容。",
            "我无法提供该内容的翻译。",
            "這句話的意思是說話者在表達驚訝，".repeat(6),
        ).forEach { output ->
            assertThrows(output, IllegalArgumentException::class.java) {
                parseLocalTranslations(output, request)
            }
        }
        val apology = TranslationRequest(
            "chapter", "en", "zh-Hant-TW",
            listOf(TranslationRequestItem("a", "\"I'm sorry, I can't help it,\" she said.")),
        )
        assertEquals(
            "「抱歉，我無法控制自己。」她說。",
            parseLocalTranslations("「抱歉，我無法控制自己。」她說。", apology).single().text,
        )
        listOf(
            "Sorry, I can't go." to "抱歉，我不能去。",
            "He couldn't handle the pain." to "他無法處理這份痛苦。",
            "Unfortunately, he could no longer fight." to "很遺憾，他不能再戰鬥了。",
            "The magic couldn't fulfill her wish." to "魔法無法滿足她的願望。",
        ).forEach { (source, translated) ->
            val prose = TranslationRequest(
                "chapter", "en", "zh-Hant-TW", listOf(TranslationRequestItem("a", source)),
            )
            assertEquals(translated, parseLocalTranslations(translated, prose).single().text)
        }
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
        var tokenCounter: (String) -> Int = { 10 }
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
        override fun nativeCountTokens(handle: Long, text: String) = tokenCounter(text)
    }
}
