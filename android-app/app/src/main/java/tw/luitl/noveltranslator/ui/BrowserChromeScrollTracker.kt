package tw.luitl.noveltranslator.ui

/** Keeps high-frequency WebView scroll bookkeeping outside Compose snapshot state. */
internal class BrowserChromeScrollTracker {
    private var accumulatedDelta = 0

    fun reset() {
        accumulatedDelta = 0
    }

    /** Returns the requested collapsed state, or null when the chrome should remain unchanged. */
    fun onScroll(scrollY: Int, oldScrollY: Int): Boolean? {
        if (scrollY <= TOP_EDGE_PX) {
            reset()
            return false
        }

        val delta = (scrollY - oldScrollY).coerceIn(-MAX_EVENT_DELTA_PX, MAX_EVENT_DELTA_PX)
        if (delta == 0) return null

        val changedDirection =
            (accumulatedDelta > 0 && delta < 0) ||
                (accumulatedDelta < 0 && delta > 0)
        accumulatedDelta = if (changedDirection) {
            delta
        } else {
            (accumulatedDelta + delta).coerceIn(-MAX_ACCUMULATED_DELTA_PX, MAX_ACCUMULATED_DELTA_PX)
        }

        return when {
            accumulatedDelta >= COLLAPSE_THRESHOLD_PX -> {
                reset()
                true
            }

            accumulatedDelta <= -EXPAND_THRESHOLD_PX -> {
                reset()
                false
            }

            else -> null
        }
    }

    private companion object {
        const val TOP_EDGE_PX = 8
        const val COLLAPSE_THRESHOLD_PX = 28
        const val EXPAND_THRESHOLD_PX = 20
        const val MAX_EVENT_DELTA_PX = 48
        const val MAX_ACCUMULATED_DELTA_PX = 96
    }
}
