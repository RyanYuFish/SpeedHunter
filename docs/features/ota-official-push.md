# 免按键 OTA 推送（官方 10950 协议 · 点击触发）

对应需求 m01744（2026-11-25）：按 `docs/107`（官方 OTA 触发方式总纲）与 `docs/108`
（车主 hook 日志成功实证）复刻官方 App 的本地推包链路，实现**免按键**——无需按键组合、
无需 OTA Update 隐藏窗口、无需投屏。**5.2.19 起（m03003）**：免按键开关降级为
**纯通道选择器**（设置页 `OtaSettingsActivity`，默认 10086）——不再有选包前置，
整链由**推送按钮点击触发**（对齐官方 App「立即升级」语义）；同时支持**单 BIN
直推**（自动包装）。适用 AE5/AE5i/AE4/AE7 全车系（系统平台一致）。

## 适用条件

| 条件 | 说明 |
|---|---|
| 车系 | **AE5 / AE5i / AE4 / AE7 全车系**（系统平台一致，10950 常驻由 OTAModule::initial 拉起；AE7 FB70 SW.1.00.61 实证） |
| 同级通道 | 10950 与 10086（[ota-push.md](ota-push.md)，OTA Update 窗口）为**同一等级的路径**：10950 免按键免窗口，10086 需 OTA Update 窗口；版本协商无回包（固件太旧）时改走 10086 |
| 车况 | P 档、静止、电量 ≥ 20%（车机门控；推送侧红线仍按 ≥25%） |
| 网络 | 与仪表同一 Wi-Fi Direct 组（仪表当组主 192.168.0.1；本页「扫描仪表」自动建组） |

## 流程（5.2.19 点击触发）

```
推送页：SAF 选包（OTA zip 整包或单 BIN） → 六项检查（任一不过 ⇒ 禁推）
 → 顶栏齿轮 → OTA 推送设置 → 打开「免按键 OTA」开关（纯通道选择，可随时切）
 → 回推送页，按钮已变「推送与刷写 / 免按键 10950 · 官方协议」
 → 点击按钮 → 确认弹窗（通道/地址/包名/触发说明/红线）→「开始推送与刷写」
 → 模块自动建组（Wi-Fi Direct，仪表 GO）→ 连上即推：
     cmd7 复位 → 版本协商 → START → cmd6 进度 → PREPARE
     → DATA 64KiB×N → END → 1Hz 心跳等校验
     → 回 ack → 车机 md5+解压+校验 → U-Boot 刷写
```

- **单 BIN 包**（`OtaPackVerify.isRawPack`：GEMINI 魔数）在点击后先自动包成官方
  同款单条目 zip（同目录 `<名>.ota.zip`）再走 START/DATA——车端解包链路不变，
  10086 通道同理直收裸 BIN。
- 车机收到的是 **OTA zip 整包**（自己 md5 + unzip + verify）。
- 50% 拐点 = END ACK 后：前半传输，后半车机校验（104MB 官方包实测 ~71s），期间手机
  1Hz 心跳保活；收到校验请求（cmd4）后回 ack 才真正进 U-Boot。
- 「仅推包」开 = 收到校验请求不回 ack，包落盘即停（与 10086 通道同语义）。

## 与 10086 默认通道的配合（5.2.18）

- 推送页主按钮默认走 **10086**（OTA Update 窗口通道）；免按键 OTA 是按需打开的
  第二通道，两通道同级，按固件与场景选用。
- 10086 守候失败（连续 3 次推包失败）或超时（5 分钟）时，推送页弹**兜底弹窗**：
  「保持 10086（进 OTA Update 模式重试）」或「改走 10950 免按键」（沿用同一次
  选包与门控直接进确认弹窗）。
- 选包与六项检查在**点击推送时**校验（官方时序：一切由「立即升级」发起）；
  换包后需重新过六项。

## 门控（与车机真实拒绝码对齐，Ghidra 实证）

每步 ACK 硬门控 `code=="1"`；否则终止并给人话：

| 阶段 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|
| START/PREPARE/END | 车型不符 | 非 P 档 | 有车速 | 电量<20 |
| cmd4 校验 | — | 非 P 档(5) | 有车速(6) | 电量<20(7) |

另有：版本协商硬门（0x80000011 + code==1）、降级门（默认拒，显式开关放行）、
六项检查 preflight、推送前 zipMd5 复检。

**门控口径**：放行只依据**包自身结构**——六项检查全过即可，与包的来源、标签、
构建方式无关；不再按 MD5 白名单判定，也不绑定任何母包版本。
车型/车况门以**车机固件内置的 checkUpgradeRequirements** 为权威——推送侧不预判车型，
车机拒绝码（START code=2 等）按上表人话提示。`version_info/CustomerVersion`
（如 `SW.1.00.61`）仅作识别信息展示、并给降级门提供目标版本，不参与放行判定。

**包格式**：升级 `.zip`（单条目 `GEMINI_PACK.BIN`）与裸 `GEMINI_PACK.BIN` 都收。
10950 通道推送前自动把裸 BIN 包成官方同款单条目 zip，车端解包链路不变。

## 红线

与 [ota-push.md](ota-push.md) 完全一致：电量 ≥ 25%、非充电、非 Ready；
心跳期间不动车机、不关 Wi-Fi、不关 App；ack 回完丢 P2P / 中控全黑 = 已进 U-Boot，
**禁止反复上电**。

## 源码

`ota/OtaOfficialPusher`（协议主体 + cancelWatch + preparePushFile/wrapPackAsZip
单 BIN 包装）、`ota/OtaPushService`（startOfficialWatchPush/stop 前台路由）、
`ui/OtaSettingsActivity` + `ui/OtaSettings`（设置二级页：降级/仅推包/通道选择器）、
`ui/OtaFragment`（通道分流 + confirmOfficialPush + 兜底弹窗 offerOfficialFallback）、
`ota/OtaPackVerify`（isRawPack/verifyAny 裸包门控）。协议与帧格式证据链见项目级
`docs/107`、`docs/108`。
