package app.freebudsfinder.screen

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import androidx.core.content.FileProvider
import app.freebudsfinder.BuildConfig
import app.freebudsfinder.update.GitHubRelease
import app.freebudsfinder.update.GitHubUpdates
import app.freebudsfinder.update.UpdateProblem
import app.freebudsfinder.update.verifyUpdateApk
import java.io.File
import java.util.concurrent.Executors

internal class UpdateActivity : Activity() {
    private val updates = GitHubUpdates(BuildConfig.GITHUB_RELEASE_REPO)
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var body: LinearLayout
    private var message = ""
    private var busy = false
    private var progress: ProgressBar? = null
    private var release: GitHubRelease? = null
    private var verifiedApk: File? = null
    private var handedToInstaller = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = column().apply { setPadding(dp(16), dp(14), dp(16), dp(20)) }
        setContentView(ScrollView(this).apply { setBackgroundColor(Palette.background); addView(body) })
        checkLatest()
    }

    private fun render() {
        body.removeAllViews()
        body.item(label("应用更新", 26f, bold = true))
        body.item(card().apply {
            item(label("当前版本 ${BuildConfig.VERSION_NAME}", 18f, bold = true))
            item(label(message, 14f, Palette.muted), 6)
            progress = if (!busy) null else ProgressBar(this@UpdateActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                max = 100
                contentDescription = "更新进度"
            }.also { item(it, 8) }
            release?.let { newer ->
                item(label("v${newer.version} · ${Formatter.formatShortFileSize(this@UpdateActivity, newer.bytes)}", bold = true), 10)
                if (newer.notes.isNotBlank()) item(label(newer.notes, 14f, Palette.muted), 4)
                if (!busy && verifiedApk == null) item(action("下载更新", true) { download(newer) }, 10)
            }
            if (!busy && verifiedApk != null) item(action("安装更新", true) { install() }, 10)
        }, 10)
        body.item(action("重新检查") { checkLatest() }.apply { isEnabled = !busy }, 10)
        body.item(action("打开 GitHub Releases") {
            if (!openLink(Uri.parse(updates.releasesPage))) {
                message = "未找到可打开 GitHub 的浏览器。"
                render()
            }
        }, 8)
        body.item(action("返回") { finish() }, 8)
    }

    private fun checkLatest() {
        if (busy) return
        if (!handedToInstaller) verifiedApk?.delete()
        verifiedApk = null
        handedToInstaller = false
        release = null
        message = "正在从 GitHub Releases 检查版本…"
        runTask({ updates.check(BuildConfig.VERSION_NAME) }) { newer ->
            release = newer
            message = if (newer == null) "已是最新版本。" else "发现新版，可下载安装。"
        }
    }

    private fun download(newer: GitHubRelease) {
        if (busy) return
        message = "正在从 GitHub 下载并校验安装包…"
        runTask({
            val directory = File(cacheDir, "github-updates")
            if (!directory.isDirectory && !directory.mkdirs()) throw UpdateProblem("无法创建安装包缓存目录。")
            val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            directory.listFiles().orEmpty().filter { (it.name.startsWith("FreeBudsFinder-") || it.name.startsWith("HearTrace-")) && it.extension == "apk" && it.lastModified() < cutoff }
                .forEach { it.delete() }
            val file = File.createTempFile("HearTrace-", ".apk", directory)
            try {
                updates.download(newer, file) { completed ->
                    runOnUiThread {
                        progress?.isIndeterminate = false
                        progress?.progress = completed
                    }
                }
                verifyUpdateApk(this, file, newer)
                file
            } catch (error: Exception) {
                file.delete()
                throw error
            }
        }, discard = { it.delete() }) { file ->
            verifiedApk = file
            message = "安装包已下载，大小、SHA-256 和签名均校验通过。"
        }
    }

    private fun install() {
        val file = verifiedApk ?: return
        try {
            if (!packageManager.canRequestPackageInstalls()) {
                message = "请在系统设置中允许本 App 安装应用，再返回点「安装更新」。"
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } else {
                val uri = FileProvider.getUriForFile(this, "$packageName.updates", file)
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    clipData = ClipData.newRawUri("HearTrace APK", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
                handedToInstaller = true
                message = "请在 Android 系统安装器中确认升级。"
            }
        } catch (_: ActivityNotFoundException) {
            message = "手机没有可用的安装器，请从 GitHub Releases 手动下载安装。"
        } catch (_: SecurityException) {
            message = "手机阻止了应用内安装，请从 GitHub Releases 手动下载安装。"
        }
        render()
    }

    private fun <T> runTask(work: () -> T, discard: (T) -> Unit = {}, success: (T) -> Unit) {
        busy = true
        render()
        worker.execute {
            val result = runCatching(work)
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    result.onSuccess(discard)
                    return@runOnUiThread
                }
                busy = false
                result.fold(success) { error ->
                    message = (error as? UpdateProblem)?.message ?: "更新操作失败，请检查网络后重试。"
                }
                render()
            }
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        if (!handedToInstaller) verifiedApk?.delete()
        super.onDestroy()
    }
}
