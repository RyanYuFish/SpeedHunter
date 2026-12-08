# 仪表投屏

独立运行，不依赖官方 App / LSPosed。来自社区基于 `a0bb0b9` 的 3.6.x 改进，见 [`community/`](../community/)。

## 模块

| 模块 | 文件 | 作用 |
|---|---|---|
| 抓屏编码 | `mirror/ScreenEncoder` | Surface 输入 H.264；能力枚举 + profile/帧率/码率回退 + 换编码器重试 |
| AVC 封包 | `mirror/AvcFrames` | IDR 判定，只发完整帧 |
| 前台服务 | `mirror/StandaloneMirrorService` | 持 MediaProjection 令牌 |
| 协议库 | `app/libs/ridedaemon.aar` | Go 协议库预编译（`native/ridedaemon` 为源码） |
| 二维码 | `ota/MirrorRequest` + `ui/MirrorCaptureActivity` | ZXing 扫码或粘贴 URL |
| P2P | `ui/MirrorFragment` + `ota/CarP2p` + `ui/P2pAccess` | 与 OTA 同款扫描/连接/断开，权限预检、BUSY 退避、40s 窗口、poll 刷新 |
| 设置 | `ui/MirrorSettingsActivity` | 投屏档位与流畅模式二级页，默认 60fps；ROOT 端口占用清理 |
| 端口清理 | `mirror/MirrorPortCleaner` | 动态识别 10920/10921/10922 持有者（ss/netstat + /proc inode 反查），ROOT 下按 PID/包名终止 |
| 自测 | `mirror/MirrorTestActivity` | 移动条 + 实时统计 |

## 流畅度与连接

- 档位（默认 0）：25.x 高刷 60 fps / 3200 kbps；兼容 30 fps / 2000 kbps；
  20 fps / 1200 kbps；15 fps / 800 kbps；10 fps / 500 kbps。旧首选项自动 +1 迁移。
  编码器按 60→30→15fps 探测；60fps 用 H.264 Baseline Level 3.2，并让 SPS/PPS 随 IDR 发送。
- 25.x 依据：社区 ec60 包只改了仪表 XML 的 480P fps 30→60；仪表侧不读取该 XML，
  实际帧率由手机编码器决定（`docs/113`）。SpeedHunter 直接把 `MobileConfig.TargetFPS`
  设为所选档位，不依赖仪表 XML。60fps 仍需实车确认。
- 连接方式：投屏页顶部「Wi-Fi Direct 连接仪表」与 OTA 推送共用 `CarP2p`，扫描结果逐行显示
  名称 / MAC / 状态，点行即连接；建组后开始投屏直接复用该组。二维码移到「备选」卡片，
  仅在 P2P 扫描失败时扫码或粘贴 URL。服务侧仍可用二维码 MAC/名称精确匹配与错组拆组保护。
- 端口接管：ADB 实证 `com.cfmoto:io.rong.push` 后台进程持有 10920/10921，报
  `address already in use` 时先探测；占用则按 `killBackgroundProcesses` → `am kill` →
  `kill -9 io.rong.push` → `am force-stop com.cfmoto` 释放，再启动当前会话；握手阶段再冲突
  自动重连最多 2 次。需 root 授权才能强制停止后台进程；无 root 时按状态提示手动处理。
- 手动清理（投屏设置 →「会话占用清理 [ROOT]」）：进入设置页自动检测 ROOT 与端口占用，
  列出具体占用进程（PID / 进程名 / 包名）。「强制停止其他投屏会话 [ROOT]」仅在 ROOT 下可用，
  动态终止所有持有 10920/10921/10922 的进程（`kill -9` + `am kill/force-stop`），并回检端口是否释放；
  无 ROOT 时按钮禁用并提示。不硬编码单一 app，可清理其他正在占用投屏端口的应用。
- 稳定性：投屏前检查个人热点占用；高性能 Wi-Fi 锁 + 组播锁；P2P 瞬断 3 秒恢复窗口；
  地址未就绪重试 20 次；EC 会话 15 秒无出帧时保留 P2P / MediaProjection，仅重建 EC
  会话和编码器，按 60→30→15fps 自动降档；120 秒无帧总超时，旧代次回调不会误停新会话。
- 短 GOP（约 500 ms 一次 IDR）；启动 / 旋转 / 拥堵恢复额外请求关键帧
- Android 10+ 输入端限帧（避免屏幕高刷让编码器空转）
- 去掉 4 KB / 3 ms 固定等待，走 TCP 背压 + 仪表拉流节奏
- 有界队列 4 帧；队满丢待发链等新 IDR
- 每个完整拉流请求刷新写入截止时间（旧实现只在非空帧设置且不刷新 ⇒ 空闲回复沿用过期截止时间 ⇒ `i/o timeout`）
- 旋转复用同一 MediaProjection / VirtualDisplay，不重复消耗授权令牌
- 性能区约 2 s 刷新：编码 / 提交 / 发送率、仪表请求频率、TCP 写入耗时、队列深度、累计丢弃、编码器名

统计为应用端采样：发送 FPS ≠ 仪表解码/显示 FPS；无车端时间戳测不到端到端延迟。

## 使用

1. 「扫描仪表」→ 点自己的仪表行连接，等状态显示「已建组」（需附近设备/定位权限）
2. 开始投屏 → 允许**整个屏幕**共享；档位与流畅模式在页面右上角「投屏设置」图标（与清空日志同排）
3. 扫描不到仪表时再用「二维码备选」扫码或粘贴 URL
4. 卡顿：开「流畅度测试画面」，比编码率 / 发送率 / 仪表请求频率

| 现象 | 排查 |
|---|---|
| 编码率远低于目标 | 手机采集 / 编码器 / 占用 / 温控 |
| 编码正常、仪表请求低 | 仪表拉流节奏 / 协议调度 |
| 写入慢且队列积压 | 链路或接收端背压 |
| 提示 `software caused connection abort` | 车机重置单条 EC 反向通道；5.2.25 起自动按 60→30→15fps 重连，若三档均被重置则确认仪表停在投屏二维码页后重试 |
| 编码发送达标仍卡 | 仪表解码 / 显示缓冲 |
| 测试条流畅、导航卡 | 导航 App 刷新率 |
