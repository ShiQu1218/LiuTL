package tw.luitl.noveltranslator.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkCoordinatorTest {
    @Test
    fun `pending translation cannot be replaced by passive restore`() = runTest {
        val releaseFirst = CompletableDeferred<Unit>()
        val processed = mutableListOf<WorkMode>()
        val coordinator = WorkCoordinator(backgroundScope) { request ->
            processed += request.mode
            if (processed.size == 1) releaseFirst.await()
        }

        coordinator.submit(WorkRequest(1, WorkMode.RESTORE_CACHE))
        runCurrent()
        coordinator.submit(WorkRequest(1, WorkMode.TRANSLATE_VIEWPORT))
        coordinator.submit(WorkRequest(1, WorkMode.RESTORE_CACHE))
        releaseFirst.complete(Unit)
        runCurrent()

        assertEquals(
            listOf(WorkMode.RESTORE_CACHE, WorkMode.TRANSLATE_VIEWPORT),
            processed,
        )
    }

    @Test
    fun `preempting viewport request cancels active work before replacement starts`() = runTest {
        var invocationCount = 0
        var firstWasCancelled = false
        val coordinator = WorkCoordinator(backgroundScope) {
            invocationCount += 1
            if (invocationCount == 1) {
                try {
                    awaitCancellation()
                } finally {
                    firstWasCancelled = true
                }
            }
        }
        val request = WorkRequest(3, WorkMode.TRANSLATE_VIEWPORT)

        coordinator.submit(request)
        runCurrent()
        coordinator.submit(request, preemptActive = true)
        runCurrent()

        assertTrue(firstWasCancelled)
        assertEquals(2, invocationCount)
    }

    @Test
    fun `repeated viewport requests keep active work and coalesce one trailing refresh`() = runTest {
        val releaseFirst = CompletableDeferred<Unit>()
        var firstWasCancelled = false
        var invocationCount = 0
        val coordinator = WorkCoordinator(backgroundScope) {
            invocationCount += 1
            if (invocationCount == 1) {
                try {
                    releaseFirst.await()
                } finally {
                    firstWasCancelled = !releaseFirst.isCompleted
                }
            }
        }
        val request = WorkRequest(5, WorkMode.TRANSLATE_VIEWPORT)

        coordinator.submit(request)
        runCurrent()
        coordinator.submit(request)
        coordinator.submit(request)
        runCurrent()

        assertEquals(false, firstWasCancelled)
        assertEquals(1, invocationCount)

        releaseFirst.complete(Unit)
        runCurrent()

        assertEquals(2, invocationCount)
    }

    @Test
    fun `cancel and join waits for active cleanup before returning`() = runTest {
        val cleanupFinished = CompletableDeferred<Unit>()
        val coordinator = WorkCoordinator(backgroundScope) {
            try {
                awaitCancellation()
            } finally {
                cleanupFinished.complete(Unit)
            }
        }

        coordinator.submit(WorkRequest(4, WorkMode.TRANSLATE_VIEWPORT))
        runCurrent()
        coordinator.cancelActiveAndJoin()

        assertTrue(cleanupFinished.isCompleted)
    }

    @Test
    fun `cancel active and clear drops queued translation work`() = runTest {
        val activeCancelled = CompletableDeferred<Unit>()
        val processed = mutableListOf<WorkMode>()
        val coordinator = WorkCoordinator(backgroundScope) { request ->
            processed += request.mode
            if (request.mode == WorkMode.RESTORE_CACHE) {
                try {
                    awaitCancellation()
                } finally {
                    activeCancelled.complete(Unit)
                }
            }
        }

        coordinator.submit(WorkRequest(7, WorkMode.RESTORE_CACHE))
        runCurrent()
        coordinator.submit(WorkRequest(7, WorkMode.TRANSLATE_VIEWPORT))
        coordinator.cancelActiveAndClear()
        runCurrent()

        assertTrue(activeCancelled.isCompleted)
        assertEquals(listOf(WorkMode.RESTORE_CACHE), processed)
    }
}
