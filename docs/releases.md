# 发布 Android 更新

App 读取 [GitHub Releases 的 `latest` 接口](https://api.github.com/repos/pkeran/freebuds-finder/releases/latest)。正式版本使用三段版本号，例如 `0.2.0`；预发布版不进入应用内更新渠道。

1. 在 `app/build.gradle.kts` 更新 `versionName`，并递增 `versionCode`。运行 `:app:testDebugUnitTest :app:lintDebug :app:assembleRelease`。
2. 对构建的 `app-release-unsigned.apk` 执行 `zipalign`，再用原发布密钥签名。运行 `apksigner verify --print-certs`，确认签名证书与上一正式版本相同。签名密钥留在本机，不上传 GitHub。
3. 推送对应源码，在该提交上创建标签 `v<versionName>`。新建 GitHub Release 草稿，上传 `FreeBudsFinder-<versionName>.apk`，检查资产上传成功且 GitHub API 返回 `digest`（`sha256:…`），再发布为最新正式版。
4. 检查不带令牌调用 `latest` 接口返回的标签和资产与本次发布一致。在旧正式版点「检查更新」，验证下载、校验及系统安装流程。

如果派生仓库要建立自己的更新源，修改 `app/build.gradle.kts` 中的 `GITHUB_RELEASE_REPO`，并用自己的签名密钥发布。派生版与原版使用不同密钥时，Android 不允许覆盖安装。
