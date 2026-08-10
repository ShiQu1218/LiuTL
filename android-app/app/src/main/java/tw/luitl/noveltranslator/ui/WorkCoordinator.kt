package tw.luitl.noveltranslator.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

internal enum class WorkMode { RESTORE_CACHE, TRANSLATE_VIEWPORT }

internal data class WorkRequest(
    val pageEpoch: Long,
    val mode: WorkMode,
)

/**
 * Keeps at most one pending page scan while allowing visible viewport work to supersede
 * passive cache restoration. Callers are expected to invoke it from the main thread.
 */
internal class WorkCoordinator(
    private val scope: CoroutineScope,
    private val process: suspend (WorkRequest) -> Unit,
) {
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private var pending: WorkRequest? = null
    private var activeRequest: WorkRequest? = null
    private var activeJob: Job? = null

    init {
        scope.launch {
            for (ignored in signals) {
                val request = pending.also { pending = null } ?: continue
                activeRequest = request
                activeJob = launch { process(request) }
                activeJob?.join()
                activeJob = null
                activeRequest = null
            }
        }
    }

    fun submit(request: WorkRequest, preemptActive: Boolean = false) {
        if (!mergePending(request)) return
        if (preemptActive && activeRequest?.pageEpoch == request.pageEpoch) {
            activeJob?.cancel()
        }
        signals.trySend(Unit)
    }

    fun cancelActiveIf(predicate: (WorkRequest) -> Boolean) {
        if (activeRequest?.let(predicate) == true) activeJob?.cancel()
    }

    fun cancelActiveAndClear() {
        pending = null
        activeJob?.cancel()
    }

    suspend fun cancelActiveAndJoin() {
        pending = null
        activeJob?.cancelAndJoin()
    }

    private fun mergePending(incoming: WorkRequest): Boolean {
        val current = pending
        pending = when {
            current == null -> incoming
            incoming.pageEpoch > current.pageEpoch -> incoming
            incoming.pageEpoch < current.pageEpoch -> return false
            current.mode == WorkMode.TRANSLATE_VIEWPORT &&
                incoming.mode == WorkMode.RESTORE_CACHE -> current
            else -> incoming
        }
        return true
    }
}
