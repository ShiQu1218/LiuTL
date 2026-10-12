package tw.luitl.noveltranslator.web

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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

/** Draws the currently visible top part of the WebView into a small bitmap. Main thread only. */
internal fun captureTabThumbnail(view: WebView): Bitmap? {
    val (width, height) = tabThumbnailSize(view.width, view.height) ?: return null
    var bitmap: Bitmap? = null
    return try {
        val scale = width.toFloat() / view.width
        bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.scale(scale, scale)
        canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
        view.draw(canvas)
        bitmap
    } catch (e: Throwable) {
        bitmap?.recycle()
        null
    }
}
