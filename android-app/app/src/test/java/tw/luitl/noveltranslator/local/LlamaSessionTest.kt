package tw.luitl.noveltranslator.local

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class LlamaSessionTest {
    @Test
    fun `same model is reused and switching frees the old model first`() = runBlocking {
        val native = FakeNative()
        val session = LlamaSession(native)
        session.load("first.gguf")
        session.load("first.gguf")
        session.load("first.gguf", useGpu = true)
        session.load("second.gguf")
        session.unload()
        session.unload()

        assertEquals(listOf("load:first.gguf:0", "free", "load:first.gguf:99", "free", "load:second.gguf:0", "free"), native.events)
        assertEquals(4096, native.nCtx)
        assertEquals(6, native.nThreads)
    }

    @Test
    fun `changed context or thread settings reload the model`() = runBlocking {
        val native = FakeNative()
        val session = LlamaSession(native)
        session.load("model.gguf")
        session.load("model.gguf", nCtx = 2048)
        session.load("model.gguf", nCtx = 2048, nThreads = 4)
        assertEquals(2, native.events.count { it == "free" })
        assertEquals(2048, native.nCtx)
        assertEquals(4, native.nThreads)
    }

    @Test
    fun `failed model switch leaves session unloaded and permits retry`() = runBlocking {
        val native = FakeNative()
        val session = LlamaSession(native)
        session.load("model.gguf")
        native.failLoad = true
        assertThrows(IllegalStateException::class.java) { runBlocking { session.load("broken.gguf") } }
        assertThrows(IllegalStateException::class.java) { runBlocking { session.countTokens("text") } }
        native.failLoad = false
        session.load("model.gguf")
        assertEquals(4, session.countTokens("text"))
    }

    @Test
    fun `generation passes Unicode and grammar and publishes native statistics`() = runBlocking {
        val native = FakeNative()
        val session = LlamaSession(native)
        session.load("model.gguf")
        val system = "\u7ffb\u8b6f\ud83d\udc31"
        assertEquals(system, session.generate(system, "input", "root ::= [a-z]+", 32))
        assertEquals(listOf(system, "input", "root ::= [a-z]+", "32"), native.arguments)
        assertEquals(LlamaStats(10, 20.0, 30, 40.0), session.lastStats)
        session.unload()
        assertNull(session.lastStats)
    }

    @Test
    fun `coroutine cancellation stops native work before unloading and resets for the next call`() = runBlocking {
        val native = FakeNative(block = true)
        val session = LlamaSession(native)
        session.load("model.gguf")
        val generation = async(Dispatchers.Default) { session.generate("system", "user", "root ::= [a-z]+", 10) }
        assertTrue(native.started.await(5, TimeUnit.SECONDS))
        val unload = async(Dispatchers.Default) { session.unload() }
        assertFalse(unload.isCompleted)
        generation.cancelAndJoin()
        unload.await()
        assertEquals(listOf("load:model.gguf:0", "reset", "generate", "cancel", "free"), native.events)
        native.block = false
        session.load("model.gguf")
        assertEquals("system", session.generate("system", "user", "root ::= [a-z]+", 10))
    }

    @Test
    fun `model is refused before native code on a cpu without the compiled features`() = runBlocking {
        val native = FakeNative()
        val session = LlamaSession(native, cpuInfo = { "processor : 0\nFeatures : fp asimd fphp asimdhp asimddp\n" })
        assertThrows(IllegalStateException::class.java) { runBlocking { session.load("model.gguf") } }
        assertTrue(native.events.isEmpty())
        assertTrue(supportsLocalModelCpu("Features\t: fp asimd fphp asimdhp asimddp i8mm bf16\n"))
        assertTrue(supportsLocalModelCpu(""))
    }

    @Test
    fun `invalid input and unloaded operations never reach native code`() = runBlocking {
        val native = FakeNative()
        val session = LlamaSession(native)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { session.load("") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { session.load("model.gguf", nCtx = 0) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { session.generate("", "", "root ::= [a-z]+", 1) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { session.generate("", "", "", 1) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { session.generate("", "", "root ::= [a-z]+", 0) } }
        session.unload()
        assertTrue(native.events.isEmpty())
    }

    @Test
    fun `cancellation before native entry is preserved and next generation can run`() = runBlocking {
        val native = FakeNative()
        val session = LlamaSession(native)
        session.load("model.gguf")
        lateinit var generation: Deferred<String>
        native.onReset = { generation.cancel() }
        generation = async(Dispatchers.Default, start = CoroutineStart.LAZY) {
            session.generate("system", "user", "root ::= [a-z]+", 10)
        }
        generation.start()
        generation.join()
        assertTrue(generation.isCancelled)
        assertTrue(native.events.contains("cancel"))
        native.onReset = {}
        assertEquals("system", session.generate("system", "user", "root ::= [a-z]+", 10))
    }

    @Test
    fun `cancelling a queued generation does not cancel active native work`() = runBlocking {
        val native = FakeNative(block = true)
        val session = LlamaSession(native)
        session.load("model.gguf")
        val active = async(Dispatchers.Default) { session.generate("system", "user", "root ::= [a-z]+", 10) }
        assertTrue(native.started.await(5, TimeUnit.SECONDS))
        val queued = async(Dispatchers.Default) { session.generate("system", "user", "root ::= [a-z]+", 10) }
        queued.cancelAndJoin()
        assertFalse(native.events.contains("cancel"))
        active.cancelAndJoin()
        assertEquals(1, native.events.count { it == "generate" })
    }

    private class FakeNative(var block: Boolean = false) : LlamaNativeApi {
        val events = mutableListOf<String>()
        val started = CountDownLatch(1)
        private val cancelled = CountDownLatch(1)
        var arguments = emptyList<String>()
        var nCtx = 0
        var nThreads = 0
        var failLoad = false
        var onReset: () -> Unit = {}
        @Volatile private var isCancelled = false

        override fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nGpuLayers: Int): Long {
            if (failLoad) error("Model load failed")
            this.nCtx = nCtx
            this.nThreads = nThreads
            events += "load:$path:$nGpuLayers"
            return 1L
        }

        override fun nativeFree(handle: Long) { events += "free" }

        override fun nativeGenerate(handle: Long, systemPrompt: String, userMessage: String, grammar: String, maxTokens: Int): String {
            events += "generate"
            arguments = listOf(systemPrompt, userMessage, grammar, maxTokens.toString())
            started.countDown()
            if (isCancelled) throw CancellationException("Generation cancelled")
            if (block) {
                check(cancelled.await(5, TimeUnit.SECONDS)) { "Native cancellation timed out" }
                throw CancellationException("Generation cancelled")
            }
            return systemPrompt
        }

        override fun nativeCancel(handle: Long) {
            events += "cancel"
            isCancelled = true
            cancelled.countDown()
        }

        override fun nativeResetCancel(handle: Long) {
            events += "reset"
            isCancelled = false
            onReset()
        }
        override fun nativeLastStats(handle: Long) = doubleArrayOf(10.0, 20.0, 30.0, 40.0)
        override fun nativeCountTokens(handle: Long, text: String) = text.length
    }
}
