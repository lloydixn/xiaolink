# Changelog

All notable changes to XiaoLink are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [0.2.1] - 2027-01-01

眼镜联动录像状态广播、增量同步与安全删除、图库文件管理与官方 App 抢占韧性更新。包名保持 `wtf.mahdi.glassesconnect`，版本号 `versionCode 201` / `versionName 0.2.1`。

### Added

- **录像状态广播 `recording` 字段**：`SESSION_STATE` 心跳与状态变化广播新增 `recording`（Boolean，判定条件 `recordingSince != null || cameraStatus == 5L`）；录像开始/结束即时触发广播，不再最长等待 20 秒心跳。旧版接收方忽略新增字段即可正常工作，完全向后兼容。
- **增量同步水位（`fileModified`）**：`MediaSync.RemoteFile` 新增 `fileModified`；新增纯函数 `nextWatermark()` 与 `prefs` 键 `album_sync_watermark`，连续同步时跳过已同步旧条目，缩短二次同步耗时；无时间戳（`fileModified=0`）条目不因时间过滤丢失。
- **同步后删除眼镜文件（默认关闭）**：「更多」页新增「同步后删除眼镜文件」开关（`delete_after_sync`），开启后仅在文件成功保存到本机相册（`gallery.save` 成功）后才删除眼镜端对应条目。
- **清理已同步眼镜文件**：图库 AppBar 新增「清理已同步」入口，带 `XSheet` 不可恢复确认弹层与 `deleting`/`deleteStatus` 进度提示；仅删除「本机已存在并通过大小或拍摄时间窗口交叉验证」的眼镜端条目。
- **图库「眼镜文件」区块与任意单文件删除**：在图库新增独立「眼镜文件」分区（Wi‑Fi 直连常驻会话列出 `/v1/filelists` 全部条目，含未同步照片/视频/录音），行内展示缩略图（无图时按类型显示占位图标）、全宽文件名与副标题；逐项确认后删除眼镜端单文件（不可恢复，支持 HTTP 2xx 或 404 幂等成功）。
- **本机多选批量删除与详情页删除**：「照片和视频」分区长按本机项进入多选（全选/取消/已选计数），批量删除确认弹层提供两个主选项「仅删除本地文件」「删除眼镜端文件」以及居中小号文字入口「全部删除」；详情查看页（Viewer）动作行新增「删除」本机副本入口（裁剪中禁用，删除成功返回列表）。
- **防抢占冲突提示通知**：120 秒窗口内会话被外部抢占（被踢）达到 3 次及以上时，发送低打扰系统通知（30 分钟冷却去重），说明官方 App 与 XiaoLink 独占会话互踢原因，并附上冻结/恢复官方 App 的可选 ADB 命令说明（`com.xiaomi.superhexa`，不影响 A2DP 系统音频）。
- **单元测试**：新增 `MediaSyncWatermarkTest`（5 个用例：全成功水位、失败拉低水位、最低失败时间戳胜出、无时间戳保持、0 时间戳不抬升）。

### Changed

- **Wi‑Fi 直连会话收口与互斥保护**：抽出 `connectAlbum` / `closeAlbum` 与 `withAlbumSession` 复用建组-执行-拆组流程；`remoteBusy` 贯穿 `syncGallery`、`cleanGlassesFiles`、`openRemoteFiles`、`deleteRemoteFor`、`deleteRemoteFile` 五入口互斥；新增会话世代号 `remoteGen` 防在途连接竞态、`remoteClosePending` 延迟释放保证 `onDone` 恰好回调一次；切区、离开页面、页面暂停或蓝牙断连时自动释放浏览会话与 P2P 群组。
- **重连策略区分「被踢」与「真断连」**：被踢/连接被拒（`session failed` / `socket closed` / `connect failed`）使用快速夺回节拍 `KICK_LADDER`（1/2/3/5/5/5 秒）尽快恢复后台手势拍照会话；蓝牙 ACL 真断（关机/超距）使用常规退避 `ACL_LADDER`（2/5/10/20/30/60 秒）避免空耗电。
- **删除匹配与清理安全规则**：「删除眼镜端文件」按 `GallerySaver.fileName` 清洗后主干相等匹配 `/v1/filelists` 条目（与同步入库命名同源）；手动「清理已同步」对普通文件做严格字节数相等校验、对文件夹包做拍摄时间 ±15 分钟窗口校验，验证不过只记日志跳过、绝不强删。

### Fixed

- **水位分支与失败方向的误删隐患**：增量水位跳过分支（未经本次本机下载复验的条目）永不执行删除；下载/删除失败条目把下次水位拉到自身时间戳之前（`failedMin - 1`）确保下轮重试；文件夹清单获取失败判空跳过，宁漏删不误删。
- **时钟回拨漏同步与写回竞态**：每次连接完成眼镜时钟同步后重置 `album_sync_watermark` 为 0（下次退化为全量并靠本机 `exists` 去重），避免眼镜时钟被改写导致 `fileModified` 偏移而静默漏掉新文件；同步进行中若发生重连导致水位已被重置，抑制旧同步结果覆盖写回。
- **图库 UI 与并发边界问题**：修复「眼镜文件」远端行缺少 `GridItemSpan(maxLineSpan)` 导致行宽被挤压成 1/3 的显示 bug；封堵跨分区选择态残留误删面、Viewer 删除后分页越界崩溃窗口、裁剪中删除并发冲突，以及删除在途期间 `remoteBusy` 守卫缺口。
- **旧语义注释清理**：清除「永不删除眼镜文件」（never deletes / never does / we skip it）等过时描述，同步更新 `Roadmap.kt` 条目。

## [0.1.0] - 2026-11-10

First public release.

### Added

- **Connection**: Bluetooth connection to Xiaomi O95 AI glasses with WearAuthV2 authentication and an encrypted session. Runs in the background and reconnects automatically. On Android 13+, it reconnects through the companion device service.
- **Setup wizard**: sign in with a Xiaomi account to get the glasses key from Xiaomi cloud, or enter the key and Bluetooth address manually. Select the glasses and connect.
- **Pair new glasses**: bind reset or new glasses to your Xiaomi account without the official app.
- **Device tab**: battery and device status. The glasses clock is set from the phone on connect.
- **Capture**: take photos and videos from the phone. Capture events from the glasses button are shown in the app.
- **Gallery**: thumbnails over Bluetooth and full-size sync over Wi-Fi Direct. The app never deletes media from the glasses.
- **Audio recordings**: start and stop from the phone or with the two-finger gesture. Sync and play them in Gallery → Recordings.
- **Gemini assistant**: use the touch gesture to talk to Gemini Live through the glasses microphone. Answers play on the glasses speakers. Includes conversation history and "save a photo" by voice.
- **"What am I looking at?"**: Gemini takes a photo with the glasses camera and answers questions about it.
- **Live streaming**: the glasses push RTMP to any server (480p–1080p, 15–30 fps).
- **Live preview**: watch the glasses camera on the phone with the built-in RTMP receiver (video only).
- **Glasses settings**: camera, AI, audio and light.
- **Developer tools**: log, raw commands and an in-app roadmap (More → Roadmap).

[Unreleased]: https://github.com/lloydixn/xiaolink/compare/v0.2.1...HEAD
[0.2.1]: https://github.com/lloydixn/xiaolink/releases/tag/v0.2.1
[0.1.0]: https://github.com/mahdi-malv/xiaolink/releases/tag/v0.1.0
