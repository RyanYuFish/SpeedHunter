# 免按键 OTA 推送（官方 10950 协议 · 开关形式）

对应需求 m01744（2026-11-25）：按 `docs/107`（官方 OTA 触发方式总纲）与 `docs/108`
（车主 hook 日志成功实证）复刻官方 App 的本地推包链路，实现**免按键**——无需按键组合、
无需 OTA Update 隐藏窗口、无需投屏。5.2.16 起入口为**开关**（打开=守候即推，
拨回=取消），适用 AE5/AE5i/AE4/AE7 全车系（系统平台一致）。

## 适用条件

| 条件 | 说明 |
|---|---|
| 车系 | **AE5 / AE5i / AE4 / AE7 全车系**（系统平台一致，10950 常驻由 OTAModule::initial 拉起；AE7 FB70 SW.1.00.61 实证） |
| 兜底 | 若版本协商无回包，可走 [ota-push.md](ota-push.md) 的 10086 通道（OTA Update 窗口）兜底 |
| 车况 | P 档、静止、电量 ≥ 20%（车机门控；推送侧红线仍按 ≥25%） |
| 网络 | 与仪表同一 Wi-Fi Direct 组（仪表当组主 192.168.0.1；本页「扫描仪表」自动建组） |

## 流程（开关形式）

```
扫描仪表 → Wi-Fi Direct 建组（仪表 GO）
 → SAF 选 OTA zip 整包
 → 六项检查（任一不过 ⇒ 禁推）
 → 打开「免按键 OTA」开关（守候 10950，连上即自动推）
     cmd7 复位 → 版本协商 → START → cmd6 进度 → PREPARE
     → DATA 64KiB×N → END → 1Hz 心跳等校验
     → （开关开）回 ack → 车机 md5+解压+校验 → U-Boot 刷写
 → 拨回「关」= 取消守候（已进传包/心跳段不可打断，等回调结束）
```

- 推的是 **OTA zip 整包**（车机收到后自己 md5 + unzip + verify；与 10086 通道推裸
  GEMINI_PACK.BIN 不同）。
- 50% 拐点 = END ACK 后：前半传输，后半车机校验（104MB 官方包实测 ~71s），期间手机
  1Hz 心跳保活；收到校验请求（cmd4）后回 ack 才真正进 U-Boot。
- 「传完自动触发刷写」关 = 收到校验请求不回 ack，包落盘即停（与 10086 通道同语义）。

## 门控（与车机真实拒绝码对齐，Ghidra 实证）

每步 ACK 硬门控 `code=="1"`；否则终止并给人话：

| 阶段 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|
| START/PREPARE/END | 车型不符 | 非 P 档 | 有车速 | 电量<20 |
| cmd4 校验 | — | 非 P 档(5) | 有车速(6) | 电量<20(7) |

另有：版本协商硬门（0x80000011 + code==1）、降级门（默认拒，显式开关放行）、
AE7 .61 包车型门（AE7/AE7PRO/FB70——该包自身的 vehicleType 校验，非车系限制）、
六项检查 preflight、推送前 zipMd5 复检。

## 红线

与 [ota-push.md](ota-push.md) 完全一致：电量 ≥ 25%、非充电、非 Ready；
心跳期间不动车机、不关 Wi-Fi、不关 App；ack 回完丢 P2P / 中控全黑 = 已进 U-Boot，
**禁止反复上电**。

## 源码

`ota/OtaOfficialPusher`（协议主体 + cancelWatch）、`ota/OtaPushService`
（startOfficialWatchPush/stop 前台路由）、`ui/OtaFragment`（sw_official_push 开关入口）。
协议与帧格式证据链见项目级 `docs/107`、`docs/108`。
