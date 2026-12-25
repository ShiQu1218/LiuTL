package tw.luitl.noveltranslator.web

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import tw.luitl.noveltranslator.R

/**
 * Shows [popup] over the page that opened it, so `window.opener` and `window.close()` work.
 * Sign-in windows hand their result to the opener and are useless in the opener's own tab.
 */
internal fun showPopupWindow(context: Context, popup: WebView, onDismiss: () -> Unit): Dialog {
    val dialog = Dialog(context, android.R.style.Theme_DeviceDefault_Light_NoActionBar)
    // The user may type a password here, so the real host always stays visible.
    val host = TextView(context).apply {
        textSize = 16f
        setTextColor(0xFF1F1F1F.toInt())
        maxLines = 1
        // Keep the registrable domain visible when a long host does not fit.
        ellipsize = TextUtils.TruncateAt.START
        val padding = (16 * resources.displayMetrics.density).toInt()
        setPadding(padding, 0, padding, 0)
    }
    val close = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        setText(R.string.popup_window_close)
        setOnClickListener { dialog.dismiss() }
    }
    val header = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(host, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(close, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }
    popup.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            mainFrameNavigation(
                url = request.url.toString(),
                scheme = request.url.scheme,
                isForMainFrame = request.isForMainFrame,
                hasGesture = request.hasGesture(),
            ) != MainFrameNavigation.LOAD

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            host.text = Uri.parse(url).host.orEmpty()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            dialog.dismiss()
            return true
        }
    }
    popup.webChromeClient = object : WebChromeClient() {
        override fun onCloseWindow(window: WebView?) = dialog.dismiss()
    }
    dialog.setContentView(
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(popup, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        },
    )
    @Suppress("DEPRECATION")
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    dialog.setOnDismissListener { onDismiss() }
    dialog.show()
    return dialog
}
