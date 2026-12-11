# FreeBuds Pro 4 方向与米级测距：技术验证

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
