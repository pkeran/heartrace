package app.freebudsfinder.screen

import android.app.AlertDialog
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.freebudsfinder.R
import app.freebudsfinder.cloud.CloudFix

/** Keeps the map alive while connection and cloud status refresh the surrounding device panel. */
internal class PositionMapView(context: Context) : FrameLayout(context) {
    private var page: WebView? = null
    private var mapUrl: String? = null
    private var consent = false
    private var active = false
    private var loadedUrl: String? = null
    private var failedUrl: String? = null
    private val placeholder = context.column().apply {
        gravity = Gravity.CENTER
        setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
    }
    private val heading = context.label("", 19f, bold = true)
    private val detail = context.label("", 14f, Palette.muted).apply { gravity = Gravity.CENTER }
    private val load = context.action("加载位置地图", true) { askToLoad() }

    init {
        background = context.rounded(0xffe4eeec.toInt(), 24)
        clipToOutline = true
        placeholder.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_finder)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(context.dp(44), context.dp(44)))
        placeholder.item(heading.apply { gravity = Gravity.CENTER }, 8)
        placeholder.item(detail, 6)
        placeholder.addView(load, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(12)
        })
        addView(placeholder, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun bind(fix: CloudFix?, emptyMessage: String) {
        val url = fix?.let { MapPosition(it.latitude, it.longitude, it.accuracy).osmEmbed() }
        if (url != mapUrl) failedUrl = null
        mapUrl = url
        if (url == null) {
            releasePage()
            heading.text = "暂无可显示的位置"
            detail.text = emptyMessage
            load.visibility = GONE
            placeholder.visibility = VISIBLE
        } else {
            load.visibility = VISIBLE
            if (!consent || !active || failedUrl == url) {
                heading.text = "已有位置记录"
                detail.text = if (failedUrl == url) "底图未能加载，可重试或打开地图应用。" else "加载底图查看图钉，或打开地图应用。"
                placeholder.visibility = if (page == null) VISIBLE else GONE
            } else loadMap()
        }
    }

    private fun askToLoad() {
        if (mapUrl == null) return
        if (consent) { loadMap(); return }
        AlertDialog.Builder(context).setTitle("显示位置地图")
            .setMessage("本次打开期间，将向 OpenStreetMap 发送所选位置坐标以加载底图；切换耳机或部件时地图会同步更新。")
            .setNegativeButton("取消", null).setPositiveButton("加载地图") { _, _ -> consent = true; loadMap() }.show()
    }

    private fun loadMap() {
        val url = mapUrl ?: return
        if (!consent || !active) return
        failedUrl = null
        var web = page
        if (web == null) {
            web = runCatching { WebView(context) }.getOrNull()
            if (web == null) {
                showError("Android System WebView 不可用，可打开手机地图应用。")
                return
            }
            page = web
            configureWebView(web)
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.isForMainFrame && (request.url.scheme != "https" || request.url.host != "www.openstreetmap.org")

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame && page === view && request.url.toString() == loadedUrl) {
                        showError("底图未能加载，可重试或打开地图应用。")
                    }
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame && page === view && request.url.toString() == loadedUrl) {
                        showError("底图服务暂时不可用，可重试或打开地图应用。")
                    }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (page === view) showError("底图已关闭，点击重新加载。")
                    return true
                }
            }
            // A drag starting on the map pans it; a drag outside the map scrolls the device panel.
            web.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> view.parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
            addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        placeholder.visibility = GONE
        if (url != loadedUrl) { loadedUrl = url; web.loadUrl(url) }
    }

    private fun showError(message: String) {
        failedUrl = mapUrl
        releasePage()
        heading.text = "已有位置记录"
        detail.text = message
        placeholder.visibility = VISIBLE
    }

    fun setActive(value: Boolean) {
        active = value
        if (value) {
            page?.onResume()
            if (failedUrl != mapUrl) loadMap()
        } else page?.onPause()
    }

    fun clear() {
        consent = false
        mapUrl = null
        failedUrl = null
        releasePage()
    }

    private fun releasePage() {
        val web = page
        page = null
        loadedUrl = null
        if (web != null) { removeView(web); web.destroy() }
    }
}
