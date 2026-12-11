package app.freebudsfinder.update

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File

class UpdateFileProvider : FileProvider()

@Suppress("DEPRECATION")
@SuppressLint("PackageManagerGetSignatures")
internal fun verifyUpdateApk(context: Context, file: File, release: GitHubRelease) {
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val manager = context.packageManager
    val installed = manager.getPackageInfo(context.packageName, flags)
    val archive = manager.getPackageArchiveInfo(file.absolutePath, flags) ?: throw UpdateProblem("下载文件不是可读取的 Android 安装包。")
    if (archive.packageName != installed.packageName) throw UpdateProblem("更新包的应用 ID 不匹配。")
    if (archive.versionName != release.version.toString() || archive.versionNumber() <= installed.versionNumber()) {
        throw UpdateProblem("更新包的版本与 GitHub 发布记录不匹配，或不高于当前版本。")
    }
    val signatures = installed.currentSignatures()
    if (signatures.isEmpty() || signatures != archive.currentSignatures()) throw UpdateProblem("更新包的签名与已安装版本不同。")
}

@Suppress("DEPRECATION")
private fun PackageInfo.versionNumber(): Long = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

@Suppress("DEPRECATION")
private fun PackageInfo.currentSignatures() = when {
    Build.VERSION.SDK_INT >= 28 -> signingInfo?.apkContentsSigners?.toSet().orEmpty()
    else -> signatures?.toSet().orEmpty()
}
