# 发布 Android 更新

App 读取 [GitHub Releases 的 `latest` 页面](https://github.com/pkeran/heartrace/releases/latest)指向的正式标签，再取该版本的下载清单。更新不依赖 GitHub 匿名 API 配额。正式版本使用三段版本号，例如 `0.3.0`；预发布版不进入应用内更新渠道。

1. 在 `app/build.gradle.kts` 更新 `versionName`，并递增 `versionCode`。运行 `:app:testDebugUnitTest :app:lintDebug :app:assembleRelease`。
2. 对构建的 `app-release-unsigned.apk` 执行 `zipalign`，再用原发布密钥签名。运行 `apksigner verify --print-certs`，确认签名证书与上一正式版本相同。签名密钥留在本机，不上传 GitHub。
3. 推送对应源码，在该提交上创建标签 `v<versionName>`。新建 GitHub Release 草稿，上传 `HearTrace-<versionName>.apk` 和 `HearTrace.update.json`。清单写入 `version`（不带 `v` 的版本号）、`bytes`（签名后 APK 的字节数）、`sha256`（六十四位十六进制值）和可选 `notes`（纯文本更新说明）。两个文件上传并核对后，再发布为最新正式版。
4. 检查 `latest` 页面和两个文件都能在不登录时打开。在旧版本点「检查更新」，验证下载、校验及系统安装流程。

如果派生仓库要建立自己的更新源，修改 `app/build.gradle.kts` 中的 `GITHUB_RELEASE_REPO`，并用自己的签名密钥发布。派生版与原版使用不同密钥时，Android 不允许覆盖安装。

0.3.0 起产品改名「听迹 · HearTrace」，下载用新文件名，旧版客户端需手动覆盖安装一次。更新 APK 按 256 KiB 分段下载，核对 Content-Range 后累计 SHA-256，瞬时网络错误最多重试两次；应用 ID 和签名保持一致。
