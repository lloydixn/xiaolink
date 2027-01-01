# XiaoLink 眼镜联动版（xLeaptic 适配）

> 基于 [mahdi-malv/xiaolink](https://github.com/mahdi-malv/xiaolink) 的非官方小米 AI 眼镜客户端分支。
> 本分支新增 **xLeaptic 戒指手势接收**、**眼镜会话与录像状态心跳**、**ACL 断线会话恢复**、**简体中文界面**，以及 **存储增量同步与安全清理**、**眼镜文件浏览删除** 和 **防抢占会话韧性**。

- 作者：**lloydixn**
- 当前版本：**0.2.1**（Android `versionCode 201`）
- 基于上游代码：XiaoLink（上游快照导入提交 `375d71e`）
- 包名保持：`wtf.mahdi.glassesconnect`（与 xLeaptic 的广播/心跳契约兼容）
- 原项目：[mahdi-malv/xiaolink](https://github.com/mahdi-malv/xiaolink)
- 本仓库：[lloydixn/xiaolink](https://github.com/lloydixn/xiaolink)
- 配套 xLeaptic 分支：[lloydixn/xleaptic-xiaomi-glass](https://github.com/lloydixn/xleaptic-xiaomi-glass)
- 许可证：GPL-3.0

## 这个分支解决什么问题

原版 XiaoLink 负责通过经典蓝牙连接小米 AI 眼镜，但不会响应戒指手势，也不会通知其他应用“眼镜会话是否就绪”。

本分支与 **xLeaptic 眼镜版** 配合后：

- 戒指在眼镜专属态下：单击播放/暂停、双击拍照、三击开始录像、长按结束录像
- xLeaptic 通过 XiaoLink 心跳判断当前是否为「眼镜专属态」
- XiaoLink 收到 xLeaptic 的定向广播后，在手机息屏/后台时也能驱动眼镜拍照、录像

## 新增与修改内容

### 1. 接收 xLeaptic 戒指手势（`RingGestureReceiver.kt`）

- 动态注册广播接收器，后续台眼镜会话常驻
- 监听 action：
  - `io.github.xleaptic.action.RING_GESTURE`
  - `yet.another.xleaptic.action.RING_GESTURE`（兼容同源衍生客户端）
- 校验 `intent.getPackage() == context.packageName`，避免其他应用伪造广播
- extra：`gesture`
- 眼镜专属态手势映射：

| 手势 | XiaoLink 动作 |
| --- | --- |
| `DOUBLE_TAP` | 拍照（MIoT `take_photo`） |
| `TRIPLE_TAP` | 开始录像（MIoT `toggle_record`） |
| `LONG_PRESS` | 结束录像（仅录像中生效） |
| `SINGLE_TAP` | 不绑定，仅记录日志（xLeaptic 本地处理播放/暂停） |
| `SWIPE_UP` / `SWIPE_DOWN` | 不绑定，xLeaptic 本地处理切歌/滑屏 |

- 保护逻辑：
  - 1.2 秒同手势去抖
  - 录像启动后 3 秒翻转锁，避免刚发 `toggle_record` 又收到结束录像
  - 检查 `ready`、`misDid`、`recordingSince`、`cameraStatus` 等状态
  - ToneGenerator 高/低音反馈，便于判断指令是否被接受

> 拍照和录像通过 MIoT 动作发送：`take_photo` 为 siid=2 / aiid=3；`toggle_record` 为 siid=2 / aiid=1。首次连接后需要按一次眼镜相机键，让 XiaoLink 从 MIS 上报中学到 `misDid`。

### 2. 眼镜会话心跳（`GlassesService.kt`）

XiaoLink 每 **20 秒**发送一次会话状态广播，状态变化时立即发送，服务销毁时也会发送一次：

- action：`wtf.mahdi.glassesconnect.action.SESSION_STATE`
- 显式设置包名：`io.github.xleaptic`
- extras：
  - `ready`（Boolean）：眼镜 SPP 会话是否已认证就绪
  - `address`（String）：眼镜蓝牙 MAC
  - `recording`（Boolean，v0.2.1 起）：眼镜是否正在录像（`recordingSince != null || cameraStatus == 5L`），录像开始/结束状态变化时立即推送，无需等待下一次 20 秒心跳；旧版接收方忽略该字段即可，向后兼容

xLeaptic 侧以 60 秒未收到心跳视为过期；收到 `ready=true` 时也会补判眼镜 ACL 已连接，避免眼镜开机漏掉 ACL 广播导致手势路由滞后。

### 3. ACL 断线/重连恢复（`GlassesController.kt` / `GlassesService.kt`）

针对“XiaoLink 显示已连接，但眼镜重开后拍照无响应、系统蓝牙连接一秒又断开”的问题：

- 监听 `BluetoothDevice.ACTION_ACL_DISCONNECTED`
  - 立即丢弃可能已经半开的 RFCOMM/SPP 会话
  - 进入自动重连退避
- 监听 `BluetoothDevice.ACTION_ACL_CONNECTED`
  - 旧 RFCOMM 已失效时不再被残留的 `ready=true` 挡住
  - 强制关闭旧会话并重新打开 RFCOMM
- 避免界面残留“已连接”但指令实际发不出去

### 4. 简体中文界面

- 主界面、引导页、眼镜设置、图库、Gemini、实时视频通话、直播推流、更多页、开发者页
- 状态提示、错误提示、前台通知
- 眼镜设置的所有分组、开关与选项
- 保留协议日志与路线图技术条目原文，便于对照协议

### 5. v0.2.1：增量同步、安全删除、眼镜文件管理与防抢占韧性

- **增量同步**：按 `fileModified` 水位增量同步，连接校准时钟后自动重置水位避免漏文件；新增 `MediaSyncWatermarkTest` 单测覆盖水位边界。
- **同步后删除（默认关）与「清理已同步」**：仅在文件已保存到本机并通过大小/拍摄时间交叉验证后才删除眼镜端条目，不可恢复操作均有确认弹层与进行中状态提示；失败条目自动拉低下次同步水位以重试。
- **图库「眼镜文件」区块**：Wi‑Fi 直连列出眼镜端全部文件（含未同步）与缩略图，支持逐项确认后单文件删除（`DELETE /v1/files?id=...`）；离开区块/切区/断连自动释放 P2P 会话，与同步/清理互斥。
- **本机与双端删除**：本机照片/视频支持长按多选批量删除、详情页删除；批量删除弹层提供「仅删除本地文件」「删除眼镜端文件」主选项与居中小字「全部删除」入口；修复远端行宽度挤压问题。
- **防抢占会话韧性**：区分「被踢」（快速夺回重连 1/2/3/5/5/5 秒）与「ACL 真断」（常规退避 2–60 秒）；120 秒内被踢 ≥3 次时发出冲突提示通知（30 分钟冷却），附冻结官方 App 的 ADB 说明（仅作提示，App 不会自行冻结或修改其他应用状态）。

## 与 xLeaptic 配合使用

### 环境要求

- Android 7.0+ 的小米手机
- 小米 AI 眼镜（已与手机完成系统蓝牙配对）
- 配套 **xLeaptic 眼镜版 v0.6.3+**（`io.github.xleaptic`，推荐；旧版 xLeaptic 忽略 `recording` 字段也可正常联动）

### 安装

1. 安装本分支 XiaoLink APK
2. 安装 xLeaptic 眼镜版 APK
3. **关于官方「小米眼镜」App**：官方 App 与 XiaoLink 共用独占的经典蓝牙控制会话，同时运行会互相踢线。v0.2.1 已加入被踢快速夺回重连与频繁互踢通知提醒；若希望手势拍照长期稳定，仍建议按通知提示冻结官方 App（不影响 A2DP 蓝牙音乐，需要固件升级/重新绑定时可用通知中的命令恢复）

### 首次配置

1. 系统蓝牙中配对眼镜
2. 打开 XiaoLink → 完成账号/密钥配置 → 选择眼镜 → 连接
3. 连接成功后，**按一次眼镜上的相机按键**，让 XiaoLink 学习新的 `misDid`
4. 打开 xLeaptic →「我的戒指」→ 连接戒指
5. 在 xLeaptic「手势与动作」中：
   - 启用自定义手势
   - 开启无障碍服务 `xLeaptic Service`
   - 开启通知使用权 `xLeaptic 媒体识别`
   - 将 xLeaptic 的省电策略设为「无限制」
6. 回到 xLeaptic 手势页，确认状态显示：
   - `眼镜蓝牙：已连接`
   - `XiaoLink 后台：运行中（会话就绪）`
   - `当前方案：小米 AI 眼镜专属触控...`

此时在手机上操作戒指：

- 单击：播放/暂停
- 双击：拍照
- 三击：开始录像
- 长按：结束录像
- 上滑/下滑：音乐播放时切歌；暂停/无音乐时滑屏

### 使用注意事项

- **不要在 XiaoLink 已连接时再去系统蓝牙设置里点眼镜**。系统会尝试连接 A2DP/HFP 等 profile，可能与 XiaoLink 的 SPP 会话冲突，出现“连上一秒又断开”。
- 眼镜重置后，先在官方 App 中解绑并重新添加一次，或在两台手机之间完成一次重新配对，确保眼镜与手机重新生成匹配的蓝牙链路密钥；随后只保留本机配对。
- 如果之前用 iPhone 测试过，请关闭 iPhone 蓝牙并在 iPhone 上忽略眼镜，避免眼镜开机自动回连旧设备。
- 拍照没反应时：先确认 XiaoLink 连接状态为就绪，然后按一次眼镜相机键学习 `misDid`，再试拍照。
- 系统蓝牙里显示“短暂连接后断开”不一定是 XiaoLink SPP 断开，以 XiaoLink 页面状态和实际拍照为准；若异常，可在 XiaoLink「更多 → 连接」里断开后重新连接。

## XiaoLink 协议摘要

1. **经典蓝牙 ACL**：系统配对后的 Classic Bluetooth 链路
2. **RFCOMM SPP**：UUID `00001101-0000-1000-8000-00805F9B34FB`
3. **L1 传输层**：SPP 版本探测、`0xA5A5` 帧、CRC16、序号、ACK/NAK 重传
4. **WearAuthV2**：用云端 `encrypt_key` 做 AppVerify/AppConfirm 双向认证
5. **加密会话**：AES-CTR（type 101）
6. **业务命令**：MIoT 拍照/录像经 Interconnection SID 33 的 `SEND_MIS_PACKET`

## 构建

要求：

- JDK 25（项目 `gradle-daemon-jvm.properties` 要求）
- Android SDK Platform 37.0
- Android Build Tools 36.0.0 / 37.0.0

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

APK 输出：

```text
app/build/outputs/apk/debug/app-debug.apk
```

## 调试

查看 XiaoLink 日志：

```powershell
adb logcat -s GlassesConnect
```

重点日志：

- `MIS did = ...`：已学习到眼镜 MIS did（拍照/录像必需）
- `Ring gesture -> take_photo` / `start video` / `stop video`：收到 xLeaptic 手势并映射
- `Glasses ACL disconnected; dropping stale session`：ACL 断开后丢弃旧会话
- `Glasses ACL reconnected; refreshing stale session`：ACL 重连后重建 RFCOMM
- `Socket closed` / `RFCOMM connecting` / `RFCOMM connected`：SPP 连接状态

## 已知限制

- 本分支只负责 XiaoLink 侧控制与心跳；眼镜音频（A2DP）不在 XiaoLink 管理范围内
- 官方「小米眼镜」App 与 XiaoLink 不能同时保持眼镜控制连接
- 首次连接或重置后，需要按一次眼镜相机按键学习 `misDid`
- 眼镜低电量、未佩戴或系统蓝牙异常时仍可能断连，请先排除配对/电量/多设备回连问题
- xLeaptic 的戒指手势需要 XiaoLink 与 xLeaptic 同时运行且会话心跳正常
- 本分支基于上游快照修改，不包含上游后续新增功能

## 致谢与许可

- 上游项目：[mahdi-malv/xiaolink](https://github.com/mahdi-malv/xiaolink)
- 配套项目：[lloydixn/xleaptic-xiaomi-glass](https://github.com/lloydixn/xleaptic-xiaomi-glass)、[uiharuayako/xleaptic](https://github.com/uiharuayako/xleaptic)

本项目遵循 GNU General Public License v3.0，详见 [LICENSE](LICENSE)。