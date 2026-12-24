## 5.3.0 (vc176) — 2026-12-25

### 接入 JeeTerm 至新 Tab「HaruKaze」；壁纸迁移；10088 切换公版密钥；全应用 Material You 与诊断动态抽屉

- **底栏与导航迁移**：移除 `nav_wallpaper` / `WallpaperFragment`，将壁纸推送迁入「应用」Tab（`RideFragment` 分区 ③ `row_wallpaper_entry` → `WallpaperActivity`，补齐 `btn_back` 与 `LogPane`、`CarNet.resolveCarHost` 移出主线程）；第 3 个底栏槽位改为 `HaruKaze`（`nav_harukaze` / `HaruKazeFragment`）。
- **10088 公开渠道与私人 SSH 严格解耦**：
  - 彻底裁撤个人私有 10088 Ed25519 Key（源码与 APK DEX 均零残留），`HaruKazeAuthKey` 内置对齐 `HaruLink 1.2.4` / `hkd 0.9.2` 的公开版默认密钥对，支持开箱即连、可选自定义公私钥覆盖与「恢复公版默认密钥」。
  - `SshLink` 移除硬编码个人公钥白名单，接受任意 SAF 导入的无口令 OpenSSH `ssh-ed25519` 私钥（私有目录 `0600`）；SSH 默认端口 `22`，设置页（`HaruKazeSettingsActivity`）提供 `22（默认）` / `443（自用）` 快捷 Chip 与 `1–65535` 自定义端口。
  - 修复 `HaruKazeClient.normalizeRemotePath` / `normalizeRemoteDir` 未拒绝 `harukaze/` 外绝对路径（如 `/etc`）的边界漏洞。
  - 保持独立 `jeeterm/` 与 `HaruLink` 仓库未修改。
- **现代仪表文件管理与终端**：
  - 新增 `HaruKazeFileManagerActivity`：默认 `10088 公开通道`（列目录、上传、下载、新建目录、受保护路径拦截删除），可一键切换 `SSH 全路径`（复用活动 SSH 会话，`userdata/**` 与 `/tmp/**` 原子上传、`chmod 777/755/644/600` 一键授权），支持面包屑导航与路径跳转。
  - 新增 `HaruKazeTerminalActivity`：深炭代码主题 `#111318`，SSH PTY 优先（自动降级 exec 行模式 / ADB 5555 后备），后台独立写线程，历史命令与快捷按键条（`Ctrl-C`/`Ctrl-D`/`Tab`/`↑`/`↓`/`停止日志`/`恢复日志`/`df -h`/`ls -la`），内联安全上传。
  - 新增 `HaruLinkKeeperService` 保链与 dump 进度通知（点击回跳 `HaruKaze` Tab），集成只读探测、全分区 7z dump 与骑行日志提取（SAF `buildDocumentUriUsingTree` 导出）。
- **车辆诊断动态抽屉与全应用 Material You**：
  - 重构 `DiagFragment` / `activity_diag.xml`：顶部精简 Hero 连接状态卡（随连接态切换 M3 容器色）+ 并排 `RS485 车型（AE5i/AE4 · 9 项）` 与 `CAN 车型（AE7 · 2 项）` 动态 `BottomSheetDialog` 抽屉；`选择模块` 升级为 M3 抽屉（SPP/BLE 切换 + 折叠 UUID 覆盖）；`诊断结果` 可折叠且新结果自动展开；`LogPane` 运行日志常驻填满剩余视口；`showFlowProgress` 改用 `LinearProgressIndicator`；目标里程与 MAC 持久化共享。
  - 统一 `activity_ota.xml`、`activity_ota_settings.xml`、`activity_mirror.xml`、`activity_mirror_settings.xml`、`activity_account.xml`、`activity_tune.xml`、`activity_custom_key.xml`、`activity_wallpaper.xml` 至 M3 `M3CardSection`（24dp 圆角、0 描边）与 `SectionIconContainer`；彻底清零裸 `<EditText>`、`<SeekBar>`（全换 Material `Slider` 并对齐步进网格防崩溃）、`<Spinner>`（换 `ExposedDropdownMenu`）、`<RadioGroup>`（换 `ChipGroup`）及旧 `android.R.drawable.ic_menu_*`。
- **验证与产物**：
  - 静态审计：私钥残留 `0`、遗留控件 `0`、API 24+ 禁用 API `0`。
  - 单测：`SafeUploadPolicyTest` 33/33、`HaruKazeAuthAndClientTest` 25/25（含回环 mock HKTP/1）；真实 `hkd.c`（`-DHK_PUBLIC_V1_DEFAULTS`）本机回环 E2E 全通过（AUTH + status `v1.2` + mkdir + put + list + get + delete + 核心路径保护拦截）。
  - 产物：`release/speedhunter-v5.3.0.apk`（V2 签名，SHA-256 `2988b49ae49d62b31bd4c802526773451b3333ee75636aa428dedf572ea699c0`）。未实车验证。

## 5.2.28 (vc175) — 2026-12-07

### OTA 推送：LOG 取证与 RST 判据修正（据 2026-12-07 车端日志取证）

- **依据**：`dist/ota-diagnostics/2026-12-07/analysis-本地镜像取证与取证方案.md`。Ghidra 反编译
  `cfmoto_P2p_server`：LOG 分支先 `send("LOG",3)`，再 `fork /bin/tar -cvf` + `waitpid`，
  之后才发长度/文件名/tar；收包循环遇 `recv EAGAIN/EINTR` 会回 3 字节 ACK。
  本地完整备份的 11-22 成功会话坐实 `start OTA → VerifyChecksum is 0 →
  Vendor_Data_Write_String is 0 → ioctl(0x4544) → 重启`，成功路径本身就会 RST。
- **`probeLog` 两阶段静默**：未见 `ustar` 魔数前等 60s（车端 fork tar 打包），见魔数后用 6s 收尾；
  只有解析到 `log_service.tar` 才算成功；只回 3B 前缀落盘留存但返回 -2、明确提示"非完整 tar"，
  不再当"拉取成功"。UI 区分 -2 提示。
- **后台 drain**：③ 发文件体期间起读线程吸收车端 EAGAIN 3B ACK（计数、不写文件、不发帧），
  发完即停并把 socket 读权交回主线程，避免 ACK 堆积反压；ACK 不作为回包/失败判据。
- **RST 不记失败**：`handleFlashAck` 识别 `Connection reset` / `Software caused connection abort`
  / `broken pipe`，记为"车端进程退出/重启，与 ioctl 刷写相容"，本次推送仍记完成，
  是否真刷入以车端 LOG / 分区为准；15s 零字节且连接未断则明确提示更接近"未触发刷写"。
- 产物：`speedhunter-v5.2.28.apk`。离线构建；未实车。

## 5.2.27 (vc174) — 2026-12-05

### 投屏：设置入口上移；ROOT 会话占用清理；移除冗余「选择仪表」

- **设置入口**：投屏页右上角「投屏设置」改为与「清空日志」同排的顶栏图标；
  「开始投屏」卡片只保留当前档位摘要与提示，不再重复放设置按钮。
- **清理冗余**：移除「开始投屏」板块的「选择仪表」按钮（服务发现备选入口）。
  P2P 设备列表（扫描仪表 → 点设备行连接）已覆盖该能力；服务侧 `SELECT` 动作保留未删，
  仅去掉 UI 入口。
- **ROOT 强制清理**：投屏设置新增「会话占用清理 [ROOT]」卡片。进入页面自动检测 ROOT 与
  10920/10921/10922 占用；按钮仅在 ROOT 下可用。点击后动态识别持有端口的进程——
  `ss -ltnp` / `netstat -ltnp` + `/proc/net/tcp{,6}` LISTEN inode → `/proc/<pid>/fd` 反查——
  按 PID `kill -9` 并按包名 `am kill` / `am force-stop`（保留 com.cfmoto 与 io.rong.push 兜底），
  最后回检端口是否释放；无 ROOT 时给出明确提示，不执行终止。
- 产物：`speedhunter-v5.2.27.apk`。离线构建；未实车。

## 5.2.26 (vc173) — 2026-12-05

### 投屏：P2P 扫描为主、二维码备选；设置二级页；强制接管被占用会话

- **连接流程**：投屏页新增与 OTA 推送同款 `CarP2p` 设备列表（扫描 / 停止扫描 / 停止连接 / 断开，
  整行与按钮均可连接），建组后直接把组主地址与已选 MAC 交给 `StandaloneMirrorService`；
  服务复用已建组，不再抢先重扫。二维码降级为「P2P 扫描不可用时」的备选，也可不用二维码直接投屏。
- **投屏设置**：仿 OTA 推送设置新建 `MirrorSettingsActivity`，档位与流畅模式迁入二级页，
  默认 60fps / 3200kbps；保留旧偏好 +1 迁移与一键恢复默认。
- **强制接管**：adb 实证 `com.cfmoto:io.rong.push` 后台进程持有 `10920/10921`，
  导致 `listen tcp 192.168.0.50:10920: bind: address already in use`。启动前先探测反向端口，
  占用时经 `killBackgroundProcesses` → `am kill` → `kill -9 io.rong.push` → `am force-stop com.cfmoto`
  逐级释放；握手阶段再遇 `EADDRINUSE` 则停止本会话并自动重连，最多 2 次，避免无限重试。
- 产物：`speedhunter-v5.2.26.apk`。离线构建；未实车。

## 5.2.25 (vc172) — 2026-12-05

### 独立投屏：修复 TCP `software caused connection abort` 直接终止

- **根因**：Go 协议栈把反向 PXC / 媒体控制通道的单条 TCP 重置当作会话致命错误，
  Android 侧收到 `fatal=true` 后立即拆除 EC 会话、释放 MediaProjection 与 P2P；
  5.2.24 的 60→30→15fps 自动降档只覆盖「15 秒未出帧」，未覆盖握手/链路重置。
- **修复**：`StandaloneMirrorService` 将 `software caused connection abort` /
  `connection reset` / `broken pipe` 等链路重置识别为可恢复错误，沿用现有
  60→30→15fps 代次隔离自动重连，不再直接结束投屏；`OnStopped` 延后 250ms，
  避免与 `OnError` 竞态抢先停会话。所有档位重试耗尽后给出明确提示。
- 静态与离线构建验证；未实车。

## 5.2.24 (vc171) — 2026-12-04

### 独立投屏：对齐几何面板的连接选择、稳定性与 25.x 60fps profile

- **P2P 选择对象**：二维码 `mac/p2pMac/p2p_mac` 大小写归一化为精确 MAC 匹配，优先于设备名；
  无 MAC 时只接受二维码 `name` 精确命中，不再自动连任意扫描到的设备。组状态回调额外校验
  组主 MAC 与二维码一致，错组自动拆组重扫；「选择仪表」弹窗列出 MAC 并标注二维码目标。
- **稳定性**：投屏前检查个人热点占用；EC 会话 15 秒无出帧自动保持 P2P / MediaProjection、
  仅重建 EC 会话与编码器，按 60→30→15fps 降档重试（几何面板 tier retry 思路）；
  120 秒无帧总超时与降档代次隔离，旧会话回调不会误停新会话。
- **25.x 60fps profile**：新增默认「25.x 高刷 60fps / 3200kbps」档；编码器按 60→30→15fps、
  H.264 Baseline Level 3.2（60fps）与 SPS/PPS 随 IDR 探测回退；Go 侧 `MobileConfig.TargetFPS`
  同步使用实际档位。旧 30/20/15/10fps 档保留，老首选项自动迁移。
- 参考：本地几何面板 v1.8.40 `CastService` / `CastP2pLink`；25.x 60fps 取证见 `docs/113`。
  实际帧率仍由手机编码器与仪表解码决定，未实车。

## 5.2.23 (vc170) — 2026-11-29

### 引导登录：修复冷启动反向同步跳过账号键

- **根因**：hook 冷启动从 `speedhunter_config.json` prime 到 `account_login=false` 后，
  `UiApp.ConfigSyncReceiver` 用 `skipAccount=true` 回拉配置，账号三键永远不被纠正。
  因此即使 LSPosed 作用域已勾选、token/userId 已刷新，`AppContext#getToken()/isLogin()`
  仍按 `ready=false` 走官方未登录态。
- **修复**：反向同步在 UI 确已保存 token 与 userId 时附带账号三键；UI 无凭证时仍跳过，
  不会冲掉 hook 侧有效凭证。`ConfigReceiver` 增加账号状态迁移日志（只记开关与长度）。
- **实测**（Android 9 / ZEEHO 3.1.0）：推送正确配置后冷启动，`getToken/isLogin`
  均 `ready=true`，SP `IS_LOGIN` 被覆盖为 true，`vehicle/list` 返回 `code=10000`。

## 5.2.22 (vc169) — 2026-11-28

### OTA 推送门控改为公开发布口径

- **解耦母包版本校验**：删除 `OtaPackVerify` 的 ⑦ AE7 母包血缘检查与内层 SHA-256
  登记表（1.00.48/1.00.61 原厂 + 自制 v1.0/v1.1/v1.2 指纹）。放行只依据包自身结构
  的六项检查，与包来源/标签/版本无关；车型门仍由车机固件内置 checkUpgradeRequirements
  判定，拒绝码按人话提示。`FACTORY_BASELINES` 保留为只读提示，不参与放行。
- **自检回显包内版本**：选包自检与推送确认弹窗新增「包内版本」行，显示
  `version_info/CustomerVersion`（如 `SW.1.00.61`，附目标 v 号）；读不到如实说明，
  不影响放行。降级门仍优先用包内目标版本。
- **bin/zip 双格式**：选包自检与两条推送通道继续收升级 zip 与裸 `GEMINI_PACK.BIN`；
  10950 推送前自动把裸 BIN 包成官方同款单条目 zip。布局提示与功能文档已同步。
- **文案清理**：从 OTA 页、包自检、通道实现与文档中移除「自制固件 / 母包血缘 /
  变砖返厂 / 本地构建路径」等私有口径，改为公开的完整性风险表述。
- 构建：debug + release 离线编译验证。静态/离线结论，未实车。

## 5.2.21 (vc168) — 2026-11-27

- OTA 包身份门控登记 AE7 FB70 SW.1.00.61 自制 v1.2 内层 SHA-256 `f14420ae…`。保留母包血缘校验；包仅通过静态身份与完整性门控，不代表实车 SSH 登录或暖启显示已验证。

## 5.2.20 (vc167) — 2026-11-26

- 按车主指示恢复 AE7 FB70 自制 v1.1 的内层 SHA-256 白名单放行。原厂与 v1.0 条目、包完整性检查和其他指纹拒绝规则保持原样。
- 包自检显示实车边界：OTA 重启曾无背光，12 V 断电后正常启动；暖启故障尚未定位。

## 5.2.19 (vc166) — 2026-11-25

### 10950 免按键改「点击触发」+ 单 BIN 直推 + 推送按钮文案随通道/刷写动态化

- **免按键开关变成纯通道选择器（m03003-1）**：`OtaSettingsActivity` 不再校验选包、
  不再启动守候——开关只写 `ota_official_channel` prefs；OFF 时仅 cancelWatch 退出等待段。
  选包与六项检查回归到点击推送按钮那一刻确认（官方 App 语义：一切动作由「立即升级」
  按钮发起）。
- **整链点击触发（m03003-3）**：推送按钮点击按 `officialChannel` 分流
  confirmOfficialPush()（10950）或 confirmP2pToolWatchPush()（10086）。
  `startOfficialWatchPush` 全仓唯一调用点=两个确认弹窗的 positive——不再存在
  Wi-Fi Direct 连上即开推的路径；守候打包提前到点击后、建组前（preparePushFile），
  连上 10950 即刻起帧。
- **按钮文案动态化（m03003-2）**：`btn_p2pToolWatch` 刷新时 setText——
  「推送与刷写 / 推送」×「免按键 10950 · 官方协议 / 默认 10086 · OTA Update 窗口」
  四态组合，进设置页切开关回来 onResume 即刷。
- **单 BIN 直推（m03003-4）**：`OtaPackVerify.isRawPack`（GEMINI 魔数 + ≥0x400）让裸
  BIN 过六项门控（OtaSocketPusher 同步换 verifyAny，10086 也收裸包）；
  `OtaOfficialPusher.wrapPackAsZip` 把裸 BIN 包成官方同款单条目 zip（<名>.ota.zip，
  本地同目录）再走 START/DATA——车端解包链路不变。参考包
  `instruction/GEMINI_PACK_card_kw_ecfull_ec60_anm_mcu_mileage_20261118_163349.bin`
  命中 AE5i 档。
- 构建：debug + release BUILD SUCCESSFUL（speedhunter-v5.2.19.apk）。**未实车**。

## 5.2.18 (vc165) — 2026-11-25

### OTA 推送设置收进二级页 + 10086 默认与 10950 兜底弹窗

- **设置入口从页内卡片改为独立二级页 `OtaSettingsActivity`**（m02767：与其他二级页
  风格一致，支持预测式返回手势）：推送页顶栏齿轮（ic_transition_push）进入；
  「允许降级 / 仅推包 / 免按键 OTA」三个 MaterialSwitch 落 prefs 持久化
  （`OtaSettings.java`，默认 SharedPreferences，默认值：降级关、仅推包开、免按键关）；
  页内 card_settings 卡片整体删除，OtaFragment 不再持有任何开关 View。
  免按键开关 on=校验已持久化的选包（路径在+六项过+文件存在+去重）后起 10950 守候，
  off=cancelWatch+stopService；回到推送页 onResume 重挂 sink 续流日志。
- **选包状态持久化**：inspectPicked / startWatchRemote / verify-remote 三处把
  `picked_path + picked_ok` 写进 prefs，设置页据此判断能否起免按键守候。
- **默认推送 10086**（m02624）：免按键 OTA 不再默认在线，按需从设置页打开；
  10086 守候失败（连续 3 次推包失败 / 5 分钟超时）两处死路点新增**兜底弹窗**
  `offerOfficialFallback`——「保持 10086（我去进 OTA Update 模式）」或
  「改走 10950 免按键」（直接接 startOfficialPush，沿用同一次选包与门控）。
