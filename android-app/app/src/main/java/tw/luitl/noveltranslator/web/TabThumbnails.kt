package tw.luitl.noveltranslator.web

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.webkit.WebView
import kotlin.math.min
import kotlin.math.roundToInt

internal const val TAB_THUMBNAIL_WIDTH_PX = 360
internal const val TAB_THUMBNAIL_ASPECT = 0.66f

/** Bitmap size for a thumbnail, or null when the view has no usable size. */
internal fun tabThumbnailSize(viewWidth: Int, viewHeight: Int): Pair<Int, Int>? {
    if (viewWidth <= 0 || viewHeight <= 0) return null
    val width = min(TAB_THUMBNAIL_WIDTH_PX, viewWidth)
    val scale = width.toFloat() / viewWidth
    // Never ask for more rows than the view actually has.
    val height = min(
        (width / TAB_THUMBNAIL_ASPECT).roundToInt(),
        (viewHeight * scale).toInt(),
    )
    return if (height > 0) width to height else null
}

/** File name for a tab id, or null when the id is blank. */
internal fun tabThumbnailFileName(tabId: String): String? {
    if (tabId.isBlank()) return null
    return tabId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".jpg"
}

/** Size in view pixels of the region to copy: full width, height capped to the card aspect. Null for an unlaid-out view. */
internal fun tabThumbnailSourceSize(viewWidth: Int, viewHeight: Int): Pair<Int, Int>? {
    if (viewWidth <= 0 || viewHeight <= 0) return null
    val height = min(viewHeight, (viewWidth / TAB_THUMBNAIL_ASPECT).roundToInt())
    return if (height > 0) viewWidth to height else null
}

/** True when every sampled pixel has the same colour: a failed or empty capture. */
internal fun isUniformColor(pixels: IntArray): Boolean {
    if (pixels.isEmpty()) return true
    val first = pixels[0]
    return pixels.all { it == first }
}

/** Samples a coarse grid of [bitmap] and reports whether it is a single flat colour. */
internal fun isBlankBitmap(bitmap: Bitmap): Boolean {
    val columns = 9
    val rows = 13
    val samples = IntArray(columns * rows)
    for (row in 0 until rows) {
        val y = (bitmap.height - 1) * row / (rows - 1)
        for (column in 0 until columns) {
            val x = (bitmap.width - 1) * column / (columns - 1)
            samples[row * columns + column] = bitmap.getPixel(x, y)
        }
    }
    return isUniformColor(samples)
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/** Copies the visible top part of [view] from its window. Calls [onResult] on the main thread with null on any failure. */
internal fun requestTabThumbnail(view: WebView, onResult: (Bitmap?) -> Unit) {
    var full: Bitmap? = null
    try {
        val window = view.context.findActivity()?.window
        val sourceSize = tabThumbnailSourceSize(view.width, view.height)
        val targetSize = tabThumbnailSize(view.width, view.height)
        if (window == null || sourceSize == null || targetSize == null ||
            !view.isAttachedToWindow || !view.isShown
        ) {
            onResult(null)
            return
        }
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val source = Rect(
            location[0],
            location[1],
            location[0] + sourceSize.first,
            location[1] + sourceSize.second,
        )
        val bitmap = Bitmap.createBitmap(sourceSize.first, sourceSize.second, Bitmap.Config.ARGB_8888)
        full = bitmap
        PixelCopy.request(window, source, bitmap, { result ->
            var scaled: Bitmap? = null
            try {
                if (result == PixelCopy.SUCCESS) {
                    scaled = Bitmap.createScaledBitmap(bitmap, targetSize.first, targetSize.second, true)
                    if (scaled !== bitmap) bitmap.recycle()
                    if (isBlankBitmap(scaled)) {
                        scaled.recycle()
                        scaled = null
                    }
                } else {
                    bitmap.recycle()
                }
            } catch (e: Throwable) {
                scaled?.recycle()
                scaled = null
            }
            onResult(scaled)
        }, Handler(Looper.getMainLooper()))
    } catch (e: Throwable) {
        full?.recycle()
        onResult(null)
    }
}
