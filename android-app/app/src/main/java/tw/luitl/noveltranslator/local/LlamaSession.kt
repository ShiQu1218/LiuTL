package tw.luitl.noveltranslator.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class LlamaStats(
    val promptTokens: Int,
    val promptTokensPerSec: Double,
    val genTokens: Int,
    val genTokensPerSec: Double,
)

class LlamaSession internal constructor(private val native: LlamaNativeApi) {
    private val mutex = Mutex()
    private val stateLock = Any()
    private var handle = 0L
    private var model: Model? = null
    private var activeGeneration: Any? = null

    private val _stats = MutableStateFlow<LlamaStats?>(null)
    val stats = _stats.asStateFlow()
    val lastStats: LlamaStats? get() = stats.value

    suspend fun load(
        path: String,
        useGpu: Boolean = false,
        nCtx: Int = 4096,
        nThreads: Int = 6,
    ) = withContext(Dispatchers.Default) {
        require(path.isNotBlank()) { "Model path must not be blank" }
        require(nCtx > 0 && nThreads > 0) { "Context size and thread count must be positive" }
        mutex.withLock {
            val requested = Model(path, useGpu, nCtx, nThreads)
            if (model == requested) return@withLock
            free()
            val loaded = native.nativeLoad(path, nCtx, nThreads, if (useGpu) 99 else 0)
            check(loaded != 0L) { "Native model load returned an invalid handle" }
            synchronized(stateLock) {
                handle = loaded
                model = requested
            }
        }
    }

    suspend fun unload() = withContext(Dispatchers.Default) {
        mutex.withLock { free() }
    }

    suspend fun generate(
        systemPrompt: String,
        userMessage: String,
        grammar: String,
        maxTokens: Int,
    ): String = withContext(Dispatchers.Default) {
        require(grammar.isNotBlank()) { "Grammar must not be blank" }
        require(maxTokens > 0) { "Maximum token count must be positive" }
        mutex.withLock {
            check(handle != 0L) { "No model is loaded" }
            coroutineContext.ensureActive()
            _stats.value = null
            val generation = Any()
            synchronized(stateLock) {
                // Reset before registering cancellation so a cancellation before JNI entry is preserved.
                native.nativeResetCancel(handle)
                activeGeneration = generation
            }
            try {
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation {
                        synchronized(stateLock) {
                            if (activeGeneration === generation) native.nativeCancel(handle)
                        }
                    }
                    try {
                        val result = native.nativeGenerate(handle, systemPrompt, userMessage, grammar, maxTokens)
                        val stats = native.nativeLastStats(handle)
                        _stats.value = LlamaStats(stats[0].toInt(), stats[1], stats[2].toInt(), stats[3])
                        continuation.resume(result)
                    } catch (error: Exception) {
                        continuation.resumeWithException(error)
                    }
                }
            } finally {
                synchronized(stateLock) { activeGeneration = null }
            }
        }
    }

    fun cancel() = synchronized(stateLock) {
        if (activeGeneration != null) native.nativeCancel(handle)
    }

    suspend fun countTokens(text: String): Int = withContext(Dispatchers.Default) {
        mutex.withLock {
            check(handle != 0L) { "No model is loaded" }
            native.nativeCountTokens(handle, text)
        }
    }

    private fun free() = synchronized(stateLock) {
        if (handle != 0L) native.nativeFree(handle)
        handle = 0L
        model = null
        _stats.value = null
    }

    private data class Model(val path: String, val useGpu: Boolean, val nCtx: Int, val nThreads: Int)

    companion object {
        val instance: LlamaSession by lazy { LlamaSession(LlamaNative) }
    }
}

internal interface LlamaNativeApi {
    fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nGpuLayers: Int): Long
    fun nativeFree(handle: Long)
    fun nativeGenerate(handle: Long, systemPrompt: String, userMessage: String, grammar: String, maxTokens: Int): String
    fun nativeCancel(handle: Long)
    fun nativeResetCancel(handle: Long)
    fun nativeLastStats(handle: Long): DoubleArray
    fun nativeCountTokens(handle: Long, text: String): Int
}

internal object LlamaNative : LlamaNativeApi {
    init {
        System.loadLibrary("llama_jni")
    }

    external override fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nGpuLayers: Int): Long
    external override fun nativeFree(handle: Long)
    external override fun nativeGenerate(handle: Long, systemPrompt: String, userMessage: String, grammar: String, maxTokens: Int): String
    external override fun nativeCancel(handle: Long)
    external override fun nativeResetCancel(handle: Long)
    external override fun nativeLastStats(handle: Long): DoubleArray
    external override fun nativeCountTokens(handle: Long, text: String): Int
}
