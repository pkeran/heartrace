package app.freebudsfinder.screen

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import app.freebudsfinder.cloud.CloudFix
import app.freebudsfinder.cloud.Coordinates

internal class MapActivity : Activity() {
    private var page: WebView? = null
    private lateinit var position: MapPosition
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val latitude = intent.getDoubleExtra("latitude", Double.NaN)
        val longitude = intent.getDoubleExtra("longitude", Double.NaN)
        if (!Coordinates.valid(latitude, longitude)) { finish(); return }
        val accuracy = intent.getDoubleExtra("accuracy", Double.NaN).takeIf { it.isFinite() && it > 0 }
        position = MapPosition(latitude, longitude, accuracy)
        val root = column().apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setBackgroundColor(Palette.background)
        }
        root.item(label(intent.getStringExtra("title") ?: "云端地图", 23f, bold = true))
        root.item(label(intent.getStringExtra("summary").orEmpty(), 14f, Palette.muted), 5)
        root.item(label(position.coordinateLabel, 16f).apply { setTextIsSelectable(true) }, 4)
        val body = column()
        status = label("可用系统地图导航，或在这里加载 OpenStreetMap 底图。", 14f, Palette.muted)
        root.item(status, 6)
        root.split(action("加载底图", true) {
            askToShare("加载 OpenStreetMap 底图", "将向 OpenStreetMap 发送此位置坐标以显示地图。") { loadMap(body) }
        }, action("打开地图应用") {
            askToShare("交给地图应用", "将当前坐标交给你手机上的地图应用。") {
                val chooser = Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(position.geoUri())), "选择地图应用")
                try { startActivity(chooser) } catch (_: android.content.ActivityNotFoundException) {
                    status.text = "没有能处理该位置的地图应用，请使用这里的底图。"
                }
            }
        }, top = 8)
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        root.item(action("返回") { finish() }, 8)
        setContentView(root)
    }

    private fun askToShare(title: String, detail: String, operation: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(detail).setNegativeButton("取消", null)
            .setPositiveButton("继续") { _, _ -> operation() }.show()
    }

    private fun loadMap(container: ViewGroup) {
        page?.let { it.reload(); return }
        val web = runCatching { WebView(this) }.getOrNull()
        if (web == null) { status.text = "Android System WebView 不可用，请使用系统地图。"; return }
        page = web
        configureWebView(web)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && (request.url.scheme != "https" || request.url.host != "www.openstreetmap.org")

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) status.text = "底图加载失败，可重试或使用系统地图。"
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                releasePage()
                status.text = "底图已关闭，可重新加载。"
                return true
            }
        }
        container.addView(web, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        status.text = "图钉为当前所选的位置记录。底图 © OpenStreetMap contributors。"
        web.loadUrl(position.osmEmbed())
    }

    private fun releasePage() {
        val web = page ?: return
        page = null
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    override fun onDestroy() {
        releasePage()
        super.onDestroy()
    }

    companion object {
        fun intent(context: Context, title: String, summary: String, fix: CloudFix) = Intent(context, MapActivity::class.java)
            .putExtra("title", title).putExtra("summary", summary)
            .putExtra("latitude", fix.latitude).putExtra("longitude", fix.longitude)
            .putExtra("accuracy", fix.accuracy ?: Double.NaN)
    }
}
