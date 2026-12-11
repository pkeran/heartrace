# 听迹 · HearTrace

用于寻找 HUAWEI FreeBuds Pro 4 的 Android App。运行在 Android 8.0 及以上版本，支持非华为 Android 手机。不需要部署 Home Assistant 或自建服务。

## 安装和使用

从 [GitHub Releases](https://github.com/pkeran/heartrace/releases/latest) 下载 `HearTrace-<版本>.apk`，在手机的系统安装器中打开。旧名版本（0.1.x/0.2.x）请手动安装一次 0.3.0 或以上版本，随后使用新更新入口。应用 ID 和签名沿用原版，可覆盖安装。

- **首页看位置**：「设备位置」集中显示设备切换、位置地图、上报时间和查找操作。点击顶部设备名称切换耳机；云端支持时，可在充电盒、左耳、右耳之间切换，共用一张地图。已关联的本机设备可切换「华为云位置」和「本机连接位置」，位置来源始终显示在地图下方。
- **云端定位**：「设置」→「登录华为账号」，在华为网页上登录并进入「查找设备」，再点「完成登录，读取设备」。回首页选择耳机，点「刷新耳机位置」。华为云分别返回了左耳、右耳、充电盒数据时，可逐个查看；「上次位置」带有原始上报时间（有返回时）。只有华为云声明耳机支持响铃时，才显示铃声操作。
- **添加本机耳机**：首页点「添加已配对耳机」或右上角「＋ 添加」，选择已配对的 FreeBuds；列表也允许手动选定其他蓝牙音频设备，方便耳机已改名时添加。连接状态确认后，可授权记录当前手机位置，日后在地图上查看「上次连接时手机位置」。这是保存在本机的连接位置，不是耳机的 GPS 或华为离线网络位置。当前版本在前台按需记录，未接入全天候后台记录。
- **关联云位置**：选中本机设备后，「关联华为云设备」可手动关联同一账号里已有的耳机；不会根据同名耳机自动合并，也不会仅凭蓝牙配对创建华为云绑定。FreeBuds Pro 4 需先在兼容华为设备上绑定华为账号并启用查找。[华为／荣耀绑定步骤](docs/account-binding.md)。
- **查看地图**：首页点「加载位置地图」，同意后加载 OpenStreetMap 底图；本次打开期间切换位置时底图同步更新。也可点「放大地图」或「导航到这里」，导航前会确认将坐标交给地图应用。进入首页本身不会向地图服务发送坐标。
- **附近寻找**：在系统蓝牙中配对耳机，确保设备名称含 `FreeBuds`，回到 App 的「附近寻找」选择它。先试低功耗蓝牙，收不到信号时再试经典蓝牙。握持方向尽量不变、缓慢移动，看信号变强还是变弱。蓝牙电量独立通过 SPP 读取；建议打开盒盖。
- **检查更新**：「设置」→「检查更新」，从 GitHub Releases 获取最新正式版，不需要 GitHub 登录。下载后，App 会核对 SHA-256、包名、版本和签名，再交给 Android 系统确认升级。若系统要求授权，允许本 App 安装应用后返回点「安装更新」。

若应用内网页登录无法完成，可在电脑上登录自己的 [华为云](https://cloud.huawei.com/)，打开「查找设备」并发起一次定位，从开发者工具 Network 中复制该请求的单行 `Cookie` 头，在手机端「导入会话」中粘贴。App 不接收账号密码；验证成功的会话使用 Android Keystore 加密保存在手机上，退出登录会清除本地会话。

蓝牙扫描只接收选定配对地址的信号，以免把另一副同型号耳机认成你的。已经添加的设备按配对地址识别，支持名称变化；未添加设备可在音频设备选择器手动选定。如果盒盖关闭后不再广播、广播用的是另一地址，或手机无法从耳机的 SDP 记录解析 SPP 服务，相应扫描或电量读取会拿不到数据。

HarmonyOS NEXT / 纯鸿蒙手机需要独立的原生 HAP 适配；这里的 APK 面向 Android 及能运行 Android App 的系统。华为手机可用于验证官方星闪查找，需核对具体型号的「查找端」能力，不能仅根据有星闪开关判断。

华为明确说明[网页版不支持耳机离线查找](https://consumer.huawei.com/cn/support/content/zh-cn15966494/)。本 App 使用同一个网页服务，能显示其可提供的坐标和缓存结果。「附近寻找」只显示蓝牙信号强弱，当前版本没有接入星闪测角、测距。[精确查找研究与实机验证步骤](docs/nearlink.md)列出了可验证的下一步。

## 构建与测试

使用 JDK 17 或 21、Android SDK Platform 35、Build Tools 35.0.0。设置 `ANDROID_HOME` 后运行：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease
```

Windows 下如果项目或 SDK 路径含中文，且 AAPT 或 Gradle 测试进程报路径或类找不到，可通过纯 ASCII 的目录联接访问项目与 SDK，并把 `ANDROID_HOME`、Gradle 的 `-p` 参数指向对应联接。本次构建在该方式下通过。Gradle 发行版由 Wrapper 校验 SHA-256。

本项目默认单个 Gradle worker、禁用并行和常驻构建守护进程、Java 限用 1 个处理器。游戏期间不启动模拟器或 GPU 任务；本次 0.4.0 使用低优先级本机单元测试与静态检查构建。

连接 Android 模拟器后可额外运行 `.\gradlew.bat :app:connectedDebugAndroidTest`。单元测试用合成设备数据和上游 SPP 测试帧；模拟器测试覆盖两个主页面、登录页面、地图同意流程和本地会话加密。还需用绑定后的 FreeBuds Pro 4 确认实际云端字段和蓝牙行为。

本地构建的 `app-release-unsigned.apk` 需签名才能安装。GitHub Release 资产使用固定命名，并继续使用原签名；见[版本发布说明](docs/releases.md)。

## 上游项目

- 云端网页客户端按 [ha-huawei-find-device](https://github.com/hotkong/ha-huawei-find-device/tree/dcc08410f187bedbae0b50c69913d4cd86ce510e) 的 MIT 实现移植到 Kotlin。
- Huawei SPP 包、校验和、电量命令及测试帧来自 [OpenFreebuds](https://github.com/melianmiko/OpenFreebuds/tree/7f6e328450befb98f87b42d7b1da4a01bcbf718a) 的 GPL-3.0 实现。
- 本项目遵循 [GPL-3.0](LICENSE)；上游声明见 [第三方声明](THIRD_PARTY_NOTICES.md)。
