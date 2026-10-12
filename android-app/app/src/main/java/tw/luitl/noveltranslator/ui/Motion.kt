package tw.luitl.noveltranslator.ui

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring

/** Shared motion specs so every animation in the app moves in one family. */
internal object Motion {
    /** Default spring for layout changes (size, position). */
    fun <T> layoutSpring(): SpringSpec<T> = spring(dampingRatio = 0.82f, stiffness = 380f)

    /** Snappier spring for small elements (icons, chips). */
    fun <T> quickSpring(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 700f)

    const val FADE_IN_MILLIS = 160
    const val FADE_OUT_MILLIS = 110
}

/** Linear interpolation used by the collapsing chrome; [fraction] is clamped to 0..1. */
internal fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction.coerceIn(0f, 1f)
