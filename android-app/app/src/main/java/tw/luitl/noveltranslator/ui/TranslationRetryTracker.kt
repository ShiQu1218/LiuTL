package tw.luitl.noveltranslator.ui

import tw.luitl.noveltranslator.translation.FailureKind
import tw.luitl.noveltranslator.translation.TranslationFailure

internal class TranslationRetryTracker(
    private val delaysMillis: List<Long> = listOf(2_000L, 5_000L, 15_000L),
) {
    var attempt: Int = 0
        private set

    fun nextDelayMillis(failure: TranslationFailure): Long? {
        if (!failure.isTransient) return null
        if (failure.kind == FailureKind.TIMEOUT && attempt >= 1) return null
        if (attempt >= delaysMillis.size) return null
        return delaysMillis[attempt++]
    }

    fun reset() {
        attempt = 0
    }
}