- OtaFragment 三开关引用全部换成 `OtaSettings.autoFlash/allowDowngrade` 读取；
  startWatchPush 弹窗文案精简（删 11 行 10950 取证墙）。
  构建验证：debug + release 均 BUILD SUCCESSFUL（speedhunter-v5.2.18.apk）。**未实车**。

## 5.2.17 (vc164) — 2026-11-25

### 10950/10086 同级 + AE7 门控改「固件内置 + 母包血缘」

- **10950 与 10086 定为同一等级的路径**（车主 2026-11-25 指示）：10950 = 免按键免窗口
  （官方协议），10086 = OTA Update 窗口通道；界面/日志/文档移除「主/兜底」「推荐」
  分层表述，按固件与场景选用（固件太旧版本协商无回包时自然改走 10086）。
- **AE7 车型门控改由固件内置把关**：删除推送侧的 vehicleType 预判硬门（两推送器），
  1.00.48/1.00.61 固件内置 checkUpgradeRequirements 自行比对项目码（START code=2 车型
  不符），拒绝码按既有映射人话提示——车机门控即权威，客户端不再复刻一道。
- **自制固件新增母包血缘认证（包体检 ⑦ 重构）**：刷自制包前验证其母包为已验证的
  1.00.48/1.00.61 原厂——原厂包「母包即本体」直接过；自制包须是 builder 构建时锚定
  母包指纹并登记进 AE7_SELF_BUILT_LINEAGE 的版本（v1.0=母包 1.00.61 原厂，在册）；
  撤回的 v1.1 恒拒；未登记指纹的自制包判「未通过母包血缘认证」。

## 5.2.16 (vc163) — 2026-11-25

### 免按键 OTA 改开关形式 + 全车系适用（AE5/AE5i/AE4/AE7）

- **入口从「按钮+确认弹窗」改为开关**（`sw_official_push`，MaterialSwitch 卡片行，与
  「传完自动触发刷写」同款样式）：打开=守候 10950 连上即自动推（未选包/六项检查未过
  会弹回关闭）；拨回=取消守候（`OtaOfficialPusher.cancelWatch` + `OtaPushService.stop`；
  已进入传包/心跳段不可打断）。推送结束后开关自动复位。
- **适用范围扩大到全车系**：AE5 / AE5i / AE4 / AE7 系统平台一致，10950 官方协议均适用
  （车主 2026-11-25 指示）；移除界面/文档/日志中「AE7 家族新固件专属、AE5i 旧固件走
  10086」的限制表述，10086 通道降级为兜底路径。原对话框里的风险提示转为日志行
  （刷写不可逆：电量≥25%、P 档、静止）。
- AE7 .61 包自身的 vehicleType 校验（AE7/AE7PRO/FB70）保留——那是包与车型的匹配门，
  不是车系限制。

## 5.2.15 (vc162) — 2026-11-25

### OTA 免按键推送：复刻官方 App 的 10950 协议（AE7 家族新固件）

- **新通道 `OtaOfficialPusher`**：按 docs/107（官方 OTA 触发方式总纲）与 docs/108（车主
  hook 日志成功实证）实现官方 App 同款推送序列——cmd7 复位 → 版本协商 0x10000011 →
  START（车型/降级门）→ cmd6 进度（DATA 通道）→ PREPARE → DATA 64KiB×N → END（空载荷）→
  1Hz cmdFF 心跳等车机校验请求 cmd4 → 回空载荷 0x80000004 → 车机 U-Boot 刷写。
  **全程无需按键组合 / OTA Update 隐藏窗口 / 投屏**（免按键 = 官方路径 B 的本质）。
- **帧格式定案**（多源交叉：hook 日志帧算术 + 车端 Ghidra 反编译 rectData/wirteOtaData）：
  10 字节头 `[0]=0x01 [1]=通道 [2..5]=cmd BE [6..9]=载荷长 BE`；DATA 载荷 64KiB=65536
  （1597×65536+34877=104,695,869 分毫不差）；cmd6 必须发 DATA 通道（rectData [1]==0
  分支才进 otaDownloadProgressMessage）。旧 `OtaSocketPusher` 的 `[0]=0x00`/4KiB 块/
  END 带载荷均不改——旧通道按原样保留。
- **门控对齐车机真实语义**（Ghidra checkUpgradeRequirements / checkOtaVerifyRequirements）：
  每步 ACK 硬门控 `code=="1"`（2=车型 3=非P档 4=有车速 5=电量<20；cmd4 5/6/7 同族），
  车机 ACK×2 双帧按官方行为容忍（第一帧判定）；cmd7 复位为软门控（清上一场会话残留，
  无回包不阻断）；降级门、AE7 .61 车型门、六项检查 preflight、zipMd5 复检与旧通道同门槛。
- **UI**：OTA 推送卡新增「免按键推送（新仪表 · 官方协议）」按钮（确认弹窗摊开通道/格式/
  序列/红线），复用「传完自动触发刷写」「允许降级」两开关；`OtaPushService` 新增
  `startOfficialWatchPush` 前台服务路由；未建 P2P 组时自动接手扫描；完成文案协议中立化
  （官方协议=车机等校验 ack，旧通道=等 OTA Update 浮窗确认）。
- 编译：`assembleDebug` 通过。**未做实车验证**——预期由车主按 docs/107 流程在 AE7 上验收
  （先「扫描仪表」建组，再免按键推送）。

## 5.2.14 (vc161) — 2026-11-25

- 已发布版本曾允许推送 AE7 FB70 自制 v1.1。2026-11-25 收到实车仪表启动故障报告后，工作区源码已撤回该包的放行。

## 5.2.13 (vc160) — 2026-11-22

### OTA 推送支持 AE7 FB70 SW.1.00.61

- 识别 126,369,792 字节、19 个分区、73 个脚本回读校验的 `.61` OTA 内层档案。放行条件还包括包内版本和内层 SHA-256，仅收录核验过的原厂包与自制 v1.0。
- 10086 触发刷写前复检内层包。10950 发送前核对文件内容并要求 AE7 车型回报，降级仍受显式开关控制。
- 主机 JVM 已验证 `.61` 两包、旧 AE7 `.48` 及 AE5i 原厂包均通过，同尺寸未收录包被拒绝。`.61` 尚未进行实车推送和刷写测试。

### UI: 配置变更不刷新 + OTA / 壁纸 / 投屏三板块 Material You 与连接逻辑整治

- **横竖屏 / 深色模式不刷新页面**：`MainActivity` 声明 `orientation|screenSize|screenLayout|smallestScreenSize|uiMode|keyboardHidden|density|fontScale`，
  Activity 不再因转屏/深浅色切换重建；横竖屏导航改为同一份布局里底栏与 rail 只切可见性
  （`syncNavigation()`，Fragment 与页面状态零重置）。深浅色在进程启动时按系统设置定型，
  运行中切换系统主题不改页面颜色（避免「视图不重建但颜色半新半旧」）；其余二级页同步声明 configChanges。
- **OTA 推送**：五张分节卡统一为 `MaterialCardView`（surfaceContainerLow + 22dp + outline），
  按钮补 M3 图标；Wi-Fi Direct 语义重写——扫描键「扫描仪表 / 停止扫描」二态，
  设备行「连接」点击后变「停止连接」、建组后变「断开」，顶部原「断开」统一改名「停止连接」
  （连接中=取消建连、已建组=拆组）。`CarP2p` 新增 `stopScan()` / `stopConnect()`。
- **壁纸推送**：连接流程对齐 OTA（同样接 `P2pAccess` 权限预检、扫描/建连/拆组三态与设备行按钮语义）；
  卡片按钮统一 M3 图标与 tonal/outlined 层级。
- **仪表投屏**：档位改为「最高 30fps（默认）/ 20 / 15 / 10」，服务与 `ScreenEncoder` 同步放行 30fps
  并按 2Mbps（连续）/2.5Mbps（兼容）配码率，编码器不支持时仍自动回退 15fps；
  连接稳定性：投屏期间持有高性能 Wi-Fi 锁 + 组播锁，P2P 瞬断给 3 秒恢复窗口不再立刻拆会话，
  地址就绪重试从 10 次放宽到 20 次；按钮补 M3 图标、停止键改 tonal。
- 编译：`assembleDebug` 通过；未做实车验证（投屏需仪表在投屏二维码页）。

## 5.2.12 (vc159) — 2026-11-22

### 车辆诊断:修复 CAN 写里程 27 02 无应答(VCI key 链路缺 fff0 步 + seed 失效窗)

- **根因 1(协议链路缺步)**:官方安全访问实为 `27 01 → L2 fff9(VCI 回 FFA) → L2 fff0(携 seed) →
  VCI 回 fff7(4B key) → 27 02`;此前只发 fff9 就等 fff7 ⇒ 永远等不到(VCI 只回 FFA)。
  5.2.11 实测:fff7 超时 3s 后才回退本地 key。
- **根因 2(seed 失效窗)**:官方 27 01→27 02 全程 84ms;我们因 3s fff7 等待拖到 3.8s ⇒ seed 已失效,
  ECU 对 27 02 直接静默(连 7F 36 都不回)。
- **修复**:补 `l2Fff0SeedQuery(seq,seed)`(官方 0011/0015 两帧逐字节复刻,trailer=01 01+FF^XOR(seq..data));
  `parseFff7Key` 兼容 `01 00 04 key`/`01 00 00 04 key` 双布局;fff7 等待 600ms;超时本地 L1 立即发 27 02;
  27 02 静默时自动换新 seed+本地 key 重试一次。ABS 排气同链路同步修复(其 key 非 L1,无本地回退)。
- **实证**:VCI 算 key 与本地 L1 完全同型(084CCE34→B0A60AC0、0191365F→D00B3D58,官方 11-22 两对);
  自检 case19 新增(19/19)。
- ★**实车验证通过(2026-11-22 02:02)**:AE7 Pro 写里程 3114.4→1234.0 km 一次成功(fff7 key 148ms 到位,
  6E 03 09 正响应,回读一致),断电重启后回读仍为写入值 ⇒ EEPROM 持久化;0309 无 NRC22 门控/无回弹。

## 5.2.11 (vc158) — 2026-11-22

### 车辆诊断:修复长会话应答匹配漂移(10 03 假超时)+ 日志仅保留本次会话

- **根因修复(应答环形缓冲游标漂移)**:`pendingResponses` 环形上限 256 帧,溢出 `remove(0)` 后全列表下移,
  而各等待/扫描点的 mark 仍指向旧下标 ⇒ 长会话(连接 ~30s 后)应答帧落在扫描起点之前被漏看。
  11-22 实测:CAN 读版本(连接 6s)成功,CAN 写里程(连接 29s)`50 03` 应答已到却报「10 03 无应答」;
  此前 AE5i 主从切换 awaitNode(0x79) 间歇失败(11-20)同源(旧归因「从机残留态」不成立)。
  修复:引入单调虚拟游标 `pendingTotal`(所有 mark/scanFrom 存总数,`pendingIdx()` 换算真实下标),
  覆盖 probeBusTraffic/pollAwaitNode/scanNodeSince(+Debug)/authorizeEol/pollSendAwait/读版本 VIN/canExchange/
  awaitAbsSeed/requestResponse/readOdoViaDid 全部 14 处。
- **日志仅本次会话**:`DiagLogger.startSession` 记录文件偏移并清内存缓冲;导出(.log)只取会话头起的尾段;
  界面日志在每次连接时清空(文件仍全量落盘备查);分享=本次会话内存缓冲。
- 5.2.9 的 ISO-TP PCI 修复经实车验证有效(CAN 读版本已读到 VIN/HW)。
- 注:5.2.10(vc157) 为并行 OTA 会话的版本号(AE7 原厂包放行),本诊断修复顺延 5.2.11/vc158。

## 5.2.10 (vc157) — 2026-11-22

### OTA 推送：放行 AE7 车系原厂包（为 AE7 Pro 降级仪表固件）

- **背景**：车主令 —— 让 OTA 推送能正常通过 1.00.48 版 AE7 车系原版 OTA 包
  （`dist/ota_dl/B459C02AE0714789B13EE1A74F7A64BF.zip`，云端推送 MD5 426d9688… 已核对），
  用于把 AE7 Pro 仪表降级到 SW.1.00.48。此前被两个 AE5i 硬编码常量拦住。
- **`OtaPackVerify` 结构档案化**：删 `EXPECT_PACK_SIZE/EXPECT_PARTITIONS/EXPECT_MD5_POINTS`
  三常量，改 `KNOWN_PACK_PROFILES` 按内层包大小建档：128,094,208 B→19 分区/74 校验点
  （AE5i 档，行为不变）、132,042,752 B→19/75（**AE7 1.00.48 原厂包实测档**）。
  大小不在档案仍判负（宁拦不误放，确认合法新版本后加档）。
- **新增包内版本解析**：`version_info` 分区 `CustomerVersion`（如 `SW.1.00.48`）进
  `Result.packVersion/targetSw`；六项检查摘要新增「结构档案/包内版本」两行。
- **降级门改包内目标**（`OtaSocketPusher` 10950 通道）：基准从全局 `TARGET_SW=15`
  改为优先包内 `targetSw`（解析不出才回退常量）；车机版本高于包目标时默认仍拒推，
  文案带双方版本。p2pTool(10086) 主通道本就无降级门，只需六项检查过。
- **UI 新增「允许降级推送」开关**（`sw_downgrade`，默认关）：socket_l 通道守候即推/直接推送
  都接入；确认弹窗显示降级状态并追加回退警示。`OtaPushService.start` 增加
  `allowDowngrade` 参数（服务端本就读该 extra）。
- **验证**：`OtaPackVerify` 无 Android 依赖，抽出后与交付字节一同在 host JVM 直跑 ——
  AE7 1.00.48 包 6/6 全过（pushable=true，档案/包内版本正确显示）；
  AE5i 原厂 `OTA_zip_ORIG.zip` 6/6 全过（回归无损）。装机 bb7a6a9b（vc157/5.2.10）。
- **✅ 实车通过（2026-11-22 02:41 车主确认）**：SpeedHunter 将 AE7 Pro 仪表成功降级回
  SW.1.00.48，推送/刷写/启动全流程正常。

## 5.2.9 (vc156) — 2026-11-22

### 车辆诊断:修复 CAN 写里程 10 03 无应答 + 官方 VCI 密钥通道 + 日志导出 .log

- **根因修复(ISO-TP PCI)**:`ZeehoRs485Ops.canWrite` 此前发裸 UDS(`10 03 00…`),仪表将其当首帧丢弃 ⇒ "10 03 扩展会话无应答";
  现按官方 11-22 会话逐字节补 ISO-TP 单帧 PCI(`0<len>` 前缀):`10 03`→`02 10 03…`、`22 F1 90`→`03 22 F1 90…`、`27 02+key`→`06 27 02+key 00`;载荷限 1-7 字节,超长直接抛错。
- **写里程安全访问改走官方链路**:27 01 种子 → L2 `fff9` 请 VCI 代算 key → `fff7` 回 4B → `fff1` 回执 → 27 02;
  本地 `Uds.keyLevel1` 为 fff7 超时回退(已对官方 5 组种子-密钥实证一致);BLE 链路直接本地计算。
- **日志导出**:新增顶栏导出按钮(`btn_diag_export`),`DiagLogger.exportLogFile` API≥29 经 MediaStore 写入公共
  `Download/SpeedHunter/speedhunter_diag_yyyyMMdd_HHmmss.log`(无权限,完整全量),旧版本回退 app 外部目录;导出后弹系统分享。
- 自检 case18 更新为官方 ISO-TP 向量(02/03/06 PCI 四组)。

## 5.2.8 (vc155) — 2026-11-21

### 车辆诊断:合并「学卡·退出」空按钮清理(并行会话 5.2.6 工作成果)

- 删除 `activity_diag.xml` 的 `btn_diag_nfc_done`(点击只弹提示无实际操作)及 `DiagFragment` 对应监听;
学卡退出仍由各流程末段完成(`39 00 <卡类型> OFF` + 官方退出帧),异常由 `exitMasterSlaveQuiet()` 兜底,「恢复主机」按钮保留。
- 版本跳过 5.2.6/vc153 直接落到 5.2.8/vc155(5.2.6 编号留给并行会话独立提交,避免双版本同号)。
## 5.2.7 (vc154) — 2026-11-21

### 车辆诊断：AE7 Pro CAN 通道(读版本 + 写里程)

- 新增 `CAN 读版本(AE7)` / `CAN 写里程(AE7,2E 03 09)` 两按钮(里程共用既有目标值输入框)。
- 协议依据:11-19 20:37 与 11-20 21:54 官方 zscan 会话逐字节(仪表 ECU 0x714/0x794;滤镜配置 60×4+82 01/82 00;
写前缀 `01 00 96`,流控前缀 `01 00 00`+`30 08 14`);`ZeehoRs485Ops.ae7CanSetupCommands/canWrite/canUds/canFlowControl`。
- 写路径走 **0309**(AE7-25款线束UDS协议实车验证: `2E 03 09` 3B 大端 0.1km → `6E 03 09`),非 zscan 的 F2xx 工厂通道
(后者里程>49km 被防篡改 NRC 0x22 拒写——即 zscan 原生写里程失败的根因);NRC 7F 22/33/35/36 等转人话提示。
- 安全访问 27 01/27 02 密钥 = `Uds.keyLevel1`(L1),已对官方三组种子实证(6855697A→F09F4CC7 等)。
- `DiagFragment.canExchange`:单帧/多帧 ISO-TP 应答重组(FF→发一次官方流控→收 CF),等待期零额外 TX;
7F 78 pending 自动顺延。无需主从切换(官方 CAN 流程无切换帧,仪表不重启)。
- 自检 case 18(滤镜/写/流控逐字节向量),离线 18/18 通过。
## 5.2.6 (vc153) — 2026-11-21

