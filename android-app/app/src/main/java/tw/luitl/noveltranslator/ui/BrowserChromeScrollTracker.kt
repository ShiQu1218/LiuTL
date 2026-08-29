package tw.luitl.noveltranslator.ui

import kotlin.math.roundToInt

/** Keeps high-frequency WebView scroll bookkeeping outside Compose snapshot state. */
internal class BrowserChromeScrollTracker(
    density: Float = 1f,
) {
    private var accumulatedDelta = 0
    private var consecutiveDirectionFrames = 0
    private val densityScale = density.coerceAtLeast(1f)
    private val topEdgePx = TOP_EDGE_DP.toPx()
    private val collapseThresholdPx = COLLAPSE_THRESHOLD_DP.toPx()
    private val expandThresholdPx = EXPAND_THRESHOLD_DP.toPx()
    private val maxEventDeltaPx = MAX_EVENT_DELTA_DP.toPx()
    private val maxAccumulatedDeltaPx = MAX_ACCUMULATED_DELTA_DP.toPx()

    fun reset() {
        accumulatedDelta = 0
        consecutiveDirectionFrames = 0
    }

    /** Returns the requested collapsed state, or null when the chrome should remain unchanged. */
    fun onScroll(scrollY: Int, oldScrollY: Int, collapsed: Boolean): Boolean? {
        if (scrollY <= topEdgePx) {
            reset()
            return false.takeIf { collapsed }
        }

        val delta = (scrollY - oldScrollY).coerceIn(-maxEventDeltaPx, maxEventDeltaPx)
        if (delta == 0) return null

        val changedDirection =
            (accumulatedDelta > 0 && delta < 0) ||
                (accumulatedDelta < 0 && delta > 0)
        accumulatedDelta = if (changedDirection) {
            consecutiveDirectionFrames = 1
            delta
        } else {
            consecutiveDirectionFrames += 1
            (accumulatedDelta + delta).coerceIn(-maxAccumulatedDeltaPx, maxAccumulatedDeltaPx)
        }

        return when {
            !collapsed &&
                consecutiveDirectionFrames >= MIN_DIRECTION_FRAMES &&
                accumulatedDelta >= collapseThresholdPx -> {
                reset()
                true
            }

            collapsed &&
                consecutiveDirectionFrames >= MIN_DIRECTION_FRAMES &&
                accumulatedDelta <= -expandThresholdPx -> {
                reset()
                false
            }

            else -> null
        }
    }

    private fun Int.toPx(): Int = (this * densityScale).roundToInt().coerceAtLeast(1)

    private companion object {
        const val TOP_EDGE_DP = 8
        const val COLLAPSE_THRESHOLD_DP = 28
        const val EXPAND_THRESHOLD_DP = 20
        const val MAX_EVENT_DELTA_DP = 48
        const val MAX_ACCUMULATED_DELTA_DP = 96
        const val MIN_DIRECTION_FRAMES = 2
    }
}
