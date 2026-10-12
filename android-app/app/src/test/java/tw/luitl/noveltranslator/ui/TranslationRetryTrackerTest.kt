package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tw.luitl.noveltranslator.translation.FailureAction
import tw.luitl.noveltranslator.translation.FailureKind
import tw.luitl.noveltranslator.translation.TranslationFailure

class TranslationRetryTrackerTest {
    private fun failure(kind: FailureKind) =
        TranslationFailure(kind, "t", "h", "d", FailureAction.RETRY)

    @Test
    fun `transient failures back off then give up`() {
        val tracker = TranslationRetryTracker()
        val unreachable = failure(FailureKind.UNREACHABLE)

        assertEquals(2_000L, tracker.nextDelayMillis(unreachable))
        assertEquals(1, tracker.attempt)
        assertEquals(5_000L, tracker.nextDelayMillis(unreachable))
        assertEquals(2, tracker.attempt)
        assertEquals(15_000L, tracker.nextDelayMillis(unreachable))
        assertEquals(3, tracker.attempt)
        assertNull(tracker.nextDelayMillis(unreachable))
        assertEquals(3, tracker.attempt)
    }

    @Test
    fun `timeout retries only once`() {
        val tracker = TranslationRetryTracker()
        val timeout = failure(FailureKind.TIMEOUT)

        assertEquals(2_000L, tracker.nextDelayMillis(timeout))
        assertNull(tracker.nextDelayMillis(timeout))
    }

    @Test
    fun `timeout after other retries is not retried`() {
        val tracker = TranslationRetryTracker()

        assertEquals(2_000L, tracker.nextDelayMillis(failure(FailureKind.UNREACHABLE)))
        assertNull(tracker.nextDelayMillis(failure(FailureKind.TIMEOUT)))
    }

    @Test
    fun `non transient failures are never retried`() {
        listOf(
            FailureKind.UNAUTHORIZED,
            FailureKind.MISCONFIGURED,
            FailureKind.REJECTED,
            FailureKind.INTERNAL,
        ).forEach { kind ->
            val tracker = TranslationRetryTracker()

            assertNull(tracker.nextDelayMillis(failure(kind)))
            assertEquals(0, tracker.attempt)
        }
    }

    @Test
    fun `reset restores the full schedule`() {
        val tracker = TranslationRetryTracker()
        val unreachable = failure(FailureKind.UNREACHABLE)
        tracker.nextDelayMillis(unreachable)
        tracker.nextDelayMillis(unreachable)

        tracker.reset()

        assertEquals(0, tracker.attempt)
        assertEquals(2_000L, tracker.nextDelayMillis(unreachable))
    }

    @Test
    fun `scroll does not reset attempts`() {
        val tracker = TranslationRetryTracker()
        val unreachable = failure(FailureKind.UNREACHABLE)

        tracker.nextDelayMillis(unreachable)

        assertEquals(5_000L, tracker.nextDelayMillis(unreachable))
    }

    @Test
    fun `rate limits use the slower schedule`() {
        val tracker = TranslationRetryTracker()
        val limited = failure(FailureKind.RATE_LIMITED)

        assertEquals(15_000L, tracker.nextDelayMillis(limited))
        assertEquals(30_000L, tracker.nextDelayMillis(limited))
        assertEquals(60_000L, tracker.nextDelayMillis(limited))
        assertNull(tracker.nextDelayMillis(limited))
    }

    @Test
    fun `rate limit schedule is configurable`() {
        val tracker = TranslationRetryTracker(rateLimitDelaysMillis = listOf(7L))
        val limited = failure(FailureKind.RATE_LIMITED)

        assertEquals(7L, tracker.nextDelayMillis(limited))
        assertNull(tracker.nextDelayMillis(limited))
    }

    @Test
    fun `rate limit after other retries continues from the shared attempt`() {
        val tracker = TranslationRetryTracker()

        assertEquals(2_000L, tracker.nextDelayMillis(failure(FailureKind.UNREACHABLE)))
        assertEquals(30_000L, tracker.nextDelayMillis(failure(FailureKind.RATE_LIMITED)))
    }

    @Test
    fun `custom schedule is honoured`() {
        val tracker = TranslationRetryTracker(listOf(10L))
        val unreachable = failure(FailureKind.UNREACHABLE)

        assertEquals(10L, tracker.nextDelayMillis(unreachable))
        assertNull(tracker.nextDelayMillis(unreachable))
    }
}