### 车辆诊断：移除「学卡·退出」空按钮 + 当前进度同步

- `activity_diag.xml` 删除 `btn_diag_nfc_done`（原点击只弹「退出包含在各流程末段」提示，
  无实际操作）；`DiagFragment` 同步删除监听。学卡流程末段仍按既有实现发
  `39 00 <卡类型> OFF` + 官方退出帧 `0x71(byte6=0x40)`，主从异常/取消由
  `exitMasterSlaveQuiet()` 兜底；「恢复主机」按钮保留，用于单独验证主机态恢复。
- 诊断能力现状（截至本版，**未宣称新增实车验证**）：
  - 协议自检 18/18（含 `CfStream` 流式解码与 AE7 CAN 向量，主线合并后）；VCI L2/L3 与 CF/ED 帧逐字节对齐实抓。
  - 官方 VCI SPP：VIN/DTC/数据流台架链路已通；写里程 EOL 0x4F 实车通过（断电回读不回跳）。
  - v5.2.0 双传输：`DiagLink` 抽象 + BLE-RS485 透传（TD5322A 等），BLE 模式拒绝 ABS 排气；
    **TD5322A 实机未验证**。
  - EOL 授权静态厂钥对优先、失败回退动态挑战（跨车型）；学卡/删卡/清码/读版本/ABS
    排气等主从类流程仍待逐项实车验证。

## 5.2.5 (vc152) — 2026-11-18

### 2026-07-02 前的压弯不回填：门控改为逐事件判定

车主令：AE5i Pro 在 2026-07-02 及之前**仍然提供急刹数据、从未提供压弯数据**，
但 SpeedHunter 不会回填这段日期的压弯。

**接口实测**（AE5i Pro `358122500143678`）：

| 字段 | 2026-06 | 2026-07-01 | 2026-07-02 | 2026-07-03 起 |
|---|---|---|---|---|
| ridetrack `brakesTimes` | 153/169 趟 > 0 | 67 | 116 | 0 |
| ridetrack `bendingTimes` | 0 | 0 | 0 | 0 |
| myRideInfo `brakesTimesDay` | 73 / 46 / 37 … | 67 | 116 | 0 |
| myRideInfo `bendingTimesTotal` | "0" | "0" | "0" | "0" |
| analyse `brakesTimes` | 1814 | — | — | 202（7 月） |
| analyse `bendingTimes` | 0 | — | — | 0 |

**根因**：`RideFill.serverManaged(node, "bendingTimes", "brakesTimes")` 把急刹与
压弯放进同一个判定。急刹有真值 ⇒ 整趟判成「云端在统计」⇒ 压弯不写、也不进
day store，连带 myRideInfo / analyse 的月度压弯全部没有数据源；2026-07-03 起
急刹也变 0，门控才放行 —— 所以 7 月 2 日前的压弯永远是 0。

**修复**：

- `serverManaged` → `eventManaged(node, countKey)`，逐事件调用：
  - 压弯：flag=true 或计数 > 0 才保服务端值；否则回填（云端从未下发）。
  - 急刹：flag=true 或计数 > 0，**或日期 ≤ 2026.07.02**（`SERVER_BRAKES_LAST_DAY`）
    保服务端值；其余回填。
- ridetrack：任一事件归我们就进 day store（`!brakesManaged || !bendsManaged`），
  两项都归云端（AE7 形态）才跳过。
- myRideInfo：压弯用响应级 `bendingTimesTotal`；急刹逐日判 + 日期兜底
  （响应里没有 `brakesTimesTotal`）。急刹额外受车型级信号保护：`bendsManaged`
  （AE7 的 `bendingTimesTotal`=1376）为 true 时急刹一律不动，避免把 AE7 真 0
  的月份填成假急刹。
- analyse：`brakesTimes` / `bendingTimes` 各自判，不再合并；同样用 `bendsManaged`
  兜住急刹的车型级判定。

**离线预估**（`tools/ride/eval_traj.py` 复刻 Java 参数跑真实轨迹）：
2026-06 可回填压弯 **534 次 / 29 天**，2026-07 **287 次 / 21 天**
（7/1–7/2 共 50 次）。修前这些天全为 0。

**注意**：这些天的账本需要重新灌一次 —— 打开官方 App「我的骑行 → 历史轨迹」
把 2026-07 之前的月份各翻一遍，`ridetrack_v2` 才会把轨迹喂给 day store。

## 5.2.4 (vc151) — 2026-11-18

### 总压弯改为本车全生命周期口径（17:27 车主令）

**口径**：对照 AE7 官方显示逻辑，「我的骑行」顶部总里程旁的压弯次数 =
**本车记录的总压弯次数**，而不是当前响应（当月）的累加 —— 换月查看时
单月和会把总数缩回去。

**实现**：

- `RideDayStore` 新增 `totals()`：遍历 day store 目录全部 `*.json`，
  返回 `[急刹总和, 压弯总和]`。
- `RideFill.fillMyRideInfo`：写 `bendingTimesTotal` 时用
  `max(dayStore 全店压弯和, 响应当月和)` —— store 有账本就是全生命周期
  值；store 空（未建账）时退回当月和。门控 guard 不变：
  `!serverManaged && 值>0 && 与服务端不同才写`。
- iOS `ZeehoRideFill.js` 同步：新增 `totalBendsAllTime()`，
  `$persistentStore.allKeys` 可用时枚举 `zeeho_day_*` 键累加 `st.d`；
  无 `allKeys` 的环境返回 null 退回当月和。日志输出
  `bendingTimesTotal=N (all-time, month sum=M)`。

**验证**：iOS 桩测 PASS（brake=2 bend=17，参数 A_MIN=1.2/BEND_CUM_MIN=50/
BEND_MIN_KM=3 不变）；Android 构建 v5.2.4 成功。换月查看不再缩数：
total 取的是持久化 day store 全量，与响应月份无关。

## 5.2.3 (vc150) — 2026-11-18

### 根因修复：爱加密壳导致业务 hook 全哑，改延迟安装（16:48 车主令，真机取证）

**现象**：v5.2.0~v5.2.2 三轮门控改完后，AE5i Pro 依然不回填 —— 真机日志
取证发现三轮代码**根本没执行过**。

**根因**：ZEEHO App 3.1.0 是爱加密加固壳：base.apk 的 classes.dex 只有
13KB（stub），真实 11 个 dex 运行时才解密。`handleLoadPackage` 期对业务类
（okhttp3 等）做 `Class.forName` 必然 ClassNotFound，`hookIfExists` 记
skip 后**永不重试** ⇒ NetPatch/RideFetch/OTA/Mqtt/车漆 hook 全部没挂上，
`tapi.zeehoev.com` 业务响应从未被拦截。唯一例外的 AccountSession 早就
注释过它延迟到首个 `Activity.onResume` 才挂 —— 这就是铁证。

**修复**（`MainHook.deferUntilRealDexReady(what, install)`）：hook 框架类
`android.app.Activity#onResume`（爱加密不搬框架类），首个 com.cfmoto
Activity 出现时一次性触发安装；框架 hook 装不上则兜底立即执行。
RideFetch / NetPatch / ArtColor / Mqtt / Ota 五个依赖真实 dex 的安装改为
延迟；纯框架类的 hook（RideHooks/BleHooks/CustomKeyForce/OtaSocketTrace）
保持 attach 期。

**真机验证**（Lenovo L78011，车主账号，AE5i Pro 当前车）：

- 日志出现 `[Init] real-dex ready -> install NetPatch @ SplashActivity`、
  `[Net] hooked okhttp3.Response$Builder#build` —— 响应 hook 首次真正挂上。
- 历史轨迹 tab → ridetrack_v2（pageSize=200 生效）：`days=16 rides=85
  dayStore=16`，85 趟全部回填（如 11.02 b11/d20、11.04 b7/d30），
  `[Net] patched … fill{rides=85 days=16} (1,010,443 B)`。
- 冷启动重开「我的骑行」：`myRideInfo done: filled 33 over 18 records,
  total: bendingTimesTotal=170`，页面实际显示 **压弯 170 次**、
  总里程 222 km（服务端真值未动）。
- 重入现象（良性）：App 侧对 patched 响应再 build 会再次进 hook，此时
  数据已带我们写的值 ⇒ `serverManaged` 判定成立、跳过重填，值保持。

**体验说明**：day store 持久化在 `speedhunter_days/`。装新版本后**首次**
打开统计页时若本会话还没拉过历史轨迹，页面可能先显示 0；进一次
「历史轨迹」tab（或下次冷启动）即完成建账并持久生效。

5.2.2 (vc149) — 2026-11-18

### 回填门控第三次修订：按车型隔离，删光全局状态（16:26 车主令）

**背景**：车主账号**同时拥有 AE7 Pro（云端有压弯数据）与 AE5i Pro（云端
恒 0）**。v5.2.1 的跨响应记忆 `sCloudNativeStats` 是账号级/进程级信号 ——
AE7 的 flag/总数把全局信号置成「云端在统计」后，切到 AE5i Pro 仍不回填。
v5.2.0 的 `scanStatsFlag` 全树扫描与上午版 `VehicleModel` 车型兜底同理：
多车型账号里任何账号级信号都会被 AE7 毒化。

**v5.2.2 修复**（`RideFill.serverManaged`，车主令「彻底修复」）：

- **删除跨响应记忆与全树扫描**，零全局状态，不看任何非目标响应。
- **逐 fill 点、只看当前响应自己的数据**：ridetrack_v2 / myRideInfo /
  analyse 都是按当前车辆查询的接口，响应天然单车，其它车型结构上混不进来。
- 判据：节点 `cyclingEventStatisticFlag=true` 或计数 **>0**（ridetrack
  逐趟 `bendingTimes/brakesTimes`；myRideInfo `bendingTimesTotal/…Total`；
  analyse 周期值）⇒ 云端在统计**这辆车**，事件字段保服务端值（含不进
  day store）；全 0 / 缺失（AE5i Pro 实测形态）⇒ 回填。
- 决策表用实车抓包核验：AE5i Pro ridetrack 6 趟全 unmanaged ⇒ 填；AE7
  形态（计数>0 / flag=true）⇒ 保服务端值。详见
  `docs/features/ride-calibration.md` §11（已重写）。
- 取舍（车主令取向）：AE7 个别 0 值趟/月份会被 GPS 估算回填 ——「0 分不清
  没统计还是真 0」，宁可回填。AE7 的趟不进 day store ⇒ 不经账本污染
  AE5i 的日/月汇总。

iOS 本轮无改动：16:01 已整体撤回门控（一律回填），多车型账号不受影响。

## 5.2.1 (vc148) — 2026-11-18

### 回填门控重设计：按云端是否下发总压弯次数（16:01 车主令）

**背景**：v5.2.0 实机反馈 AE5i Pro 无法回填急刹/压弯 —— ride 类响应
（ridetrack/myRideInfo/analyse）不带 `cyclingEventStatisticFlag`，门控落到
`!VehicleModel.isAe5i()` 兜底，而实机车型缓存未解析为 AE5I ⇒ 判成原生统计。

**新判据**（`RideFill.scanCloudBendTotal`）：不看车型、不看 flag ——

- `fill()` 入口（一切写入之前，纯服务端原始值）深度扫描响应树，精确匹配
  `bendingTimesTotal`（myRideInfo 全量）/ `bendingTimes`（analyse 周期），
  出现 **>0 真值 ⇒ 云端在统计 ⇒ 不回填**；字段在但全 0（AE5i Pro 抓包实测
  形态，`capture/web/`）⇒ 回填；本响应无这两字段 ⇒ 沿用跨响应记忆
  `sCloudNativeStats`，无记忆时默认回填。
- `cyclingEventStatisticFlag` 降级为日志参考；`VehicleModel` 兜底移出回填门控
  （里程/极速 isZero 补零、能力位改写等既有用途不受影响）。
- 门控作用面不变：ridetrack b/d、myRideInfo 日汇总、analyse 月汇总、
  day store 记账；细节与边界见 `docs/features/ride-calibration.md` §11。

## 5.2.0 (vc147) — 2026-11-18

### 回填门控收紧 + 诊断页 BLE 透传模块适配（TD5322A 等）

**① 回填门控收紧**（车主 14:16 令：只对官方不提供该数据的车 型主动回填）：

- `RideFill.fill()` 兜底从 `VehicleModel.isAe7()` 改为 **`!VehicleModel.isAe5i()`**：
  `cyclingEventStatisticFlag` 缺失时，仅确认 AE5i（含 AE5i Pro，VIN 前缀
  `3581225`）才回填急刹/压弯；**未知车型默认不回填**（宁缺勿错）。
- 服务器明示 flag（true/false）仍最优先，AE7 类照旧不回填，AE5i 照旧回填。

**② 诊断页双传输**（TD5322A 等 BLE-RS485 透传模块）：

- 新增 `diag/DiagLink.java` 传输抽象（Listener 七回调 + 发送/生命周期 API），
  `VciSppLink`（官方 ZSCAN VCI SPP）实现之；`DiagFragment` 全部操作改走接口。
- 新增 `diag/BleRs485Link.java`（~600 行）：BLE GATT 透传 → RS485 总线。
  - **UUID 无公开资料**（TD5322A 查无文档）：内置四档识别 —— 手填覆盖 >
    NUS(6E400001/02/03) > FFE0 服务 FFE1 单特征双用(HM-10 式) > FFF0 族 >
    自动发现（恰好一服务一写一通知，允许同一特征既写又通知 —— 补齐
    obd-diag Kotlin 参考实现的缺口）；「选择…」对话框高级区可手填
    service/write/notify UUID（支持 4 位短 UUID 如 `FFE0`）。
  - 连接链：connectGatt(TRANSPORT_LE) → MTU 185 → 服务发现 → CCCD 订阅
    （INDICATE 属性优先，API33+ 新签名）= 通道就绪；总超时 15 s。
  - 就绪探针：`eolBatteryVoltage()`（F4 50 只读）等 1.8 s 任意 RX ——
    探到车才报「已连接」，不探到则提示检查车辆上电/A-B 接线。
  - 接收：`CfStream` 流式增量解码（任意分片/粘包/夹垃圾重同步，缓冲上限
    4 KB）→ 合成 DataFrame 喂既有 `pendingResponses` 等待机制，所有既有
    诊断操作（学卡/删卡/读版本/读 DTC/清码/写里程…）无需改动。
  - 发送：64 深队列 + 单 writer 串行；按 MTU-3 分片；NO_RESPONSE 15 ms
    间隔 / DEFAULT 等 ACK（1.5 s 超时）。`cmd68` 剥 VCI 三字节通道前缀后
    直写 RS485 帧；FFA/心跳/轮询/VCI 会话配置全部 no-op（**故意无自动
    轮询**：F4 探针会打乱写里程等 F4 节点多帧序列）。
  - `supportsVciKey()=false`：**ABS 排气按钮在 BLE 模式下明确拒绝**
    （L2 fff9/fff7 安全 key 由 VCI 内部计算，透传做不到），提示需官方 VCI。
- 新增 `diag/CfStream.java` + 自检 #17（垃圾 3B + 跨块半帧 → 2 帧还原）；
  协议自检 **18/18 通过**（host javac+java 实跑验证，非仅编译；合并后新增 case 18 = AE7 CAN 向量）。
- **模块选择器**：MAC 框旁「选择…」按钮 → Material 对话框：传输切换
  （官方 VCI SPP / BLE 透传）+ 设备列表（SPP=已配对；BLE=扫描 12 s，
  名称含 TD/5322/485/BLE/JDY/HM/UART 加 ★）+ 高级 UUID 手填；选择结果
  SharedPreferences 持久化，重启自动恢复。BLE 扫描权限运行时请求
  （31+ BLUETOOTH_SCAN / 30- ACCESS_FINE_LOCATION，码 402；manifest 早已声明）。
- ⚠️ **TD5322A 实机未验证**：无公开 UUID 资料，多 profile + 自动发现 +
  手填三重兜底；官方 VCI 路径行为不变（同一 Listener，无回归面）。

## 5.1.0 (vc146) — 2026-11-18

### 骑行算法多样本定参 + 车型门控回填

**参数**（依据 `docs/features/ride-calibration.md` §10，权威评估器
`tools/ride/eval_traj.py` 在 5 趟 ≥3 km 长骑上总误差最小）：

| 参数 | 旧 | 新 |
|---|---|---|
| `DEF_BEND_CUM_MIN` | 60 | **50** |
| `DEF_BEND_MIN_KM` | 2.0 | **3.0** |
| `BRAKE_A_MIN` | 1.04 | **1.20** |
| `DEF_BEND_V_MIN` | 20 | 20（不变） |

- 旧参数只精确命中其标定样本（47.2 km 趟 5/13），其余长骑系统性少算压弯
  （26.3 km 趟 13→5）、多算急刹（26.3 km 趟 5→10）。新参数 5 趟压弯
  总 |err| 23→15、急刹 9→5。
- ⚠️ **升级后请在「压弯标定」页重置参数**：旧版本滑块落盘值会遮蔽新默认值
  （`RemoteSettings` 存量优先）；随后「清空 day store 再回填」重算汇总。

**车型门控**（车主令：服务器报文不存在急刹/压弯统计的车才主动回填）：

- `RideFill.fill()` 在 `NetPatch.walk` 改写能力位之前读原始
  `cyclingEventStatisticFlag`；为 true（AE7 类，服务端写真值）时
  **不再回填** brakesTimes/bendingTimes（ridetrack / myRideInfo / analyse /
  day store 四处全部门控），flag 缺失时按 `VehicleModel.isAe7()` 兜底。
- AE5i 类（flag=false，字段恒 0）行为不变：照常回填。
- 里程/极速的 isZero 补零不受门控影响。

iOS 端 `ZeehoRideFill.js` 同步（参数 + 门控 + 桩测期望 2/17，见
`SpeedHunter-iOS/docs/changelog.md`）。

### Material You 视觉整改

