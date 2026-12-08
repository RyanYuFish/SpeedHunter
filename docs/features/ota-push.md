# OTA 推送控制台

## 流程

```
进 OTA Update 窗口（10086 常开）
 → Wi-Fi Direct 建组取组主
 → SAF 选包
 → 六项检查（任一不过 ⇒ 禁推）
 → 确认弹窗
 → 推裸 GEMINI_PACK.BIN 到 10086
     ① 十进制长度
     ② 文件名        ★ 与①之间、②之间需秒级间隔
     ③ 文件体（1MB 分块）
     ④ 3 字节 "OTA"  ★ 与③之间同样需隔开
 → 仪表进度条 → 写完关机 → 上电
```

## 六项检查

车机「升级包校验失败」只覆盖 ①；②~⑥ 由 U-Boot 执行，**失败无提示**（进度条停住）⇒ 推送前必须验完。

| # | 检查 | 失败后果 |
|---|---|---|
| ① | 内层 `MD5SUM*` = `md5(pack[0x400:])` | 提示校验失败，未开始刷 |
| ② | main 脚本 uImage `dataCRC` + `headerCRC` | 只擦不写 |
| ③ | 分区表 MD5（核对识别数量） | 半刷 |
| ④ | main 脚本内硬编码 MD5（核对识别数量） | 半刷 |
| ⑤ | SPAPP SquashFS superblock | 挂载失败 / 失 +x |
| ⑥ | GD32_APP S-record 记录校验 | MCU 编程拿到垃圾数据 |

判定只看六项是否全过，与原厂无关。

## 改包同步四处（缺一必砖）

1. 分区表 MD5
2. 脚本 74 个硬编码 MD5
3. uImage `data CRC`（`+0x18`）+ `header CRC`（`+0x04`）
4. `MD5SUM*`（最后）

镜像起点 `off+0x400`；校验点按出现顺序配对。
`fix_pack_md5.py` 表基址 `0xC80`，`repack-spapp.py` 用 `PT=0x0C00`（同表编号差 1）⇒ 分区级校验用 `parse_table`。

## 红线

电量 ≥ 25%、非充电、非 Ready；不断电 / 不动车 / 不关 Wi-Fi；
疑在刷写中**禁止反复上电**（串口 `ttyS0 @921600`，`ispsp update usb|mmc|nvm 0|1|2`）。

源码：`ui/OtaActivity`、`ota/OtaPackVerify`、`ota/OtaPushService`、`ota/OtaSocketPusher`、`ota/OtaP2pToolPusher`

本页 10086 通道是**默认推送通道**（5.2.18 起）：守候失败（连续 3 次推包失败）或
超时（5 分钟）时，推送页弹兜底弹窗，可改走 10950 免按键（沿用同一次选包与门控）。

免按键官方 10950 通道（AE5/AE5i/AE4/AE7 全车系适用）走
[ota-official-push.md](ota-official-push.md)，入口在**推送页顶栏齿轮的 OTA 推送设置
二级页**（三开关：允许降级 / 仅推包 / 免按键 OTA=通道选择器）；两通道为
**同一等级的路径**（本页需 OTA Update 窗口，10950 免按键免窗口），按固件与场景选用。
**5.2.19 起**两通道都由推送按钮**点击触发**整链，且单 BIN（GEMINI 魔数）与
OTA zip 同过六项门控。

## LOG 取证与 RST 判据（5.2.28）

- **LOG 拉取**（`ota/OtaP2pToolPusher.probeLog`）：车机先回 3B `LOG` 前缀，再 `fork /bin/tar`
  打包整个 `log_service/`，之后才发长度/文件名/tar。故未见到 `ustar` 魔数前等 60s，
  见到后 6s 收尾；只回 3B 前缀时**不算成功**（返回 -2、原始字节留存），不据此判刷写结果。
- **EAGAIN ACK**：车端收包循环遇 `recv` 重试会回 3B ACK；③ 发文件体期间由后台线程吸收计数，
  避免接收缓冲堆积反压，不作为回包/失败判据。
- **RST 不是失败判据**：成功路径 `VerifyChecksum is 0 → Vendor_Data_Write_String is 0 →
  ioctl(0x4544) → 重启` 本身就会让 TCP RST。观察窗以 RST 结束仍记推送完成；
  是否真刷入以车端 LOG / SSH 读分区为准。15s 零字节且连接未断则更接近"未触发刷写"。
- 取证详见 `dist/ota-diagnostics/2026-12-07/analysis-本地镜像取证与取证方案.md`。
