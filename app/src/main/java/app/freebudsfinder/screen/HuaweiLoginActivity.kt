package app.freebudsfinder.screen

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import app.freebudsfinder.cloud.HUAWEI_FIND_PAGE
import app.freebudsfinder.cloud.HUAWEI_ORIGIN
import app.freebudsfinder.cloud.PORTAL_USER_AGENT
import app.freebudsfinder.cloud.PortalSession

internal class HuaweiLoginActivity : Activity() {
    private var page: WebView? = null
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = column().apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Palette.background)
        }
        status = label("请在华为官方页面登录，并进入「查找设备」后点下方按钮。", 14f, Palette.muted)
        root.item(label("登录华为账号", 23f, bold = true))
        root.item(status, 5)
        root.split(action("华为云首页") { page?.loadUrl("$HUAWEI_ORIGIN/") },
            action("查找设备网页") { page?.loadUrl(HUAWEI_FIND_PAGE) }, top = 7)
        val content = column()
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(7) })
        val continueButton = action("完成登录，读取设备", true) { acceptSession() }
        root.item(continueButton, 8)
        setContentView(root)

        val web = runCatching { WebView(this) }.getOrNull()
        if (web == null) {
            status.text = "手机的 Android System WebView 不可用，请更新后重试，或回到 App 导入会话。"
            continueButton.isEnabled = false
            return
        }
        page = web
        configureWebView(web)
        web.settings.userAgentString = PORTAL_USER_AGENT
        // The Find Device portal is a desktop layout and the account form can be embedded in it.
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.builtInZoomControls = true
        web.settings.displayZoomControls = false
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val blocked = request.isForMainFrame && !isHuaweiPage(request.url)
                if (blocked) status.text = "已阻止跳转到非华为 HTTPS 页面。可返回华为云首页重试。"
                return blocked
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) status.text = "华为登录页面加载失败，可重试，或用浏览器登录后导入会话。"
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                releasePage()
                status.text = "华为登录页面已关闭，请返回 App 后重试。"
                continueButton.isEnabled = false
                return true
            }
        }
        content.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web.loadUrl("$HUAWEI_ORIGIN/")
    }

    private fun acceptSession() {
        val active = page?.url?.let(Uri::parse)
        if (active == null || !isHuaweiPage(active)) return
        val cookies = CookieManager.getInstance()
        val session = listOf("$HUAWEI_ORIGIN/findDevice/getMobileDeviceList", HUAWEI_FIND_PAGE, "$HUAWEI_ORIGIN/")
            .firstNotNullOfOrNull { PortalSession.fromHeader(cookies.getCookie(it)) }
        if (session == null) {
            status.text = "尚未取得华为云会话。请登录并进入「查找设备」，必要时在网页内先查询一次。"
            return
        }
        cookies.flush()
        setResult(RESULT_OK, Intent().putExtra(sessionExtra, session.header()))
        finish()
    }

    override fun onDestroy() {
        releasePage()
        super.onDestroy()
    }

    private fun releasePage() {
        val web = page ?: return
        page = null
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    private fun isHuaweiPage(uri: Uri): Boolean {
        val host = uri.host ?: return false
        return uri.scheme == "https" && uri.userInfo == null && uri.port in setOf(-1, 443) &&
            (host == "huawei.com" || host.endsWith(".huawei.com") || host == "huawei.com.cn" || host.endsWith(".huawei.com.cn"))
    }

    companion object {
        const val sessionExtra = "app.freebudsfinder.cloud_session"
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun configureWebView(web: WebView) {
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setGeolocationEnabled(false)
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
    }
    web.webChromeClient = object : android.webkit.WebChromeClient() {
        override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage): Boolean = true
    }
}