Android 12+ 继续走系统 Monet 动态取色（`DynamicColors` 已在位）；本版补齐
静态兜底主题的夜间模式与残余硬编码色：

- **夜间模式（-night）**：新增 `values-night/styles.xml`（深色玫瑰 tonal 兜底
  主题：surface #1A1112 / primary #FFB3B4 等）与 `values-night/colors.xml`
  （warn 系列夜间色）。此前 DayNight 主题只覆写浅色值，夜间呈「半明半暗」。
- **warn 横幅语义色**：`values/colors.xml` 新增 warn_container/warn_stroke/
  warn_icon/warn_title/warn_body；`bg_warn` 与 OTA 页三处琥珀文字改引语义色。
- **tonal 容器底**：`bg_log_pane`/`bg_chip`/`bg_inspect` 改为
  colorSurfaceContainer(High) 角色，随主题换色。
- **硬编码色清零**：布局/菜单 8 处（5×#1A1111 文字、3×OTA 琥珀）与 2 处
  Java（`LogPane` 日志文字、`RideFragment` chip 文字）全部改主题属性
  取色；chip 文字改按三态跟随 colorOn{Primary,Secondary,Error}，修复夜间
  白字亮底不可读问题。grep 校验 layout/menu 已无硬编码 hex。

## 5.0.1 (vc145) — 2026-11-18

### 引导登录根治：`Authorization` 缺 `Bearer ` 前缀

**脱壳取证**（11 个明文 DEX / 45 MB，从 `com.android.okhttp.Response` 侧 dump）：

```
VehicleFragment.observeData  (LiveData 收到 ResultState.Error)
  → BaseFragment.onInitError(ApiException code=401)
    → ToastUtils.showToast → Resources.getText(0x7f130b1e = string/token_error)
      "登录已过期，请重新登录"
```

沿异常链上溯：`CustomException.handleException(Throwable)` 的入参是
`retrofit2.adapter.rxjava2.HttpException: HTTP 401`，而 401 的请求头是：

```
Authorization: 4cf9a649-cf4c-41ea-bda5-b1ee0ba79c77      ← 裸 token，无 Bearer
```

同一 token 手工请求对比（服务端行为）：

| 请求头 | 结果 |
|---|---|
| `Authorization: Bearer 4cf9a649-…` | **200** |
| `Authorization: 4cf9a649-…` | **401 Unauthorized** |

受影响接口（全部 `/v1.0/app/cfmotoserverapp/**`）：
`vehicle/list`、`vehicleSet/blueToothServiceCode`、
`vehicle/navigation/address/list/0`、`mine/setting/userMuteStatus/{uid}`、`app/ota/v2/red-point/content`。

**根因**：官方 App 3.1.0 把 `AppContext#getToken()` 的返回值**原样**写进
`Authorization` 头，不做任何补前缀处理。模块注入的是裸 token，于是整条
App 网关链路 401。`vehicle/list` 失败 → `CarViewModule.loadCarList` 抛
`ApiException(401)` → 极车页 `onInitError` → 弹「登录已过期，请重新登录」。

**修复**：`AccountSession` 的 `getToken` 分支返回 `"Bearer " + token`
（幂等，已带前缀不重复加）。改后：401 从 11 → **0**，`token_error` 归零，
极车页正常显示车辆名/电量/续航，`我的`页显示真实账号（昵称、极核号、积分、签到）。

### 3.1.0 适配（爱加密加固）

| 问题 | 现象 | 修复 |
|---|---|---|
| `AppContext` 会话方法是 **native** | attach 阶段 `Class.forName` 必失败 | 延后到首个 `Activity.onResume`；且 3.1.0 这些方法**带参**，按名挂全部重载 |
| 业务类整体未解密 | `com.tencent.mmkv.MMKV` 等全部 skip | MMKV hook 同样延后到 onResume |
| okhttp 来自 **boot-okhttp** | `okhttp3.*` 三候选全 ClassNotFound，`account inject=0` | 补 `com.android.okhttp.Request$Builder` / `Response$Builder` |
| `peekBody` 是原生 `long` | `XposedHelpers.callMethod` 装箱成 `Long` → NoSuchMethodError | 反射 `getMethod("peekBody", long.class)` |
| 多进程共享外部目录 | `io.rong.push` 把主进程刚 prime 的 `account_login=true` 写回 `false` | 只有主进程（`packageName == processName`）可写配置 |
| 反向同步冲掉凭证 | UI 空 prefs 覆盖 hook 侧有效 token | `CONFIG_SYNC` 一律 `skipAccount`；清除/登出仍 `forceConfirm` |

### 挂载判定（上一版遗留问题一并修正）

- **删除**刷新按钮的 `launchTargetApp`：4.9.7 会自动把用户从模块踹到极核 App。
- 新增**注入心跳** `speedhunter_hook_alive`（`pid,timestamp,ver`）：UI 读文件即判定
  「模块注入过」，**与官方 App 是否在运行无关** —— 这是「作用域勾对了却提示未挂载」的根因。
- 刷新按钮：只探测、不跳转；PONG 为第二通道，两者都无才判未挂载。

### 保留的兜底

`ExpiredToastFilter`：拦截 XToast（`com.zeeho.constant.toast`，走
`WindowManager.addView` 而非 `Toast`）的「登录已过期」浮层。
根治后已不再触发，保留防第三方服务端异常时刷屏。

## 4.9.6 (vc140) — 跨车型 EOL 动态授权回退

- 诊断 EOL 授权:静态厂钥对(黄金实证)任一步无 FC 81/82 应答时,自动回退协议总汇 §3.2.1 动态挑战授权(帧① F4 09 01 0100… → FC 81 挑战 4B → 帧② 02+挑战+challenge×2023 → FC 82);proof 由车辆自身挑战计算,车型无关,为 AE7 Pro 等 Gemini 同架构车型同步写里程做兼容铺垫。
- AE5i 实车行为不变(静态对仍优先)。评估文档见 obd-diag 工作日志 2026-11-18。
## 4.9.6 (vc140) — 跨车型 EOL 动态授权回退\n\n- 诊断 EOL 授权:静态厂钥对(黄金实证)任一步无 FC 81/82 应答时,自动回退协议总汇 §3.2.1 动态挑战授权(帧① F4 09 01 0100… → FC 81 挑战 4B → 帧② 02+挑战+challenge×2023 → FC 82);proof 由车辆自身挑战计算,车型无关,为 AE7 Pro 等 Gemini 同架构车型同步写里程做兼容铺垫。\n- AE5i 实车行为不变(静态对仍优先)。评估文档见 obd-diag 工作日志 2026-11-18。\n\n## 4.9.5 (vc139) — 2026-11-18
- **恢复主机功能(新增按钮)**:发送官方退出帧 0x71(byte6=0x40)→被动等 0x79(2.5s)→0x80→0x88(VIN)
  验证主机寻址恢复(25s 窗,官方首批应答可延迟 ~21s);三态结果(已恢复 VIN/退出已确认待自动恢复/无应答),
  附从机超时 ~1min 自动恢复与断电兜底提示。主从切换"状态未知"对话框中止路径同步指引该按钮。
- **主从切换鲁棒性对齐官方(m01771)**:切换开道后增加 1.5s 零 TX 总线车流探测(仅记录:主机广播在线/
  静默可能从机残留),0x89×5 诱导序列照官方从任意状态发送——无论仪表当前主机/从机态均执行同一序列。
- 恢复主机流程同样先探测(结果文案区分"可能本就主机态"与"从机/休眠")。

