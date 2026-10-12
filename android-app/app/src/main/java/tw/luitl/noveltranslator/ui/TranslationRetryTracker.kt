package tw.luitl.noveltranslator.ui

import tw.luitl.noveltranslator.translation.FailureKind
import tw.luitl.noveltranslator.translation.TranslationFailure

internal class TranslationRetryTracker(
    private val delaysMillis: List<Long> = listOf(2_000L, 5_000L, 15_000L),
    private val rateLimitDelaysMillis: List<Long> = listOf(15_000L, 30_000L, 60_000L),
) {
    var attempt: Int = 0
        private set

    fun nextDelayMillis(failure: TranslationFailure): Long? {
        if (!failure.isTransient) return null
        if (failure.kind == FailureKind.TIMEOUT && attempt >= 1) return null
        val schedule = if (failure.kind == FailureKind.RATE_LIMITED) rateLimitDelaysMillis else delaysMillis
        if (attempt >= schedule.size) return null
        return schedule[attempt++]
    }

    fun reset() {
        attempt = 0
    }
}
