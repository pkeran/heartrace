# FreeBuds Pro 4 方向与米级测距：技术验证

## 手头已有华为手机和 Pro 4：先做什么

首先确认手机的**商品型号、型号代码和完整 HarmonyOS 版本**。华为[官方手机星闪清单](https://consumer.huawei.com/cn/support/content/zh-cn16074557/)把「星闪连接」和「精确查找端」分开，`支持¹` 代表仅测距、无方向；例如清单中的 Mate 60 系列和 Pura 70 Pro/Pro+/Ultra 不能仅凭支持星闪连接就作为精确查找端，Mate 70 Pro 等则列出查找端支持。最终以具体型号、地区和官方查找 App 实测为准。

第一轮只需手机、带充电盒且有电的 FreeBuds Pro 4、一根可传数据的 USB 线、卷尺和当前电脑。电脑负责导出有限的诊断信息，测距测角硬件在兼容手机里；暂时无需购买 USB 蓝牙适配器、UWB 模块或星闪开发板。

- **兼容 Android 的 HarmonyOS 版本**：授权 USB 调试后，可使用 ADB 读取型号、系统版本和相关系统服务信息；在官方精确查找前后各采集短时日志。蓝牙 HCI 日志只能帮助分析蓝牙控制链路，不等于能看到星闪射频测角数据。
- **HarmonyOS NEXT / 纯鸿蒙版本**：需要 HDC、DevEco SDK 和原生 HAP 进行诊断或公开测距 API 试验。当前 Android APK 无法直接作为该平台的原生测距程序。
- **Root/Hook 或射频设备**：仅在正常诊断和公开接口验证之后评估。首轮不刷机、不解锁手机；常见蓝牙 USB 棒或带星闪芯片的开发板都不能自动获得耳机的加密会话、测角能力或官方授权。

若最终让非华为手机显示方向，可以研究由兼容华为手机作为测距端、在成功取得结果后把距离/角度/置信度/时间戳传给另一台手机。但测距 App 能否读到结果仍需验证；另一台手机单独使用时依然需要兼容的测距硬件和协议。

## FreeBuddy issues 的参考价值

已查阅 [TheLastGimbus/FreeBuddy](https://github.com/TheLastGimbus/FreeBuddy) 的 README、全部 issue 摘要及重点讨论。它的公开 README 仍主要列出 FreeBuds 4i 支持，没有提供 Pro 4 星闪测距实现。

- [#26：Pro 4 支持](https://github.com/TheLastGimbus/FreeBuddy/issues/26)：是 Google Pixel/Android 15 上 LDAC 控制的支持请求。关闭状态及一条「is not actual」回复不能证明已经实现精确查找。
- [#18：最后连接位置](https://github.com/TheLastGimbus/FreeBuddy/issues/18)：作者详细说明持续蓝牙通信、GPS、电池消耗和本地记录的难点。这是本地「最后见到」功能的设计参考，记录的是手机位置，不能推出耳机当前方向和距离。
- [#6：改名后找不到耳机](https://github.com/TheLastGimbus/FreeBuddy/issues/6)：提示不能只依赖 FreeBuds 名称匹配；后续应加入用户主动选定并记住已配对设备的入口，再按已确认身份操作。
- [#2：Android 12+ 权限](https://github.com/TheLastGimbus/FreeBuddy/issues/2)：给出 `BLUETOOTH_CONNECT` 缺失导致失败的日志，对非华为 Android 兼容有实际参考价值；听迹已使用运行时蓝牙权限。
- [#4](https://github.com/TheLastGimbus/FreeBuddy/issues/4)、[#17](https://github.com/TheLastGimbus/FreeBuddy/issues/17)：多副同型号耳机需要按设备身份管理，不能按名称混用状态。

FreeBuddy 的价值主要在 Android 蓝牙交互、兼容性和最后连接位置的经验；现有议题未补齐 Pro 4 星闪角度和距离这条链路。本次作为研究参考，没有将其代码直接复制进项目。

**现有两个开源项目并未拿到充电盒的近距离距离和角度。** `ha-huawei-find-device` 从网页查找服务读取经纬度、上报时间和位置精度；`OpenFreebuds` 通过 RFCOMM/SPP 读取耳机状态。前者的位置误差不等于手机与充电盒的距离，后者的蓝牙信号强弱不提供方向。

## 哪些链路可用

| 链路 | 已查到的能力 | 对 FreeBuds Pro 4 的判断 |
| --- | --- | --- |
| 华为「查找设备」的星闪精确查找 | 官方说明支持 FreeBuds Pro 4 的充电盒；需要兼容硬件、启用离线查找且目标当前可连接 | 可以作为实机基线 |
| OpenHarmony Connectivity Kit 的 `ranging` | 提供主动测距、测角和置信度回调；需星闪硬件、权限、目标授权和目标端支持对应测距服务 UUID | 候选验证路径；文档未确认 Pro 4 充电盒对第三方 App 提供这个服务 |
| 普通 Android 的蓝牙/UWB/统一 Ranging API | BLE RSSI 可辅助比较信号；UWB、蓝牙 Channel Sounding 等需要双方支持并能启动同一种受支持测距会话 | 未找到 Pro 4 充电盒支持这些 Android 测距接口的证据；手机有 UWB 也不能替代星闪 |
| 非华为手机 + 外部星闪硬件 | 可研究由外部硬件测距、Android 只做界面 | 外设必须支持与 Pro 4 充电盒建立同一授权会话，并能向 Android 输出距离和角度；现阶段未确认可用设备 |

如果非华为手机的真实方向和米数比「完全不贴附件」更重要，可为充电盒加装一款经实机确认支持该手机精确查找的定位器。它定位附加的定位器，需要独立配对，不依赖破解耳机协议。选购时要核对**手机型号、定位器型号和平台**，并确认三者组合支持方向与距离，而不是只有地图或响铃。

## 实机验证顺序

1. 在一台[支持星闪精确查找的华为手机](https://consumer.huawei.com/cn/support/content/zh-cn16026154/)上，将自己的 Pro 4 绑定到账号并开启查找。确认充电盒有电，在官方 App 分别记录 1、3、5、10 米时的可用性和读数，覆盖开盖、合盖和一次墙体遮挡。先有官方基线，再判断第三方链路结果是否合理。
2. 用**具有公开星闪测距 API 的设备和 SDK**验证：检查 `ranging.isRangingSupported()` 与 `ohos.permission.ACCESS_NEARLINK`；使用正常的发现和授权流程获得的充电盒设备标识启动 `startRanging`，监听 `onRangingStateChange` 并记录停止原因。先对一个文档明确兼容的对端获得正常回调作为对照；再尝试 Pro 4 充电盒。若盒子不可识别或不公布兼容服务 UUID，记为「公开接口不可用」，不能从普通广播地址推导出会话标识。
3. 若取得充电盒的测距结果，再校验每次读数的距离、角度参考系、置信度和时间；用同一手机的系统姿态把角度转换成相对屏幕顶部的方向。与卷尺距离、实际方位做对照，统计距离绝对误差的中位数和 P95、方向误差、信号中断时的行为。接入 App 的判断依据是实际误差和有效读数比例，而非 SDK 声称的能力。
4. 同时用一台非华为 Android 手机验证本版：账号能否列出已绑定耳机，三个部件各返回什么字段；BLE/经典扫描能否看到同一配对地址；SDP 服务是否允许读取电量。只记录部件类型、字段名、错误代码和测试距离即可，不保存真实坐标、账号会话或蓝牙地址。

## 参考资料

- [华为：耳机和充电盒星闪精确查找](https://consumer.huawei.com/cn/support/content/zh-cn16026154/)
- [华为：如何使用离线查找查找华为耳机（含网页版说明）](https://consumer.huawei.com/cn/support/content/zh-cn15966494/)
- [OpenHarmony：`@ohos.fusionConnectivity.ranging` API 文档快照](https://github.com/openharmony-rs/openharmony-docs/blob/e42bd18a89ff75e48e3effdf3d58748376c2caec/en/application-dev/reference/apis-connectivity-kit/js-apis-fusionConnectivity-ranging.md)
- [Android Developers：统一测距平台](https://developer.android.com/develop/connectivity/ranging)
- [OpenFreebuds：FreeBuds Pro 4 的 Windows 实测及 SPP 支持范围](https://github.com/melianmiko/OpenFreebuds/blob/7f6e328450befb98f87b42d7b1da4a01bcbf718a/docs/devices/HUAWEI_FreeBuds_Pro_4.md)