## 4.9.4 (vc138) — 2026-11-18
- **读版本"不可能的 miss"取证(全部静态排除)**:04:19 会话车辆全部应答(0x27→0xa7 HW.1.00.00/SW.1.00.02、
  0x14→0x94 HW.1.04.03/SW.1.01.15、0x17 空正响应、0x88 VIN ~24s、0x79 退出应答),帧已入 pendingResponses、
  离线用真实编译类逐字节复现 parseStream→extractCfFrames→Rs485.decode→node/前缀全命中、StreamDecoder 任意
  分片(含逐字节)喂入全部正确、256 帧裁剪未达、时间窗覆盖(TX#2 后 54ms 应答在窗内)——运行时仍报无应答,
  矛盾未解,转为仪器化定位。
- **scanNodeSinceDebug 超时诊断(核心新增)**:pollAwaitNode 超时后逐帧输出未命中原因(mark/size/每帧
  cmd/CF 节点/前缀判定/"??应命中却未命中??"),日志标签 SCANDBG;下次实车复测可直接读出真因。
- **官方 04:22 zscan 复抓对齐**:退出帧 0x71 byte6=0x04→0x40(确认=0x04/退出=0x40 分帧,VERSION_EXIT_71
  独立常量);VIN(0x88)与确认 0x79 官方首批应答延迟 ~21s → 不再阻塞 2.5s,改流程末被动收取;单 DID 重试窗
  1200→1500ms(0x27 首应答实测 1.34s);0x17 空正响应显示"(空应答)"不再误显 hex。
- 自检 case 16 升级:确认(04)/退出(40)分帧断言,16/16 PASS。
- 写里程 EOL 0x4F 路线同期间实车验证通过(断电回读不回跳+云端可读)。

## 4.9.3 (vc137) — 2026-11-17
- 诊断文案/时序按车主实车观察修正:主从切换实际成功(状态未知对话框时仪表也已切从机);黑屏=从机模式下长时间不写入的超时自动恢复(约1分钟自愈),非切换失败。
- 切换完成/状态未知对话框改从机超时语义,并催促尽快确认(从机超时预算约1分钟);0x17 广播日志改"从机上线信号";无 0x79 时 0x17 等待 12s→8s 收紧总耗时。
- 扩展读取/读DTC/写里程各执行前置说明去"仪表黑屏重启"改"进入从机模式;超时未写入会自动恢复";"EOL 动态授权"改"官方静态对"(4.9.2 已改静态对,文案同步)。

## 4.9.2 (vc136) — 2026-11-17

- **根因修复:主从切换后总线死亡 → 全部后续操作无效果(m01237)**。对 11-17 三段失败会话与两份官方黄金抓取
  逐字节比对后定位:官方在 0x71 之后到下一次有意写入之间**完全静默**(VCI 主动推送 0x79/0x17/FC 全部应答,
  总线保持存活、仪表不重启);而我们在等待期与用户确认对话框期间仍以 150ms 轮询 + 200ms 状态轮询 + 3s 心跳
  刷总线,扰乱从机切换 → 仪表黑屏重启 → 总线死 → 写里程/读版本全部无效果。
  - 所有等待循环改**被动扫描**(pollAwaitNode / requestResponse / pollSendAwait / awaitAbsSeed / readOdoViaDid):
    等待期零 TX,仅保留官方同款「写前 2-3ms poll+write 对」。
  - officialMasterSlave:0x71 后**不再恢复心跳/轮询**,直到执行段/退出帧(exitMasterSlaveQuiet)/异常路径才恢复;
    切换确认对话框文案改为「仪表无需重启;黑屏请中止」(黄金抓取:切换后总线存活)。
- **读版本整流程重写(官方 02:24 黄金抓取逐字节)**:此前误用删卡切换帧(0x89 载荷 15…20 + 0x71(20) +
  158/112 节奏)——三者全错。官方读版本是**总线寻址扫描,不做主从切换、仪表不重启**:
  新常量 VERSION_SCAN_89(64B 含节点表 80/90/a0/b0/c0,时间戳域会话内恒定可重放)、VERSION_CONFIRM_71/
  VERSION_EXIT_71(byte6=0x04)、VERSION_SCAN_DELAY_MS=1107(均匀节奏,区别于删卡 158/112/1105/1107);
  流程 = 开道 → 0x89×5@1107ms → poll+0x71(04) → 被动等 0x79 → poll+0x80 → 被动等 0x88「000F01+VIN」 →
  逐节点 22F193/F195(应答节点=查询|0x80,重试×3)→ poll+0x71(04) 退出;节点名标注(0x27 控制器/0x14 仪表);
  0x22/0x21 官方读取也常静默,结果区不再误报为故障主因。
- **EOL 授权改静态对直发(黄金删卡会话实证)**:官方直接发 F4 09 01 E33A…/F4 09 02 AFC0…,车辆回 FC 81/82
  即成功;FC 81 内 4B 挑战是随机值(实见 2f985e45),与静态对无关。authorizeEol 静态优先,挑战仅记录。
- 自检 case 16:读版本常量向量(0x89 64B 载荷域 + 0x71(04) + 1107ms),16/16 PASS。

## 4.9.1

- **写里程全程进度框 + 成败确认(m01165)**:每阶段实时显示(①主从切换 → ②EOL 动态授权 → ③07D0+写前回读 →
  ④0x4F 写入 → ⑤写后回读 → ⑥退出),带已用秒数;日志同步打点(+x.xs);结束弹「成功(回读=目标)/已写入值不符/
  已发送回读无应答/未确认」判定 + §十.3 断电回读提醒。主从切换失败/执行段失败现在也弹错误对话框
  (此前只写日志,车主无从判断成败)。
- **读版本加进度与总线静默诊断(m01190)**:0x80+全部节点 22F193/F195 均超时时,结果区附排查提示
  (主从切换后仪表重启窗口约1分钟 / L3 失活断开重连 / 上一流程未退出从机模式断电恢复)。
- 流程阶段耗时基准(代码常量):主从切换 ~8-20s(0x89×5 节奏 158/112/1105/1107ms + 0x79≤4s + 0x17≤8-12s);
  写里程执行段各步超时上限 2.5-3s,典型全程 15-30s(含两次确认)。

## 4.9.0 (vc134, 算法定稿) — 2026-11-16 23:33

- **急刹阈值精确命中真值**：`BRAKE_A_MIN` 1.0 → **1.04**。车主追加「以此次长记录为目标优化」后，
  按 47.2 km / 732 点样本标定：1.0 会多算 1 次（a=-1.028 的 37→0 km/h 低速刹停），
  1.04 排除它且保留最弱真值候选 a=-1.051；1.06 又会掉到 4 次。
  最终 `brake=5`（真值 5）、`bend=13`（真值 13），**两端均精确一致**。
- **iOS 同步**（`SpeedHunter-iOS/scripts/ZeehoRideFill.js`）：`BEND_CUM_MIN` 15→60、
  新增 `BEND_MIN_KM=2.0`、`CALIB_FACTOR` 2.5→1.0、`countBrakes` 改为逐段减速度
  （A_MIN=1.04 / A_MAX=5 / MERGE_SEC=10 / GAP_MS_MAX=25000），与 Xposed 逐行等价。
- **桩测**：新增 `SpeedHunter-iOS/scripts/debug/test_ride_calibration.js`
  （Shadowrocket 全局桩 + 47.2 km 真值样本），两端同输出 `brake=5 / bend=13` → PASS。
- 标定口径（车主明示）：**此后一律以链接 ridetrack_v2 服务端原值为真值**；
  App 界面显示可能被回填污染，不再采信。
- `tools/ride/eval_traj.py` 同步新算法与默认参数（cum=60 / A_MIN=1.04 / 短行程 <2km 判 0）。
## 4.9.0 (vc134) — 2026-11-16

- **骑行指标按车机 IMU 真值重新标定**（压弯 / 急刹），首次拿到「同一条轨迹 + 原厂值」对照：
  AE7 Pro 47.2 km / 732 点 / 121.7 min，车机上报 `acc=3 brake=5 bend=13`。
  - **压弯 `BEND_CUM_MIN` 15 → 60**：同一轨迹 cum=15 算出 66 次（虚高 5.1 倍），
    cum=60 恰好 **13 次**，且命中 run 的累计转角全在 62–89°（完整大弯）。
    61 条真实轨迹合计密度 120 → **30 次/100km**，与 IMU 的 27.5 同档。
  - **`BEND_MIN_KM` 1.0 → 2.0**：AE7 1.2 km 短程真值 0，cum=60 下仍会误报 1 次（小区掉头）。
  - **急刹算法重写**（`BrakeDetector`）：旧实现用「点数窗口」（5 点 = 实际 50 秒，
    因轨迹是 10 秒/点）+ `A_MIN=0.5` + `CALIB=2.5` 乘回去，47.2 km 样本算出 **70 次**
    （真值 5）。新实现逐段算物理减速度、按 10 秒时间合并、`A_MIN` 提到 **1.0 m/s²**、
    `CALIB` 改 **1.0**，同一轨迹输出 **6 次**。新增 `BRAKE_A_MAX=5.0` 丢 GPS 跳点。
  - **加速不回填**（保持现状）：`accelerationTimes` 是车机 IMU 上报的事件数，
    58 条样本验证与 GPS 派生算法无关，硬填只会更差。
- **取证与标定工具**：`tools/ride/fetch_ridetrack.py`（签名直取 `ridetrack_v2`，
  踩坑记录见文档：sortedQuery 不能 URL 编码、vinNo/userId 用明文、startTime 必填）、
  `tools/ride/eval_traj.py`（离线复刻 Java 算法并对照真值）。
- 文档 `docs/features/ride-calibration.md`：数据来源、采样率真相、参数扫描表、边界。
- ⚠️ iOS 侧 `ZeehoRideFill.js` 仍是旧默认（cum 15 / calib 2.5），本次未同步。

## 4.8.9

- **按车型门控 hook（AE5i / AE7 Pro）**：新增车型能力表 `core/ModelProfile`（AE7 独有 15 项 /
  AE5i 独有 9 项，数据来自 2026-11-16 官方 `vehicleSet/items|itemsV2` 双车实采差分）与运行时判定
  `net/VehicleModel`（功能码优先、VIN 兜底，结果落盘 `vehicle_model`）。
- **AE7 上原生已有 ⇒ 不再 hook**：G1/G2 改写（`vehicleKinds=2` 在 AE7 原生 3 上是降级）、
  氮气与 ABS 注入全部跳过，并在 `NitroUnlock/AbsUnlock.enabled()` 加双保险。修复 AE7 上重复注入导致的闪退风险。
- **AE5i 上裁掉响应不了的项**：`net/UnsupportedFilter` 从响应数组移除 AE7 独有 functionCode
  （含 `LIGHTING_EFFECT`、`POWER_MODE`、`CUSTOMIZE_MAX_SPEED`、`EASY_RIDE`、`CHARGING_POWER_AE8`、
  `CUSTOM_BUTTON_HIGH` 等），防止模块克隆注入把它们带到 AE5i。`STEEP_SLOPE_DESCENT` 不裁
  （AE5i items 确有该码且 isSupport=true）。
- 真机 AE7 验证：`vehicle model -> AE7 Pro`、无 `G1 OLD`/`nitro unlock`/`abs unlock`、无崩溃、
  首页与「灯效设置」「感应解锁 2.0」正常。证据 `docs/features/vehicle-model-settings.md`。

## 4.8.7

- **取消 root 依赖(root 改为可选)**:停官方 App/蓝牙重置的 su 调用失败不再警告刷屏,
  仅一条 info 提示「若官方 ZSCAN App 在后台占用 VCI,请手动关闭」;无 root 时蓝牙重置自动降级为直接重连;
  失败弹窗去掉 root 引导,改为「请先手动彻底关闭官方 App」。应用现在完全可在无 root 手机上使用。
- **日志取证(车主 11-15/11-16 会话)**:4.8.4 两次连上后 L2 握手交换正常(FFA 推送+FEF2 SN+seq1-3 应答),
  但 ~0.5-1.2s 后被 VCI 单方面断线(`bt socket closed`),随后 RFCOMM 全部超时 —— 与「官方 App 服务自动回连抢占
  单客户端 VCI」特征一致(当时应用已无 root,无法停它);4.8.5 则是我引入的 cancelDiscovery 回归(4.8.6 已修)。
- **写里程取消 DID 直写路线**(车主指令,协议总汇 §3.2.2 唯一路线):删「DID 写里程」按钮,仅保留
  EOL 0x4F mode0(小端 km×10,clamp 999999.0,需 EOL 动态授权):主从切换 → 动态授权 → 07D0 → 0x4F 写入 →
  DID 0309 回读核对 → 退出;弹窗附「±几 km 小步实测,断电回读确认不回跳」提醒(§十.3)。
## 4.8.6

- **修复 4.8.5 连接秒失败(本版引入的回归)**:4.8.5 在 connect() 无条件调用
  `BluetoothAdapter.cancelDiscovery()`,而本应用只有 BLUETOOTH_CONNECT 没有 BLUETOOTH_SCAN,
  Android 17 直接抛 `SecurityException: Need android.permission.BLUETOOTH_SCAN … cancelDiscovery()`,
  SPP socket 根本没发起(日志 02:49-02:50 四次同样报错)。现仅当系统恰好已授予 SCAN 时才清理调用,
  并 try-catch 兜底;SPP 连已知 MAC 不依赖扫描。
- **失败弹窗动态提示无 root**:VciSppLink 暴露 `suUnavailable` 标志;连接失败且 su 失败时,弹窗
  明确指出「本应用当前无 root,若官方 ZSCAN App 在后台占用 VCI 谁也连不上」,引导授予 KernelSU
  授权或手动关官方 App。无 root+官方 App 在跑正是 4.8.4「一直超时」的最可能真因。
## 4.8.5

- **修复「蓝牙连接一直超时」**:① RFCOMM `connect()` 原本无内置超时(可挂 20s+),现加 8s 看门狗
  (超时强关 socket 迫使立刻失败并明确报「SPP 连接超时」);② UUID 通道失败自动改试反射通道1
  (`createRfcommSocket(1)`,SDP 记录占用/残留经典兜底),再走原有「蓝牙重置后重试」阶梯;
  ③ `su` 不可用不再静默——连接前停官方 App 失败会明确提示「su 不可用,无法停官方 App」
  (此前官方 App 占住 VCI 时用户只看到超时,不知真因);④ 失败对话框给常见原因清单 + 一键重试。
- **连接获取合并进操作按钮**(替代「保持连接」开关,开关已删除):学卡/删卡/读版本/读DTC/
  清DTC/扩展读取/ABS排气/直写里程/认证写里程 任一按钮在未连接或 L3 未验证时自动弹出连接进度框
  (分阶段显示:停官方 App/SPP → L2/L3 握手 → 就绪),连接成功后自动执行所点操作;取消/失败/重试齐备。
- **心跳与握手解耦**:3s FFA 心跳原在 SPP 连接建立即启动,会在 5.4s 静态握手中途插入 seq 递增 FFA
  (官方握手期只发静态帧);现改为握手完成后才启动心跳,对齐官方时序。
- **自动释放语义**:操作/连接进行中(flowBusy/connecting)离开页面或切后台自动保持连接,
  结束后恢复「离开即释放」;原 `cb_diag_keep` 开关及其分支全部移除。
## 4.8.4

- **EOL 授权改动态两步**（协议总汇 §3.2.1 查漏补缺,替换全部 6 处静态调用点）:
  帧① `F4 09 01 01 00000000 E7070000`（challenge=1,proof=0x7E7=1×2023,与文档逐字节
  一致,cksum ED）→ 等 FC 81 00 带车辆挑战 → 帧②回传挑战 + challenge×2023 → 等 FC 82;
  2.5s 无 FC 81 挑战自动回退官方静态对（E33A…/AFC0…,删卡会话逐字节）。
  删卡/学卡/读 DTC/清 DTC/写里程 EOL/DID 六流程全部切换。
- **新增「扩展读取」按钮**（协议总汇 §3.4 DID 全表 + §3.2 EOL 读族）:
  主从切换 → 动态授权 → 节点 0x14 DID 全表 8 项（F187/F18A/F197/F193/F195/0203/0309/0312,
  应答 0x94 前缀 62+DID;0309 解析 0.1km、F197 格式化 MAC）→ F4 50 电池电压 / F4 3D 保养里程 /
  F4 6F 状态位图 0-2 页（应答 0xFC 原始 hex）,结果区汇总展示。全部只读;子码后 00 填充为【推】。
- **新增 pollSendAwait 助手**（先标记后发送再等待）,消除 pollAndSend→pollAwaitNode
  两步间应答竞态;扩展读取全程使用。
- **离线自检扩至 15 项**:EOL 动态认证帧①/帧②向量（含 9E 校验和）、eolProof 三向量
  （1→0x7E7、官方两挑战×2023）、UDS L1 三向量（0→8036194E/12345678→F0961468/
  FFFFFFFF→7089E6B1,协议总汇 §四）、EOL 读族帧校验和、DID 表 8 项。15/15 PASS。
- **明确不实现**（红线 10 身份字段不可改 + 破坏性）:0x89 TBOX 全量配置、0x80/88/0x71/0x79
  VIN+SK 写、0x30 恢复出厂;0x50/58 参数表/0x97/F3 帧式文档未挖,同样搁置并已记录。

## 4.8.3

- **新增「诊断结果」区**（对齐官方 zscan 诊断界面的结果展示）：诊断页新增结果卡片
  （日志区上方，150dp 可滚动、可选中复制、可清空）；读版本/读 DTC/写里程结果不再只靠
  弹窗，直接固定显示在该区（带时间戳，8KB 滚动截断）。
- **写里程 DID 路线改为 EOL 先行**（外部权威确认 m00796：写里程必须先 EOL 授权，再写入）：
  原直写路线（无主从/无授权）改为与 EOL 路线同构 —— 主从切换 → EOL 授权×2 → 07D0 →
  写入（EOL 路线 F4 4F / DID 路线 2E 03 09）→ 回读 → 退出;两路线均补写前回读与结果区展示。
  按钮文案「直写里程」→「DID 写里程」。
- 读版本/读 DTC 完成后不再弹结果对话框，退出帧内联发送（去掉"完成后才退出"的二段等待）。

## 4.8.2

- **修复主从切换失效根因**（2026-11-15 失败会话取证）：10s 心跳一直重发握手用的
  L2 FFA seq=0000，VCI 应答后下发 00F000C0 状态块并**永久停止 L3 转发**（L2 仍活，
  表现为操作期 TX 全部无应答）。改为递增 L2 seq 的 FFA（3s 心跳单帧、开道双帧
  55aa…60ff/c7），seq 从 8 起永不回 0000。
- **官方流程逐阶段开道**：0x89 突发、0x71、0x80、每节点版本/DID 查询、退出前都重发
  FFA×2 + 前导 60×3+69×3（官方 2026-11-15 02:39 会话实证）。
- **等待全部改轮询拉取**：车辆数据只随 69 轮询应答下发（官方 1.5-2s TesterPresent 节奏），
  0x79/0x17/FC/0x94 等待改为每 150ms 边发 69 0101 边扫应答；连接后启动持续轮询
  （200ms，连续失败 5 次才报错停）。
- **主从退出帧修正**：0x71 byte6 0x04→**0x40**（删卡会话 16:20:13.918 实证，cksum F1）。
- **应答节点规则**：CF 应答节点 = 查询节点|0x80（0x14→0x94、0x17→0x97、0x22→0xA2，
  z_1115 会话实证）；里程 DID 读/写回读按 0x94 匹配，直写里程补写应答分类
  （6E 03 09 正向 / 7F NRC）与阶段开道。
- **读版本重构**：逐节点开道 + 22F193/F195 轮询等待 62F193/62F195，结果弹窗展示
  HW/SW 版本串（含 0x80 的 0x88 VIN 应答）。
- **读 DTC/写里程 EOL**：等待 FC 应答全部改轮询式;0x4F 写后等待 FC 应答并回读。
- **ABS 排气**：全程保持心跳（官方 ABS 期间 FFA ~1/s 连续）;27 01 种子等待改轮询式。
- 离线向量自测 6/6 通过（0x89/0x71(20)/0x71(40)/L2 FFA×2/buildFrame XOR）。

## 4.8.1

- 应用页分区 Material You 重设计：分区底改 surfaceContainer 28dp 大圆角、节头图标入 40dp secondaryContainer 圆形容器。
- 选单全部改 M3 底部弹层（拖拽把手+双行列表+ripple）：3D 车模 / 2D 车图 / 车漆配色。
- 车模目录 12h 磁盘缓存 + 进页预取：点「3D 车模」立即弹层，目录异步原位刷新，消除首次点击数秒延迟。
- 修复自定义按键二级页状态栏反色（补 EdgeToEdge.setup 调用）。

## 4.8.0

- 应用页分区菜单字号统一缩小（行标题 16→14sp，副文本 12→11sp），骑行页/自定义按键页/账号页同步生效。
- 版本号与应用改动说明并入顶部 Xposed 状态卡，移除底部版本卡。

## 4.7.70 (vc123) — 2026-11-12
- **首页分区改版（OTA 推送页式）**：骑行页 6 张描边卡改为 4 张功能分区卡
  （bg_card 圆角描边 + 20dp 图标节头 + TitleSmall），分区顺序（车主指定）：
  网络层改写 → 急刹压弯回填 → 车模替换 → 自定义车控；账号登录与版本说明同款分区。
- **图标换 Material Symbols**（outlined 24px，viewport 960+translateY 转换）：
  网络层改写=swap_driving_apps_wheel、急刹压弯回填=roundabout_right、
  车模替换=transportation、自定义车控=auto_transmission；区内行图标
  ABS=cardiology、氮气加速=motion_blur、自定义按键=toys。
- **自定义车控分区合并**：ABS 开关 + 氮气加速入口收进「自定义车控」；
  自定义按键拆为二级页 ui.CustomKeyActivity（顶栏返回 + 启用改写开关 +
  功能单选 + 生效说明；业务逻辑自 RideFragment 平移，KEY_CUSTOM_KEY_FORCE
  改由该页持有写入，RideFragment.persist 不再覆盖该键），本页只留入口行
  （当前状态 · 功能名 + chevron）。
- **文案简化**：全部说明文案去掉数据来源/机制细节（如「AE7 实采数据」
  「hook okhttp 响应」），每条一行短句；版本卡删「数据说明」行。
- **底栏 caption**：骑行记录 tab 改名「应用」（res/menu/main_nav.xml）。
## 4.7.69 (vc122) — 2026-11-12
- **Material You 弹窗统一**：全部 AlertDialog.Builder（androidx/android.app/裸）替换为
  MaterialAlertDialogBuilder（Ride 5 / Ota 2 / Mirror 2 / Diag 16 / Account 3），
  弹窗自动跟随模块 DynamicColors 动态主题。
- **原生日志面板**：新增 ui.LogPane（RecyclerView 逐行 append，线程安全；底部跟随
  仅在用户没向上翻时生效；行数上限截断），OtaFragment（2000 行）与 MirrorFragment
  （1200 行）的 tv_log TextView 换成 LogPane（id 不变），移除 ScrollingMovementMethod
  + setText 全量重绘 + 手势抢夺 hack —— 长日志滑动手感回到 Android 原生列表。
- **官方 2D 车图选单**：新增 net.OfficialArt（实捕 3 条：AE5i Pro 白 / AE5i Pro 深色 /
  AE7 Pro 白，均 1125×708、主题色 #131415；官方 URL=media/<时间戳>.png，车型/颜色
  不可由命名推导，只能实捕扩充）。骑行页「2D 车图」改为双行选单：跟随云端 / 官方×3 /
  本地图片 / 自定义 URL+主题色；选官方条目自动带主题色。
- **3D 目录选单改双行 M3 列表**：车型名 + 来源·大小副行，选中行主题色 + ✓，
  入口前置：跟随云端 / 本地 glb / 自定义 URL / 目录车型。
- **本地车模上传**：新增 net.AssetServer —— 挂在官方 App（com.cfmoto）进程的
  127.0.0.1:8979-8983 loopback HTTP（GET /ping、POST /upload、GET /f/<name>；文件名
  白名单、80MB 上限、.part 原子改名；合法性依据=官方 App network_security_config
  cleartextTrafficPermitted=true）。模块侧选文件→cacheDir 暂存→探测端口→POST→
  把 http://127.0.0.1:PORT/f/<name> 写进车模配置，VehicleArtUnlock 照常替换
  vehiclePicUrl/vehiclePic3dUrl，App 加载器回源本机 —— 离线换车模不再依赖外网 CDN。
  官方 App 未运行时上传提示先打开。

## 4.7.68 (vc121) — 2026-11-12
- **车模替换 v2：目录选车 + 车漆配色**。3D 车模不再手填 URL：新增 net.ModelCatalog
  （lswlc33/zeeho-3d-models 目录，index.json 清单；CDN 回退 jsDelivr → raw →
  ghfast.top → gh-proxy.com，>20MB 文件自动跳过 jsDelivr，静态缓存 5 分钟），
  骑行页车模卡片改为三行：3D 车模（点选车型，含跟随云端/自定义 URL 入口）、
  2D 车图/主题色（URL 填写）、车漆配色（关闭/0..9）。
- **车漆配色 hook**：DEX 确认 ZeehoModelProcessor 有 onModelLoaded /
  changeCarColor(I) / carColorIndex:I / carColorMaterials:ArrayList；用
  XposedBridge.hookAllMethods 挂 onModelLoaded（签名无关），after 反射读材质表
  （记 size+元素类型=本车型配色槽数），用户索引界内才调用 changeCarColor(idx)，
  越界只记日志；另 hook changeCarColor 观察 App 自发调用（服务端颜色驱动路径）。
  配置键 vehicle_art_color（int，-1=关闭，putAccountInt 继承式写入）。
  依据与运行时观察方法见 docs/features/vehicle-art.md。
## 4.7.67 (vc120) — 2026-11-12
- **车模替换（主页车辆图片 / 3D 模型自由切换）**：新增 net.VehicleArtUnlock + 骑行页
  「车模替换」卡片（开关 + 三项编辑对话框）。DEX 定案（v3.0.5 app_full.dex，
  dist/nitro-fw/dex_*.py 反查）：主页车辆视觉全部来自 MyCarHomePageRsp 的
  vehiclePicUrl（2D PNG）/ vehiclePic3dUrl（3D glb，CFFilamentView#loadUrl 按 URL
  加载）/ vehicleScalePicUrl（同 PNG + OSS resize）；App 内**无 carColor 字段**——
  颜色随 glb 内嵌材质（服务端按颜色下发不同 glb）；APK assets/3d 只有 Filament 材质、
  无内置车模 ⇒ 换 URL 即换车。开启后在 vehicleHomePageV2 / vehicle/list 响应全树
  替换这三个键（scalePic 自动保留原 OSS 参数），可选 appThemeRgb 跟随主题色。
  配置三键与账号键同法继承式写入（局部广播不冲掉 URL）。
  iOS 对应 ZeehoVehicleModel.js（脚本顶部两个变量手动填，conf 默认关）。
  纯显示；不碰 vehicleType 等车辆身份字段。
## 4.7.66 (vc119) — 2026-11-12
- **启动首页跟随「我的APP首页」**：引导登录后冷启动固定落「极客」的根因是落地页读
  `UserInfo#homepage`，而伪造的 `UserInfo` 只能给空值。真实值不在 SP（爱加密）/MMKV/
  加密数据库中，因此改为**从云端请求自学习**：保存设置时 App 会
  `PUT /v1.0/mine/cfmotoservermine/baseInfo/others/{N}`，`N` = 底部页签序号 + 1
  （1=极车 2=服务 3=极客 4=极市 5=我的，实机双向验证），在既有的
  `Request$Builder#build()` 钩子里取路径末段记住，冷启动回填伪造对象。
- **配置抗冲刷**：`ConfigReceiver` 对 `ACTION_CONFIG` 是全量替换，局部广播（压弯标定、
  单开关）会把新键抹掉；`account_homepage` 改为与账号三键同法的继承式写入。
- **清理排查期探针**：移除 SP/MMKV 读写窗口打点、`setMyhomeText` 打点、
  `CallServerInterceptor` 请求/响应体嗅探、`UserInfo` 字段转储、`home_diag` 开关，
  以及随之变成死代码的 `hookAllMethodsIfExists`。学习逻辑收敛为「路径末段 + 一行日志」。

## 4.7.49–4.7.65 — 2026-11-12
- 账号页新增「清除 App 登录状态」（清官方 App 自身 `cfmoto` SP + 自重启）；
  「保存并登录」后自动拉起极核 App。
- 修复「我的 → 设置」闪退：`SettingsActivity.setMyhomeText` 对伪造 `UserInfo` 的 null
  String 字段调 `hashCode()`，改为构造时把全部 String 字段兜底成 `""`。
- 首页跟随设置的多轮调试版本（4.7.51–4.7.65）：先走请求体/响应嗅探，最终定案为路径学习。

## 4.7.48 (vc101) — 2026-11-12
- **账号会话**：`AccountSession` 接管官方 `AppContext` 登录态与用户对象读取；以外置 token
  调用 `baseInfo_v2`，核对服务端用户 ID 后提供真实 `UserInfo`，使“我的”资料与注入账号一致，
  并覆盖未登录启动时的原生会话判定。API 失败或 ID 不符不混用用户资料。
- **网络响应**：跳过 Retrofit `NoContentResponseBody` 转换哨兵，避免尝试 peek 已转换对象时
  抛出 raw response body 异常。
- **隐私**：账号 session 诊断只在诊断开关启用时记录，且仅输出值类型/长度与 key，不记录值。

## 4.7.43 (vc96) — 2026-11-12
- **修复：引导登录「显示成功但官方 App 没登录」**：根因有二。
  ① 账号页旧实现写 `Keys.PREFS` 独立文件，而首页/压弯标定页/UiApp 反向同步都用
  `getDefaultSharedPreferences()` —— 两套文件；`AccountActivity` 保存后广播走默认
  prefs，hook 侧 `ConfigProvider` 反向同步却读默认 prefs 的空值，把凭证冲掉。
  ② `ConfigReceiver` 对 `ACTION_CONFIG` 做**全量替换** `liveConfig`，而压弯标定保存、
  调试开关等局部广播不带账号键，旧实现无条件 `put(...,false)` 把 `account_token/
  userid` 冲成空、`account_login` 冲成 false —— 设备实测落盘 `account_login=false`、
  `account_token=""`、`account inject` 命中 **0 次**。
  **修复**：账号页与 `ConfigProvider` 统一回默认 prefs；账号三键改为「extra 存在才覆盖、
  否则继承当前值」(`putAccountBool`/`putAccountString`)；「保存并登录」按钮履行字面语义
  （直接置 `account_login=true` 并推送），不再依赖默认关的开关；开关手动拨动即落盘+重推。
- **补强：hook 侧真实状态回执**：官方 App 靠 `IS_LOGIN`(boolean) 判断登录闸门，旧实现只
  hook 了 `getString`，冷启动仍判未登录停在登录页，根本不发出待注入请求。新增
  `installBoolPrefs` 精确白名单(`is_login`)兜底；PING→PONG 回执附带 hook 进程实际生效的
  `account_ready`(on&&token&&userid)/tokenLen/uidLen/injectCount，UI「模块生效状态」
  只认这个，不再用「本进程保存成功 / AccountApi 查询成功」冒充登录成功。
- **界面：按「压弯标定」二级页范式重做** `activity_account.xml`：圆形返回按钮 + 右上角
  文字按钮 + PageTitle + 凭证卡片（Token/账号ID 输入 + 开关 + 保存并登录/清除凭证）+
  签到卡片（刷新状态/立即签到）+ 原理说明卡；`AccountActivity` 接 `BackGestureCompat`/
  `EdgeToEdge`/`btn_back`，详情区固定高度可滚动（沿用压弯标定踩过的坑）。

## 4.7.42 (vc95) — 2026-11-12
- **账号引导登录（手动登录）**:仿设备上第三方 App「几何面板」v1.8.40 的登录参数
  与任务交互,新增 `ui/AccountActivity`（骑行记录页「账号引导登录」入口）——
  录入从其他客户端取得的 `token + 账号 ID`,保存到模块 prefs 并经既有
  `ConfigSender` 广播 + `RemoteSettings` 落盘,供 hook 进程即时/冷启动恢复。
  `net/AccountLogin` hook `okhttp3.Request$Builder#build()`,对 `zeehoev.com`
  请求注入 `Authorization: Bearer <token>` 并把 `userId/userid/user_id/uid`
  参数换成录入账号 ID;改了 URL 就复用请求已有的 `cfmoto-x-param` 重算
  `cfmoto-x-sign`(签名串含 sortedQuery);另对 `SharedPreferencesImpl.getString` /
  MMKV 读取做白名单兜底,让官方 App 本地也认为已登录。**opt-in 默认关**,
  多台设备填同一份凭证即共同登录同一账号;关开关或清凭证即恢复原登录态。
- **签到 + 积分任务**:`net/AccountApi`(仅 `HttpURLConnection` + `org.json` +
  `MessageDigest`,无新依赖)复刻几何面板接口与签名
  (`MD5(SHA-1(sortedQuery + body + cfmoto-x-param + secret))`):
  `signin/count` / `integral/getByUserId` / `integral/totalIntegral` /
  `qbTzInfoNewV2` / `H5/signin/info` 只读查询 + `H5/signin` 签到。
  UI「刷新状态」展示签到/积分/任务状态,「立即签到」为唯一写操作且需二次确认,
  全部请求关联当前录入账号,服务端原始应答原样展示、不伪造成功。
- **安全**:`ConfigProvider`(exported=true)排除 `account_token`,避免登录凭据
  被任意应用 query 到;模块自身日志不打 token 明文(账号 ID 打码)。
  `NetDump` 的「全量请求头落盘」是 OTA 工具重放所需的既有行为,保持不变
  (含 `Authorization`,仍只写本机文件)。
- **iOS 同步**:`SpeedHunter-iOS/scripts/ZeehoAccountToken.js` 自动从
  Shadowrocket 请求 URL/头提取 `token + userid` 写入 `$persistentStore`,
  替代原先手工翻日志找 URL 字段;conf 两文件加脚本条目 +
  `[MITM] hostname` 追加 `h5.zeehoev.com`。详见 `docs/features/account-login.md`。
- **边界**:签名/接口来自几何面板 smali 静态反汇编,**未做实车应答验证**;
  若返回鉴权/签名错误,UI 原样展示应答便于按日志调整。凭证需车主自行从
  其他合法客户端取得。

## 4.7.41 (vc94) — 2026-11-12
- **ABS 开关入口(Xposed 勾出,待实车验证)**:AE5i Pro 云端配置表过滤掉 ABS 行,
  复刻 `NitroUnlock` v4.7.9 已实车验证的「克隆注入」路径新增 `net/AbsUnlock`——
  设置列表(functionCode+isSupportSetting)注入 `ANTI_LOCK_BRAKE_SYSTEM`、
  `DRIVING_MODE_SETTING` 分类 subFunctions 克隆注入(文案取官方 `abs` / `abs_tip` /
  `anti_lock_brake_system`=ABS开关)、带 `etcsTractionControl` 的 vehicleSetInfo.data
  补 `antiLockBrakeSystem=1`(AE7 实采稳态)。开关 `abs_ui`、opt-in 默认关,
  关掉即回退干净。骑行记录页新增「ABS 开关入口」卡片。
- **红线**:克隆条目清空 `blueToothServiceCodeList` / `functionConfig`(AE5i 的 ABS
  写入 serviceCode 未取证,保留兄弟条目真实码会误写到别的功能);不改
  vehicleKind(s)/deviceType/身份字段;不构造任何车辆写帧。**拨动 App 内该开关的
  写入生效性未验证,不应依赖**——本功能定位是「勾出入口」。
- 取证(详见 `docs/features/abs-switch.md`):App res 已有 ABS 全套文案 +
  脱壳 dex 有 `ANTI_LOCK_BRAKE_SYSTEM`/`CHANGE_ABS_SWITCH`/`antiLockBrakeSystem`;
  AE5i 实采 `hook-2251.log` 97 个 functionCode 无该项、items/itemsV2 均无 ABS 条目,
  `DRIVING_MODE_SETTING` subFunctions 仅动能回收/TCS/最高车速/电子制动。
  固件侧 `libmcucommodule.so` 有 `mcucom_set_ABS(int)`/`carSettings.ABS`/
  `MCUCOM_SIGNAL_ABS_MODE`,属性 `0x21409308`;`libnipcmodule.so` 记
  `m_vehsetitem2-1: ABS/MTC/ESS/DriMode`;TBOX 配置表有 `tbox_config_list.set_abs`;
  配置字 `cfg[6] bits[6:5]`=「ABS 可设置」、`cfg[13] bit5`=ABS 指示灯(docs/70 §2)。
- 构建 `speedhunter-v4.7.41.apk`(20MB,签名 4b3fc29b…),资源 `sw_abs`/`tv_abs_hint`
  已入包,`adb install -r` 成功、启动 0 crash。**显示未实车验证**:需在模块 UI 拨开关后
  进官方 App → 车辆设置 → 骑行偏好设置查看,并核对 HookLog `abs unlock: inject=1`。

## 4.7.40 (vc93) — 2026-11-10
- **写里程自校验(两条路线均加)**:DID 0309 可读(22 03 09 → 62 03 09 + 3B 大端 0.1km,
  固件 DID 表"读写"确证)→ 直写路线=写前读+写后回读;EOL 路线=写后回读;
  回读值打日志("写前/写后里程读取"),无应答时提示观察仪表
- 测试建议(协议总汇实车清单第 3 条):先写 ±1km 小偏差 → 看仪表 → 12V 断电重启
  → 确认不回跳;EOL 0x4F(认证写)为产线专用通道(clamp 999999.0km),优先使用

## 4.7.39 (vc92) — 2026-11-10
- **按《AE5_全通讯协议总汇》(GD32 固件逆向)修正诊断语义**:
  ① 读 DTC:F4 51 = 读 46B 诊断状态【汇】;应答结构化解读
  [6B 状态头][20B DTC_0(NVM18)][10B DTC_1(NVM19)][10B DTC_2(NVM20)]
  (6+20+10+10=46 恰与清码 33/36/38 三块对应,拆分为【推】;自动剥离响应码 D1 前缀)
  ② 学卡:F4 39 学习开关 **0=系统卡 / 1=用户卡**【汇】→ 新增卡类型选择
  (系统卡=抓取值 / 用户卡),ON/OFF 同类型贯穿
  ③ 删卡:F4 3A = NVM 清零 **0/1/2 三类型**【汇】→ 单选列表(默认 0=官方抓取值)
  ④ 确认既有实现与文档一致:清码 33/36/38=写 DTC NVM 三块、EOL 4F mode0=写里程(LE,
  clamp 999999km)、DID 0309 大端、F193=HW_VER、auth proof=challenge×2023(抓取两对
  常量均复核通过)、UDS L1 seed-key 三向量(E33A… 旧黄金与文档公式一致)
- 说明:此前误引的《AE5_OTA固件解包…》为开机画面文档,与诊断无关;本版起以协议总汇
  为语义权威、zscan-capture 为字节/时序权威

## 4.7.38 (vc91) — 2026-11-10
- **新功能:读故障码(读 DTC)入口恢复**:官方删卡会话同构(主从切换+EOL 授权+60 07D0
  超时提升)后发 F4 51 00,收集 3s 内节点 0xFC 全部应答(原始字节,官方语义未解码),
  完成后发 0x71(04) 退出;执行帧 51 00 证据=旧黄金抓取+社区文档(官方三会话无 DTC 读)
- **🔴 修复:运行日志窗口不能上下滚动**(两项根因):
  ① 外层 NestedScrollView 拦截竖向手势 → 日志 ScrollView 手势期
  requestDisallowInterceptTouchEvent(true)
  ② 每条新日志强制置底打断上翻 → 智能置底:用户上翻暂停自动滚动,
  滚回底部自动恢复(OnScrollChangeListener 判定 atBottom)
- **学卡执行段对齐官方模式**:授权后先发 60(07D0) 超时提升再发 39 00 OFF
  (官方删卡执行段同构:授权→07D0→执行帧)
- 读版本按钮独立(btn_diag_version),诊断操作行=读版本/读 DTC/清 DTC 三键
- 至此诊断六功能全部有入口:学卡/删卡/读版本/读 DTC/清 DTC/里程双路线/ABS 前轮排气

## 4.7.37 (vc90) — 2026-11-10
- **🔴 主从切换按官方逐字节重实现(xposed-capture 三会话取证)**:
  ① 根因——旧实现 0x89 payload 用了读版本会话变体(2B22100C05…,含疑似时间戳),
  且节奏(150/1100×4)与官方(158/112/1105/1107)不符,第 3 帧晚 1s;
  删卡会话实际用无时间戳变体 **15 00×5 20 00×57**(64B,可安全重放)
  ② 官方切换 = 0x89×5 + **0x71(byte6=0x20)**(非 71×3+80);退出 = 0x71(byte6=0x04);
  唤醒判据 = 0x79 应答 / 节点 0x17 广播(仪表重启后发 modelid/SSID)
  ③ 每帧 CF 写前先发 69 0101(官方同款);操作执行段前重发 60 配置超时 0226→07D0
  ④ 操作期间挂起 FFA 心跳(官方主从 11s 窗口内零 L2)
  ⑤ 前导补齐第 6 帧 69 0101(60×3+0101+02002C00190019+0101)
- **新功能:ABS 前轮排气(官方 00:22 会话逐字节,实车待验证)**:
  60×4 双通道配置(96/C8) → 82 01/82 00 → 10 01+UDS 10 03 → 安全访问
  **27 01 种子 → L2 fff9 → VCI fff7 回 key → 27 02**(key 由 VCI 计算,App 不内置算法)
  → 60 轮泵阀循环(10 0B 2F E0DB 03 / 21 6464|0000 / 30 08 14,周期 1.1s)
  → 2F E0DA 03 01 停泵 → 清码 14FFFFFF → 默认会话 → 11 01 ECU 复位(分步确认)
- 学卡/清DTC/写里程EOL/读版本 统一走官方主从切换框架;读版本增加 0x80 VIN 查询
- 自检 +1(主从帧/fff7 向量)= 14 项;「读 DTC」按钮更名「读版本」

## 4.7.12 (vc65) — 2026-11-07
- **[net] 全量请求头捕获**：[auth] 升级为 [req-headers]（Authorization + Cfmoto-X-Sign 等全部头，
  每接口一次），供 tools/ota 重放签名端点（AE7 仪表 V1.4.0 包获取）。

## 4.7.11 (vc64) — 2026-11-07
- **[net] Authorization 捕获**：NetDump 新增 maybeCaptureAuth（NetPatch.readRequest 反查），
  每个新 token 首次完整记入 speedhunter_netdump.log（本地文件；用于 tools/ota 拉官方
  固件包，docs/50/65；AE7 固件获取 = 氮气原生实现分析的前置）。
- 其余同 4.7.10。

# 版本记录

| 版本 | 内容 |
|---|---|
| **4.7.10**（vc 63） | **MQTT 下行报文全量落盘（云端配置下发取证）**：车主判定诊断口写入会被 TBOX 云端覆盖，氮气配置须走**云端下发**（自定义键同款路径）。MqttHooks 新增 `hookMessageArrived`：hook Paho `MqttConnection/CommsCallback/MqttAndroidClient` 的 `messageArrived`，把 `repub/to/property/change/{pk}/{device}`（★下行指令通道）等所有下行报文的 topic+payload 全量落盘（单条截 2048 字符）——车辆上电时 TBOX 从云端拉取的配置字下发（vehicleTypeInfo / setItem provision）若经此通道，即可拿到云端配置的**原始格式**，作为「以自定义键同款路径下发氮气配置」的前提证据。红线不变：只读落盘，不发布、不订阅新 topic。验收：装本版 → App 选中 AE5i → 车辆 12V 断电重启 → `grep "mqtt MSG" speedhunter_hook.log` 分析下行报文 |
| **4.7.26**（vc 79） | **🔴 P0 修复:wrapRs485ForVci 双重 cmd 头 bug + 日志滚动**:① 实车日志定位——所有功能失效根因 = `wrapRs485ForVci` 返回值含 seq 占位(0)+cmd(0x68),而 `VciSppLink.send()` 又追加 seq+cmd ⇒ VCI 收到 `…0e 68 00 68 01 00 96…`(多出 `00 68` 两个字节),RS485 写帧被 VCI 静默丢弃(0xFC 全程零应答;车辆节点周期数据正常 ⇒ 链路本身通) ② 修复:wrap 只返回纯 data(`01 00 96`+CF),seq/cmd 由 `buildFrame` 统一加 ③ 日志区不能滚动修复:TextView 自动 scrollTo 底部 + 60KB 截断防无限增长;自检 12 的 wrap 断言同步 |
| **4.7.25**（vc 78） | **诊断页视觉对齐其他 tab(车主要求)**:① 标题改 `PageTitle`/`ParamHelp` 样式(30sp 大标题,与其他页一致) ② 顶栏右上角 `TopIconButton`(分享 ic_share + 清空 ic_delete_log,与 OTA 页同款结构) ③ 日志区改 OTA 页同款卡片(`bg_card` 容器 + ic_analytics 图标 + 「运行日志」标题 + 右侧「复制」TextButton + `bg_log_pane` 等宽面板 260dp 固定高) ④ 底部大按钮(分享/清空日志)移除,功能并入顶栏;新增剪贴板复制 |
| **4.7.24**（vc 77） | **UI 三项精简(车主要求)**:① 删除氮气加速入口卡下「依据(AE7 Pro 实采)」整段说明(含分隔线) ② 诊断页标题结构与其他 tab 统一(大标题+副标题描述;页面主标题「车辆诊断」,内部小节改「蓝牙模块连接」「里程校正」) ③ 按钮按实际功能命名:写DID→「直写里程」、写EOL→「认证写里程」 |
| **4.7.23**（vc 76） | **诊断页精简(车主要求)**:① 协议自检折叠为一行状态(`▸ 协议自检 12/12 全部通过(点击展开)`,点击展开/收起完整报告;默认收起) ② 删除「查看已配对蓝牙设备」区(配对在系统设置做) ③ 删除「已内置协议能力/待接入」静态清单(功能按钮就在眼前) ④ **VCI 实车测试区提到页顶**(标题→自检行→VCI 区,打开即用)。学卡按钮更名「学卡」+「学卡·退出」 |
| **4.7.22**（vc 75） | **主从切换确认统一到所有操作(车主定案)**:新增 `runWithMasterSlaveConfirm` 通用框架——主从切换(基础前导+6A1031,仪表重启)→**弹窗等用户确认**→执行操作。学卡/删卡/读 DTC/清 DTC/写EOL 全部走此框架;写DID 保持无切换直写(0x14 服务免切换不重启仪表)。前导拆分:基础(60×3+69×3)与主从切换(+6A)分离 |
| **4.7.21**（vc 74） | **学卡改官方三阶段流程(车主描述对齐)**:① 主从切换(前导+6A1031)→ 仪表重启 → **弹窗等用户确认**(官方:主从切换成功→是) ② 学习开关 ON(39 00)→ 仪表学卡窗口 → **弹窗等刷卡确认** ③ 授权写入(EOL 认证×2)+ 退出(39 00)。删卡保持一键序列(官方无中途确认)。按钮重命名:学卡(官方流程)/学卡·手动退出 |
| **4.7.20**（vc 73） | **「保持连接」开关(VCI 状态机修复配套)**:05:03 实测暴露——用户点「学卡·开」后切页,自动释放(onPageHidden)5s 后断线打断长操作。新增 CheckBox「保持连接」:勾选时离页/切后台不释放(日志明示);默认不勾(单连接互斥保持)。另:VCI 应用层卡死(RFCOMM 通但 L2 沉默,FFA/FEF2 均无应答,蓝牙重置无效)须**断电重启 VCI**恢复 |
| **4.7.19**（vc 72） | **原厂 App SN 报错根因修复 + 主从切换入前导**:① 「没有获取到sn」根因=logcat 实证 **ForegroundServiceStartNotAllowedException**(force-stop 后冷启,VciService 前台服务被 Android 拒启→崩→getVciSN 空→LoginActivity 抛错;第二次启动恢复)。修复:SpeedHunter 抢占改 **am kill 优先**(温和杀,无 force-stop 惩罚),仅前台杀不掉时才 force-stop(并警告原厂 App 或需开两次) ② smali 定位错误链:LoginActivity.lambda$login$6→getVciSN()空→lambda$login$7 抛 not_sn ③ **主从切换(6A 1031)加入操作前导**——官方每任务周期(写卡/删卡等)先主从切换一次(台架 05:51:15 实证 60×3+69×2+6A1031→「主从切换成功」),现 sendPreamble=60×3+69×3+6A1031 |
| **4.7.18**（vc 71） | **VCI 独占治理(用户实测三态修复)**:用户反馈「开原厂 App 报未找到 VCI SN;杀掉后 SpeedHunter 也连不上」⇒ 根因=我方后台心跳霸占 VCI(原厂连不上)+ 各方僵尸连接卡死 VCI。① **离开诊断页(onPageHidden)/应用切后台(onStop)自动断开释放 VCI**——心跳只在页面活跃期持有 ② 连接失败自动兜底:**root 重启蓝牙撕断 ACL(VCI 端僵尸清理)后重试一次**(btReset,实测有效手法固化) ③ 断开带日志。使用约定:SpeedHunter 与原厂 App 互斥使用,切换前先断开/离页 |
| **4.7.17**（vc 70） | **连接闭环:官方握手全通 + FFA 心跳**:① v4.7.16 实测——BT 重启清掉僵尸 RFCOMM(被强停的原厂 App 遗留,VCI 端被占)后连接成功,官方握手全链应答(FFA×2→FEF2→FFEF 设备信息 SN×2→seq1-3,与 12:38 实拍逐帧一致),L3 会话建立通过 ② **22s 后被 VCI 掐线 → 补 FFA 心跳定时器(每 10s,官方节奏)** ③ 根因链定案:原厂 App 前台独占/僵尸 socket 占 VCI ⇒ 连接前强停原厂 App+必要时 BT 重启。实测日志 04:45:54 会话 |
| **4.7.16**（vc 69） | **连接修复:官方时序复刻(2026-11-08 12:38-39 实时抓取)**:用户实测连接失败,root 抓原厂 App 实连全过程定案两根因——① **FEF2 必须紧跟 FFA 应答(官方 +2ms;旧实现 sleep 700ms → VCI ~400ms 掐线)** ② 原厂 App 前台独占 VCI 会反抢(00:58:53 连上 400ms 被掐实证)。修复:① `connectAndHandshake` 重写为官方逐帧时序:FFA(c854)→应答即发 FEF2→1.1s→FFA×5(c15d/c559/seq1-3,40ms 间隔)→AT 串窗口;**FFB2 不再发**(本轮实抓无此帧,VCI 已许可) ② 连接前 root 强停原厂 App(`su -c am force-stop com.obdstar.x300dp`) ③ 会话前导对齐无车版本读取实拍:60×3+69×3(无 6A;6A 另列 triggerScan)且**每次功能操作前自动重发**(官方行为) ④ 清码/里程序列统一走带前导通道。日志证据:`btsnoop_official_hs/novehicle.log` |
| **4.7.15**（vc 68） | **诊断页布局修复 + 官方握手工序**：① 布局对齐其他 tab:根布局挂 `EdgeToEdge.applyTop`(状态栏 inset,此前标题顶到状态栏底下) ② `VciSppLink.connectAndHandshake()` 复刻 ZSCAN 连接工序(实抓逆向):SPP → **FFFA 状态查询**→收到 aa55 即完成(最小路径,已许可 VCI;会话2 重连实证免 FEF2/FFB2);无应答回退**完整链 FEF2 鉴权(269B 常量)+FFB2 许可(86B 常量)+FFFA 验证**;随后自动发 **L3 会话建立**(60×3+69×2+6A1031,官方进诊断时的序列) ③ L2(aa55)应答观测日志(L2RX 行) ④ 握手模式/结果实时显示在连接状态行。所有握手常量逐字节取自 2026-11-06 台架实抓 |
| **4.7.14**（vc 67） | **诊断页 VCI 实车测试台 + 日志导出**：① `DiagFragment` 新增「VCI 实车测试」区——MAC 输入(预填 DC:0D:30:81:F1:E9)/连接/断开;功能按钮:学卡·开(0x39 开,贴卡后看 0xFC 状态)/学卡·完成(EOL 认证×2+0x39 关)/删卡(开+认证+0x3A,确认弹窗)/读 DTC(认证+0x51)/清 DTC(认证+33/36/38 写零,确认弹窗)/里程输入+写DID(14 06 2E 03 09 大端)/写EOL(F4 06 4F 00 小端,确认弹窗) ② 实时日志区(mono,全部 TX CF/RX 帧/0xFC 状态解码/错误) ③ `DiagLogger`:全量落盘 filesDir+外部 app 目录(`speedhunter_diag.log`,adb pull 路径显示在 UI)+ 分享按钮(ACTION_SEND 全文)+ 会话头 ④ 发送一律后台线程(帧间 180ms);写操作全部 AlertDialog 确认。**边界**:ABS 无按钮(命令未定位);L2 握手未实现(直发 L3,首测验证);0x51/33/36/38 帧长推定,首测小步 |
| **4.7.13**（vc 66） | **官方 VCI 适配 + 五项诊断功能协议定稿(EOL 修正版)**：接入社区固件逆向文档(instruction/AE5_全通讯协议总汇.md)后重大修正与新增。① **EOL 认证正名**：v4.7.7 的「NFC 16B 厂钥」实为 **EOL 认证两帧**(内部=挑战+挑战×2023 u32LE 回绕,双向量数学复核通过;4 会话恒同⇒可重放;成功应答 FC 02 82 0080)——NFC 学卡/删卡其实是 EOL 子命令 **0x39(学习开关 0=系统卡/1=用户卡)/0x3A(NVM 清零=删卡,0/1/2 三类型)** ② **里程双路线**(社区 3.2.2):RS485 DID 直写 `14 06 2E 03 09 <3B 大端 0.1km>`(推断免认证)+EOL `F4 06 4F 00 <4B 小端>`(需认证,clamp 999999.0) ③ **DTC**:读=EOL 0x51(46B 诊断状态)/清=EOL 33/36/38 写零 DTC NVM 三块(20/10/10B)【帧长模式推定,待实测】 ④ **VCI L3 crc 定标 = XOR(全帧)**(7/7 干净帧)——`VciLink.buildFrame` 组帧(56 00+len LE+seq+cmd+data+XOR),`VciSppLink`(SPP RFCOMM 00001101)连接/收发/CF 提取回调,Manifest 补蓝牙权限 ⑤ ABS 开关/排气仍未实现(CAN DASH_MMI_AbsFctSet@0x402 字节布局待反汇编,显式抛异常) ⑥ DiagSelfTest 10→12 项全绿(EOL 数学/NFC 帧/双里程/L3 组帧对照实抓/wrap+DTC)。**边界**:传输后端未实车;EOL 0x51 读与 33/36/38 清码的帧数据长度按 39/3A 模式推定,首次上车按小步验证;ABS 待定位。证据:台架实抓+社区文档+`docs/features/diagnostics.md` §1.7(已修正)。注:4.7.10–4.7.12 为并行 net 捕获线,本条目版本顺延为 4.7.13 |
| **4.7.9**（vc 62） | **氮气加速入口 v4：克隆注入 —— 实车验证通过（2026-11-07 03:41）**：v4.7.8（kinds→3+补 nitro 字段）实测 AE5i 仍无行；实机扫描另证 **AE7 Pro 本车在 v3.0.5 也不渲染氮气**（设置首页/骑行参数页/仪表页全扫；云端 newest=3.0.3，3.0.5 已最新）⇒ 渲染器按设置**列表**建行，而两车 vehicleSet/items、itemsV2(vehicleTypeDetailFunctionVOList)、vehicleSettingList 均无 NITRO。v4：① 设置列表（元素带 functionCode+isSupportSetting）缺 NITRO → **深拷贝首元素**改写注入（blueToothServiceCodeList/functionConfig 清空防误写、isSupport/isSupportSetting=true）② DRIVING_MODE_SETTING 分类 subFunctions 缺 NITRO → 克隆注入（functionName=氮气加速、describe=nitro_tip 原文）③ kinds→3、补 nitro:0 保留。**实车**：AE5i Pro 骑行偏好设置页出现「氮气加速」行（图标+标题+完整 tip+右侧开关，默认关），动能回收/eTCS/电子制动完好；生效通路=vehicleSet/items 注入（日志 inject=1）；关开关行消失（回退干净）。**要点**：开关必须拨模块 UI 里的「氮气加速入口」（纯广播会被冷启动反向同步覆盖）；勿拨 App 内氮气开关（写入不生效） |
| **4.7.8**（vc 61） | **氮气加速入口 v3：按 AE7 Pro 实采数据精确 hook**（AE7 车主账号已上车，netdump 双车差分定案）：AE7 Pro（VIN LCETHGD13S6002391）与 AE5i Pro（358122500143678）对比实测——① `vehicleHomePageV2.vehicleKinds`：AE7=**3** / AE5i=1（G1 已证 1→2 开骑行分析，3=AE7 档）② `vehicleSetInfo.vehicleKind`：AE7=**3** ③ `vehicleSetInfo.data.nitro`：AE7 **字段存在**（0=关）——氮气开关状态字段 ④ AE7 的 items(53)/itemsV2(52 项 vehicleTypeDetailFunctionVOList)/vehicleSettingList 里**均无 NITRO 条目** ⇒ 氮气行不走设置列表，v4.7.4/4.7.5 列表注入路线据此作废。**实现**：重引 `net/NitroUnlock`（v3，opt-in 默认关，`KEY_NITRO_UI`）——① 任意对象 `vehicleKinds`/`vehicleKind` int≠3 → 3（G1 先置 2、本类随后覆盖为 3，关掉即回 G1 的 2）② 带 `vehicleKind` 的对象（=vehicleSetInfo.data）缺 `nitro` 键 → 补 `"nitro":0`（保持关的诚实状态）；身份字段（vehicleType 系）/deviceType 一律不碰。NetPatch 集成：nitro 与 G1/G2/回填共树一次重建，patched 行带 `nitro{kinds,state}`；UI 卡片「氮气加速入口」回归（依据+边界说明）。**边界**：仅显示实验，AE5 控制器无此功能，勿拨 App 内开关 |
| **4.7.7**（vc 60） | **六项诊断功能接入预备（协议层落地,2026-11-06 台架+逆向全链路）**：为「学卡(原厂流程)/删卡/校正里程/读故障码/消故障码/ABS 开关」准备协议基座。① 新增 `diag/VciLink`：官方 ZSCAN VCI 私有协议 L3 数据层(56/ab 帧,len u16 LE 含 crc;cmd 68=RS485 写/69=轮询/60=配置/6A=触发),流式解析+CF/ED 提取,全部向量取自台架实抓 ② 新增 `diag/ZeehoRs485Ops`:六项功能的帧序列定义——学卡 4 帧(进模式 `F4 02 3900`+厂钥块1/2+退模式)、删卡(`F4 02 3A00`)、**NFC 16B 厂钥 = E33A2D47D5576C76 + AFC04B0FE9A69FDF**(Diag.so rodata 硬编码,V33.21/V33.23 同串,逐字节与实抓一致)、诊断会话建立组(60×3+69×2+6A1031,两种模式 0x000F/0x0001)、CAN 线里程(`2E 0309`)与 DTC 读(`19 02 09`)清(`14 FF FF FF`);RS485 里程/清码、ABS 命令显式 `UnsupportedOperationException`(证据未齐不盲发,红线) ③ `DiagSelfTest` 5→10 项:新增学卡/删卡帧向量逐字节断言、流程序列完整性、VciLink L3 解析、cmd68→CF/ED 提取(厂钥块还原)、里程 CAN 帧 ④ 校验和算法定标:CF/ED `sum(msgId+len+data)&0xFF` 实抓 231/231 全命中(既有 `Rs485` 实现一致,无需改)。**边界**:全部为离线协议常量+自检,未接传输后端/未发真实车辆;RS485 清码需 MCU 台架、ABS 与 RS485 里程命令待逆向补齐后开放。证据:`obd-diag/采集/20261106_zscan_s1/`+`docs/features/diagnostics.md` §1.6/§1.7 |
| **4.7.6**（vc 59） | **撤回氮气盲改探测，保留全量取证（AE7 账号直采路线）**：车主定案 —— AE7 与 AE5i 同属 gemini 硬件平台、固件设置项互通，直接登录带 AE7 车主权限的账号捕获 AE7 设置表单即可，无需盲猜 gate。① **删除 `net/NitroUnlock`**（v4.7.4 设置列表 flip/inject、v4.7.5 nitro 键位盲翻全部撤回；`KEY_NITRO_UI`、UI 卡片「氮气加速入口（实验）」、ConfigSender/RemoteSettings 接线同步移除）② **保留并改名 `net/NetDump`**：被动全量取证（常开无开关）——每个接口（去 query）第一份 JSON 响应原文 ≤256KB 落盘 `speedhunter_netdump.log`（8MB 轮转），即 AE7 直采工具；用途与读法写在类注释与 `docs/features/nitro-ui.md` ③ `patch failed` 带 URL 的改进保留。**行为**：对官方 App 的响应改写回到 v4.7.3 语义（仅 G1/G2/回填），新增的只有只读取证落盘 |
| **4.7.5**（vc 58） | **氮气加速入口 v2：nitro 键位盲翻 + 全量取证**（v4.7.4 实测未出入口，判读另有类似 G1/G2 的车型能力位门控）：① `NitroUnlock` 新增**名字驱动盲翻**——任意响应里键名含 `nitro`（忽略大小写）的 Boolean false→true、Integer 0→1（字符串不动防改坏文案），覆盖 nitroFlag/isNitro/supportNitro 等任意命名，与 G1 vehicleKinds/G2 cyclingEventStatisticFlag 同族；设置列表 flip/inject 保留 ② **dump 全量化**：每个接口（去 query）第一份 JSON 响应原文（≤256KB）落盘 `speedhunter_netdump.log`（上限 2→8MB）——盲翻未命中也能凭此文件定位真实 gate ③ 设置接口家族实测定位：`vehicleSet/vehicleSetInfo/<VIN>`（390 次/日，MotoSettingRsp 来源）、`vehicleSet/items|itemsV2|propertyOne/one`（hook 日志 URL 统计） ④ 日志去重：无命中按 URL 只记一次（v4.7.4 每响应一行被 dbpoint/send 刷屏）；`patch failed` 带 URL（识别 peekBody 失败是否命中设置接口）。**待测**：实车后回传 netdump + nitro 日志行 |
| **4.7.4**（vc 57） | **氮气加速入口（纯 UI 实验）**：官方 App v3.0.5 一包多车型、已内置全套氮气 UI（`nitro`/`nitro_tip` 字串、设置页图标 `ic_setting_nitro`、自定义键图标 `ic_key_nitrogen(+_bg)`），AE5i 上休眠；设置页图标命名规律 `ic_setting_<functionCode小写>` + 布局零静态引用（数据驱动页面）⇒ functionCode=`NITRO`，网络层改写有效。① 新增 `net/NitroUnlock`：**常开 dump**（命中 `vehicleSettingList` / `functionCode`+`isSupportSetting` 特征或设置类 URL 的响应，完整原文落盘 `speedhunter_netdump.log`；同接口去 query 只存一份、256KB/份）+ **opt-in 改写**（`NITRO` 条目 flip `isSupport`/`isSupportSetting`=true；列表缺省则按 AE5i 云端实测 VehicleSetting 序列化形状注入一条，空列表防 null），先 flip 后 inject、单响应只走其一 ② `HookLog` 新增 `dump()` 独立落盘通道（2MB 轮转、与主日志分开）；`Keys.KEY_NITRO_UI`（默认关）经 RemoteSettings/ConfigSender 下发；骑行记录页新卡片「氮气加速入口（实验）」（开关 + 边界与取证说明）③ `NetPatch` 集成：nitro 与 G1/G2/回填共用同一棵 JSON 树、只重建一次响应体，`patched` 日志带 `nitro{flip,inject}` 计数。**边界**：仅显示实验 —— AE5 仪表配置字「氮气加速 0:无, 1:有」且本车为无、MCU/控制器无此功能，**勿拨动 App 内该开关**（写入不会生效）；NITRO 在 49 项列表中「缺省还是 false」待 netdump 确认（DashProbe 旧 model dump 被 HookLog 截断，48 项后不可见）。文档 `docs/features/nitro-ui.md` |
| **4.7.3**（vc 56） | **车辆诊断板块复活（离线内核落地）**：把 `obd-diag`（ZEEHO 原厂蓝牙诊断模块与 App 分析记录）的协议核心移植进 SpeedHunter，作为后续接入 Xposed 模块诊断功能的地基。① 新增 `diag` 包（纯 Java、零硬件依赖、编译期可验证）：`Hex`/`IsoTp`/`Uds`/`DtcCodec`/`Rs485` + `DiagSelfTest`，覆盖 ISO-TP 单/多帧拆组、UDS 服务构造与应答解析、等级1 seed-key（seed 0→key 0x8036194E）、DTC(19 02 09) 解码、RS485 CF/ED 帧编解码 ② `DiagFragment` 由「🚧Under Construction」占位改为**诊断工具箱**：标题 + 状态说明 + 「重新运行协议自检」按钮 + 等宽自检报告（5 项全绿即通过）+ 已内置/待接入能力清单 ③ `docs/features/diagnostics.md` 重写为接入方案：资产盘点 + 两条传输路线（A.VCI 硬件 BLE/SPP / B.Hook 原厂 App 的 CFCP/MCP2 通道）+ 5 阶段计划 + 开放问题。**边界**：仅为离线算法 + 自检，未连接任何 ECU/硬件；AE6 PRO E015 `0x723`、AE7 `0x714` 链路为来源声明、本项目未复测。版本号升 v4.7.3（versionCode 56） |
| **4.7.2**（vc 55） | **自定义键映射：固定 7 扩展为 23 项官方功能码可选**：① 骑行记录页把「自定义键 = 切换信息组」卡改为 **「自定义键映射」**：总开关 + **「按键功能」**选择行（显示「名称 · 编码」，点击弹出 23 项单选列表）+ 提示「保存配置后，前往官方 App 的自定义键页面再次保存。」② 新增 `customkey/CustomKeyFunction`：与官方 App「选择按键功能」列表逐项一致的 23 项码表（1/2/3/4/5/6/7/8/9/10/11/12/13/14/15/16/17/18/19/20/21/28/31），每项带证据等级（AE5i 云端实测 / 仪表固件分支 / MCU 未验证）③ `CustomKeyOptions.targetValue()` 改读新键 `custom_key_target`（默认 7），未知码回落 7；`Keys` 新增 `KEY_CUSTOM_KEY_TARGET`；`RemoteSettings` 新增 `getInt`/`putInt`；`ConfigSender` 同步推送目标码；`CustomKeyForce` 日志按功能名输出。**真实性复核**：本车云端实测 `commandCode=1/3/19/31` = `SAY_HELLO`/`CUSHION_UNLOCK`/`STEEP_SLOPE_DESCENT`/`NO_OPERATION`，与码表完全一致；固件 `CustomKeyFunctionSet` 对 7/10/20 有专属分支、31 = 无操作；其余为 MCU 侧、AE5i 未验证（UI 明确标注）。**默认行为不变**（7 = 切换信息组，2026-10-28 实车验证） |
| **4.7.1**（vc 54） | **自定义键配置可靠性修复（反向拉取）**：修复「用户在 SpeedHunter 里先拨开关、后打开官方 App」时开关不生效的时序缺陷。原 `ACTION_CONFIG` 广播若早于 com.cfmoto 内 hook 接收器就绪会被静默丢弃，导致 `CustomKeyOptions.enabled()` 一直读默认值 false。v4.7.1 改为**挂钩后由 hook 主动反向拉取**：hook 在 `MainHook` attach 注册接收器成功后，立即发 `ACTION_CONFIG_SYNC`（定向 `com.github.speedhunter`）向 UI 要一次最新配置；UI 进程（`UiApp`）的 `ConfigSyncReceiver` 收到后把当前 SharedPreferences 经 `ACTION_CONFIG` 重发给 com.cfmoto，覆盖上述丢广播时序。新增共享 `core/ConfigSender`（UI 拨开关与反向重发共用同一套广播构造，消除重复逻辑）。**注意**：本机若此前测失败是 LSPosed 未重载旧模块（v4.6.6 仍挂载）所致；安装新 APK 后务必 `am force-stop com.cfmoto` 让其重新加载模块。版本号升 v4.7.1（versionCode 54） |
| **4.7.0**（vc 53） | **自定义键 = 切换信息组（功能码 7）· UI 开关上线**：骑行记录页「急刹/压弯回填」与「版本」两张卡之间新增开关（opt-in，默认关）。开启 ⇒ 提示「自定义键设置全映射为切换信息组（里程组 ⇄ 胎压组）」；关闭 ⇒ 提示「自定义键功能按照 ZEEHO App 的选项为准」。底层沿用 `customkey` 包：在官方 App 的 `CustomKeySelectActivity#handleSave` 前置把 `CustomButtonCode.commandCode` 反射改写成 7，App 用自身 4G 通道发出（实测全文件 `cmd=0x0A` 写帧 0 条、恒走 4G、从不走 BLE），车端 `SetItem4` 落入 7，仪表主页按自定义键即在里程组 ⇄ 胎压组间切换，从而在首页显示前后轮胎压/胎温。**移植自 DashProbe v0.6.0（2026-10-28 实车验证通过：切组成功，且重启/投屏/来电后功能不丢）**。版本号升 v4.7（versionCode 53）。源码 `customkey/CustomKeyOptions` + `customkey/CustomKeyForce`，UI `ui/RideFragment` + `res/layout/activity_ride.xml`，文档 `docs/features/custom-key.md` |
| **4.6.6**（vc 52） | **应用内图标换用 Material Symbols**：① **未挂载状态图标** = `error`（此前是隐藏不显示；卡片本身已是 `colorErrorContainer` 色调，图标语义与配色一致）② **运行日志分区图标** = `analytics`（原来是 `ic_tune` 滑块，语义不符）③ **OTA 推送页分区图标**：选择升级包 `file_open`（原 `ic_info`）、连接仪表 `connect_without_contact`（原 `ic_visibility`）、车机信息 `mobile_info`（原 `ic_check_circle`）、推送与刷写 `transition_push`（原 `ic_public`）④ 新增 6 个 drawable，取自 Material Symbols Outlined 官方源（960 视口；SVG 的 viewBox y 轴为负，用 `<group translateY="960">` 平移进可视区）；OTA 分区图标沿用既有 `app:tint="?attr:colorPrimary"`，仍跟随主题取色 ⑤ 各图标形状已逐栅格化验证（无裁切、可辨认） |
| **4.6.5**（vc 51） | **图标底色 Monet 动态取色（按手机内已安装的 MMRL 实现机制）**：从设备拉取 `com.dergoogler.mmrl`（v34346-playstore）的 APK 逐项 dump 其图标资源，发现其 `color/launcher_background` 带 **`v31` 变体指向 `@android:color/system_accent1_600`**（框架运行时按壁纸生成的 Monet 动态色）。**这才是动态取色底色的正确机制**——自适应图标的 `<background>` 层直接引用系统动态色，图标底色自动跟随壁纸变色，**完全不依赖启动器是否支持「主题图标」**（`<monochrome>` 层要启动器配合才生效，此前几轮全耗在这条路上）。本版照此实现：① 新增 `values-v31/colors.xml`：`ic_launcher_background = @android:color/system_accent1_600` ② `values/colors.xml` 的静态兜底色改深中性蓝灰 `#37474F`（仅 API<31 老系统可见）③ 前景改**白色** `#FFFFFF`（落在 Monet 动态色底上才清晰，与 MMRL 的白图形同做法；几何不变，仍是「骑行记录」自行车、scale 1.8、≤60%）④ adaptive-icon 结构不变：`<background>` = `@color`、`<monochrome>` = foreground、无 roundIcon。**运行时实证**（临时探针，已删）：`background=ColorDrawable color=0xff336940` —— 当前壁纸生成的 Monet 绿，而非静态兜底色，证明动态取色生效。拉取的 MMRL / framework-res APK 已清理 |
| **4.6.4**（vc 50） | **启动器图标 Monet 取色修复（按 com.dergoogler.mmrl 可用实现对齐）**：**根因** = `<background>` 层用了 `@drawable` 矢量图。启动器实现主题图标的做法是「取背景层纯色 → 换成壁纸 Monet 动态色，再给 monochrome 剪影重新着色」；背景是矢量图时取不到纯色 ⇒ 直接放弃主题化、原样显示背景+前景（即用户看到的「白底黑车、不跟随取色」）。**修复**：① `<background>` 改 `@color/ic_launcher_background`（#FFFFFFFF → ColorDrawable）② `<monochrome>` 改指向 `@drawable/ic_launcher_foreground`（与 MMRL 相同，monochrome 不再用独立 drawable）③ 删除 `drawable/ic_launcher_background.xml`、`drawable/ic_launcher_monochrome.xml`（此前后台轮的错误实现全部清掉）④ 造型不变：仍复用「骑行记录」tab 图标 `ic_tab_ride` 的自行车字形（scale 1.8、深色 #212121、约占安全区 54% ≤ 60%），回退态 = 白底深车 ⑤ 无 `roundIcon`（与 MMRL 一致）⑥ 运行时探针实证：`background=ColorDrawable`、`monochrome=VectorDrawable`、`AdaptiveIconDrawable` 三图层齐全。**附：历轮图标迭代排查结论**——`<group>` 变换、独立 monochrome 资产、`@drawable` 背景、`roundIcon`、启动器缓存（多次升版 + force-stop）均逐一排除；设备为 Nothing Phone（Metroid / Nothing OS 4.x，启动器 `com.nothing.launcher` 4.0.21） |
| **4.6.1**（vc 47） | **7 项修复 + 3 项清理**：① **主题图标**：`<monochrome>` 改用铺满 66dp 安全区的新资产 `ic_launcher_monochrome`；另补 `android:roundIcon`（见 ⑩）。已核对 APK 内 `adaptive-icon` 确实带 `monochrome` 且指向该资产 —— 主题图标最终由启动器渲染，启动器侧需开启「主题图标」且支持圆形图标请求 ② **诊断页透底**：占位布局补 `?attr/colorSurface` 背景 —— 此前它是唯一没背景的 Fragment 根，show/hide 切换时上一页透出来 ③ **横竖屏**：重建后用 `onSaveInstanceState` 恢复当前 tab、按 tag 复用 FragmentManager 已恢复的 Fragment（不再重复 add 导致双份页面）；横屏（M3 medium width class）改用侧边 `NavigationRailView`（新增 `layout-land/activity_main.xml`），宿主统一绑 `NavigationBarView` ④ **OTA 分区图标**：五处 `ImageView` 加 `app:tint="?attr/colorPrimary"`（原 drawable 硬编码黑/白填充，深色模式下不可见）⑤ **扫描状态及时刷新**：开始扫描 / 发现设备时同步刷新「连接仪表」状态行与「车机信息」卡（此前只刷 P2P 状态行，另两处停在旧值）；「发现状态」新增「扫描中…」档 ⑥ **SSID 兼容 CFMOTO-**：`CarWifi.SSID_PREFIXES` + `isCarSsid()`（剥 `WifiInfo` 的引号后判前缀），`CarNet` 扫描与 OTA 页「当前 Wi-Fi」判断同步 ⑦ **壁纸页扫描列表重做**：复用 `view_peer_row`（名称 / MAC / 状态 + 整行可点 + 连接按钮），仪表设备标「优先连接」并自动预选，扫描中 / 空结果均有状态反馈，与 OTA 页同一设计 ⑧ **移除未挂载时的无作用 ✗ 图标**：状态卡右上角那枚 `ic_clear` 是纯装饰、点击没有任何行为 ⇒ 未挂载时整枚图标 `GONE`，已挂载才显示 ✓ / ⓘ ⑨ **压弯标定页移除「为什么默认是这组数」整张卡**（含 `@string/tune_why`）—— 一段实验数据解释，对调参没有操作价值且数字会过期；保留「原理与用法」卡 ⑩ **补 `android:roundIcon`**：新增 `mipmap-anydpi-v26/ic_launcher_round.xml`（与方形同内容、含同一 `monochrome`），供会**单独请求圆形图标**的启动器保留 Material You 主题图标能力 —— 只给方形时启动器会自己裁圆，那一步用的是 background+foreground 合成图，`monochrome` 用不上 |
| **4.6**（vc 46） | **合规化改名**：① 项目 / 应用名统一为 **SpeedHunter**（本地目录、`settings.gradle`、`app_name`、产物名 `speedhunter-v<version>.apk`）；② 包名 `com.github.zeehospeedhunter` → **`com.github.speedhunter`**（命名空间 / applicationId / 源码目录 / `xposed_init` / Provider authority / 广播目标包名同步更换）；③ **移除文档与界面中的 ZEEHO / CFMOTO / 极核 品牌字段**，仅保留功能性必要项（Xposed 作用域 `com.cfmoto`、车机 SSID 前缀 `ZEEHO-`、BLE/P2P 设备名匹配、`/dev/cfmoto_cfcp`、`cfmoto_P2p_server` 固件组件名等）；④ 内部标识同步中性化：日志 tag `ZeehoHook`→`SpeedHunter`、`[ZeehoXxx]`→`[Xxx]`、落盘文件 `zeeho_hook.log`→`speedhunter_hook.log`、`zeeho_config.json`→`speedhunter_config.json` 等；⑤ 版本号 4.5 → 4.6。**无功能行为变化**；因包名变更，旧包需卸载后全新安装，并在 LSPosed 重新勾选作用域 |
| **4.5**（vc 45） | ① **移除 5555 ADB 直刷通道**：删除 `AdbWifiClient` / `OtaAdbPusher` 及 OTA 页对应入口，恢复为单一 p2pTool 推送通道（原 P2P 组主 10086 路径）。② **车辆诊断板块转入「施工中」**：移除诊断界面与底层引擎（`diag/` 包、`VehicleLink`、`CarNetController`、`P2pPanel`、`view_carnet.xml`），`DiagFragment` 仅保留「🚧Under Construction.」占位，后续版本合并大改动后重做。③ 两项调整均不含运行期行为变化，骑行记录 / OTA 推送 / 壁纸 / 投屏功能不受影响 |
| **4.0**（vc 44） | **重构为单 Activity + Fragment（Material Design 规范范式）**：① **架构**：5 个平级 Activity（`RideActivity`/`OtaActivity`/`WallpaperActivity`/`MirrorActivity`/`DiagActivity`）合并为**单宿主 `MainActivity` + 常驻底栏 + 5 个 Fragment**（`RideFragment`/`OtaFragment`/`WallpaperFragment`/`MirrorFragment`/`DiagFragment`，基类 `BaseTabFragment`）。底栏只在宿主创建一次，切 tab 用 `show()/hide()` 换 Fragment、**底栏实例不重建**。这是「无点击波纹 / 快速连点闪烁 / 冷启动首次点击图标抖动」三个症状的**根因修复**——它们同源于「每个 Activity 各持一份底栏」，切 tab 时底栏被重建（波纹被打断、指示器重新测量）。② 底栏高度钉死 `80dp`（M3 规范值），各页布局移除各自的底栏 `<include>`。③ 保留 Material You active indicator 动画与点击波纹（不再有 Activity 切换去掐断动画）。④ 外部入口路由：通知 / Service 的 `PendingIntent` 改指 `MainActivity` 并带 `EXTRA_TAB`（`R.id.nav_*`），宿主据此选中初始 tab 并把远程驱动 extras 转发给对应 Fragment。⑤ 原各页 `onResume` 里的「切回本页」逻辑改为宿主在选中/取消选中时调 `onPageShown()`/`onPageHidden()`（如发一次 hook PING、刷新 Wi-Fi / P2P 组信息）。⑥ 骑行记录页标题与状态卡、诊断页标题、Tonal Spot 着色沿用 4.0 既定设计。⑦ `NavBar.java` 与 5 个 Activity 删除；`OtaPushService`/`StandaloneMirrorService` 通知入口改指宿主。⑧ **系统导航条（手势区）沉浸**：底栏被抬到手势区上方，其下方那一段靠窗口导航条颜色填；新增 `EdgeToEdge.applyNavBarTint()` 把导航条刷成底栏同色（`colorSurfaceContainer`）并关掉 API29+ 对比度蒙版，使底栏 + 手势区连成一整块 surface（此前该逻辑在旧 `NavBar` 里，重构时遗漏导致手势区透出窗口底色 `colorSurface`、与底栏有色差） |
| **3.7**（vc 43） | **自定义壁纸 / 投屏优化 / UI 重构**：① 选图裁 307×460 / 1024×600 → 自动打包推仪表（P2P 复用 OTA 的 `CarP2p`）；② 合入社区 3.6.x 编码器回退、连续帧流畅模式、平衡 15 fps / 800 kbps、写入截止时间刷新（修自动断开）、旋转复用投屏授权、实时性能统计与测试画面；③ 主页改 MD3 底栏 5 tab（骑行记录 / OTA 推送 / 壁纸推送 / 仪表投屏 / 车辆诊断），状态卡区分「已激活 / 未激活」 |
| 3.5 | OTA 推送控制台 + 六项检查、车端诊断（DoIP/UDS/BLE/RS485） |
