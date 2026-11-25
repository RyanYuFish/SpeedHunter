package com.github.speedhunter.ota;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.json.JSONObject;

import com.github.speedhunter.core.HookLog;

/**
 * <b>免按键推送</b> —— 官方 App 1.6.x 的 10950 协议完整复刻（AE7 / FB70 新固件实证）。
 *
 * <p>证据链（全量见 docs/107、docs/108）：</p>
 * <ul>
 *   <li>docs/107 官方 OTA 触发方式总纲：仪表 OTA = <b>App 本地推包</b>（手机 → 仪表
 *       192.168.0.1:10950），全程<b>无需任何按键组合 / OTA Update 隐藏窗口 / 投屏</b>；
 *       App「立即升级」→ requestGroupInfo+discoverPeers 自建 Wi-Fi Direct 组（仪表 GO）
 *       → connect 10950 → cmd7 → START → cmd6 → PREPARE → DATA → END → 校验 → U-Boot。</li>
 *   <li>docs/108 成功实证（车主 hook 日志逐帧）：20:41:31 START → ACK{"code":"1"}×2 →
 *       cmd6 {"progress":"0"} → PREPARE(空) → ACK×2 → DATA×1597(64KiB/帧)+尾帧 →
 *       END(空) → ACK×2 → cmdFF 心跳×70(1Hz) → 车机 cmd4 {"code":"1"} → App 回
 *       cmd4 ACK(空) → VerifyChecksum → ioctl(0x4544) → U-Boot 刷写。</li>
 *   <li>车端 Ghidra 反编译（AE7 .61 libapis.so apis::socket_l::CmdObserver::rectData）：
 *       帧分派表 + checkUpgradeRequirements（code 1..5）+ checkOtaVerifyRequirements
 *       （code 1/5/6/7）+ otaCancelOtaReqMessage（cmd7 = 状态复位）。</li>
 * </ul>
 *
 * <h3>帧格式（与旧 OtaSocketPusher 的唯一差异 = 首字节）</h3>
 * <pre>
 *   [0]    = 0x01                （旧实现发 0x00；rectData 不检查此字节，官方 App 发 01，照抄）
 *   [1]    = 通道：0x00=DATA 通道 / 0x01=控制通道  （车机回包恒 0x02）
 *   [2..5] = cmd u32 BE
 *   [6..9] = len u32 BE = <b>载荷长度</b>（不含头）
 *   [10..] = payload
 * </pre>
 * <p>★ DATA 帧载荷 <b>64 KiB = 65536</b>（官方 OSS SDK 读缓冲；1597×65536+34877
 * = 104,695,869 = fileSize 分毫不差）。★ rectData 的 [1]==0 分支才认 0x10000006
 * （进度）与 0x10000005（数据）⇒ <b>cmd6 必须发 DATA 通道</b>。★ 心跳 0x100000FF
 * 在分派表里无 case，被静默忽略 —— 纯 TCP 保活，两个通道字节都行（官方用控制通道）。</p>
 *
 * <h3>与旧 {@link OtaSocketPusher}（AE5i 1.01.15 旧协议）的差异</h3>
 * <ol>
 *   <li>首字节 0x01（旧 0x00）。</li>
 *   <li>会话开头先发 <b>cmd7 复位</b>（车端 otaCancelOtaReqMessage：清 otaStarted /
 *       verify 标志、停定时器 —— 复用上一场会话残留状态的唯一手段；软门控，无回包也继续）。</li>
 *   <li>START 之后发 <b>cmd6 {"progress":"0"}</b>（DATA 通道）再 PREPARE。</li>
 *   <li>PREPARE / END <b>空载荷</b>（旧协议 END 带 recvOtaFileFinishedFlag —— 新固件
 *       otaEndMessage 不读 payload）。</li>
 *   <li>每一步 ACK <b>硬门控 code=="1"</b>（旧实现宽松不门控）。code 语义（Ghidra）：
 *       START 2=项目码/车型不符 3=非P档 4=有车速 5=电量&lt;20；cmd4 5=非P档 6=有车速 7=电量&lt;20。</li>
 *   <li>END ACK 之后 <b>1Hz cmdFF 心跳</b>直到车机 cmd4（官方 104MB 包 ~71s；600s 兜底）。</li>
 *   <li>cmd4 校验请求收到后：autoFlash 开才回 <b>空载荷</b> 0x80000004（旧实现带
 *       recvVerifyAckFlag —— 车端 otaVerifyMessageAck 只置 this[0xb2]=1，载荷任意）。</li>
 * </ol>
 *
 * <p><b>红线</b>（与旧推送器一致）：只走 192.168.0.x:10950；推送前六项检查必须全过；
 * 传输一旦打断不续传；心跳期间不动车机、不关 Wi-Fi、不反复上电。</p>
 */
public final class OtaOfficialPusher {

    private static final String TAG = HookLog.OTA;

    public static final String CAR_IP = "192.168.0.1";
    public static final int CAR_PORT = OtaSocketPusher.CAR_PORT;

    /** 官方帧的 DATA 载荷长度（64 KiB；docs/108 帧算术实证）。 */
    private static final int CHUNK = 65536;

    /** 传输期每累积这么多字节抽一次水（防车机回包塞满接收缓冲）。 */
    private static final long DRAIN_EVERY_BYTES = 2L * 1024 * 1024;

    // ---- 命令字（0x1xxxxxxx = 手机发，0x8xxxxxxx = 车机应答/主动下发） ----
    private static final int CMD_RESET = 0x10000007;        // 会话复位（软门控）
    private static final int CMD_START = 0x10000001;
    private static final int CMD_PREPARE = 0x10000002;
    private static final int CMD_END = 0x10000003;
    private static final int CMD_DATA = 0x10000005;
    private static final int CMD_PROGRESS = 0x10000006;     // ★ 必须 DATA 通道
    private static final int CMD_VERSION = 0x10000011;
    private static final int CMD_HEARTBEAT = 0x100000FF;    // 1Hz 保活；rectData 无 case
    private static final int CMD_OTA_VERIFY = 0x10000004;   // 车机 → 手机 校验请求
    private static final int CMD_OTA_VERIFY_ACK = 0x80000004;

    private static final int RSP_SUFFIX = 0x80000000;       // 车机 ACK = REQ | 0x80000000

    private static final int CHAN_DATA = 0;
    private static final int CHAN_CTRL = 1;

    /** 心跳周期（官方 1Hz）。 */
    private static final long HEARTBEAT_MS = 1000L;

    /** END ACK 之后等 cmd4 的兜底窗口。官方 104MB 包实测 ~71s；126MB 量级留足余量。 */
    public static final long VERIFY_WINDOW_MS = OtaSocketPusher.VERIFY_WINDOW_MS;

    /** 降级判定兜底（同 OtaSocketPusher.TARGET_SW；优先用包内 targetSw）。 */
    private static final int TARGET_SW = 15;

    /** 车机候选地址（诊断结果优先，再退回两个默认）。 */
    private static final String[] CAR_HOSTS = {"192.168.0.1", "192.168.49.1"};

    /** 守候取消标志（界面开关拨回「关」时置位；仅对「还没连上」的等待段生效）。 */
    private static volatile boolean watchCancelled = false;

    private OtaOfficialPusher() {
    }

    /** 取消守候：等待段的循环在下一个探测周期退出；已进入传包不可打断。 */
    public static void cancelWatch() {
        watchCancelled = true;
    }

    // ============================================================ 对外入口

    /**
     * <b>免按键守候即推</b>：持续探测 10950，一连上就在<b>同一条连接</b>里跑完整官方序列。
     *
     * <p>免按键的含义：10950 由仪表常驻（docs/107 实证官方 App 无任何
     * 按键/窗口前置；AE5/AE5i/AE4/AE7 系统平台一致），手机只要和仪表在同一个
     * Wi-Fi Direct 组里就能直连；
     * P2P 建组由界面层（OtaFragment）驱动，本类只负责 10950 之后的协议。</p>
     */
    public static void pushWhenReady(final File file, final OtaSocketPusher.PushOptions opt,
                                     final OtaSocketPusher.Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                cb.onLog("=== 免按键官方协议 · 守候即推（连上 10950 即在同一连接内推完）===");
                cb.onLog("官方序列（docs/108 成功实证）：复位 cmd7 → 版本 0x10000011 → START"
                        + " → 进度 cmd6 → PREPARE → DATA 64KiB×N → END → 1Hz 心跳等 cmd4"
                        + " → 回 ACK（开关开时）→ 车机 U-Boot 刷写");
                cb.onLog("· 全程<b>无需</b>按键组合 / OTA Update 隐藏窗口 / 投屏（docs/107）");
                cb.onLog("· 若 10950 拒连：确认 P2P 已连上仪表（本页「扫描仪表」→ 点设备行连接），"
                        + "仪表是组主（192.168.0.1）");
                watchCancelled = false;
                // m03003：单 BIN 先包成官方同款 zip —— 在守候/连车之前做好，
                // 连上 10950 即零打包等待（车机不会干等一条已建连接）。
                File pushFile;
                try {
                    pushFile = preparePushFile(file, cb);
                } catch (Exception e) {
                    cb.onDone(false, "裸 BIN 打包官方 zip 失败：" + e);
                    return;
                }
                long deadline = System.currentTimeMillis() + OtaSocketPusher.VEHICLE_WATCH_MS;
                long lastLog = 0;
                while (System.currentTimeMillis() < deadline) {
                    if (watchCancelled) {
                        cb.onDone(false, "免按键守候已取消（开关拨回关闭）");
                        return;
                    }
                    for (String h : carHostCandidates()) {
                        String src = localIpForHost(h);
                        if (src == null) {
                            continue;
                        }
                        Link link = null;
                        try {
                            link = Link.connect(h, src, 600);
                        } catch (Exception e) {
                            long now2 = System.currentTimeMillis();
                            if (now2 - lastLog > 5000) {
                                cb.onLog("   等待 10950 … " + h + " " + summarizeConnectError(e));
                                lastLog = now2;
                            }
                            continue;
                        }
                        try {
                            cb.onLog("★ " + h + ":" + CAR_PORT + " 已连上（源 " + src
                                    + "）—— 立即开始官方协议推送");
                            runPushOnLink(link, h, pushFile, opt, cb);
                            return;
                        } catch (Exception e) {
                            cb.onLog("   ! 推送异常：" + e);
                            cb.onDone(false, "守候推送中断：" + e);
                            return;
                        } finally {
                            link.close();
                        }
                    }
                    try {
                        Thread.sleep(500L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                cb.onDone(false, "守候 " + (OtaSocketPusher.VEHICLE_WATCH_MS / 1000)
                        + " 秒仍未连上 10950。确认 P2P 已连仪表（仪表当组主 192.168.0.1）"
                        + "或稍后重开免按键开关再试。");
            }
        }, "ota-official-watch").start();
    }

    /** 直推（10950 已确认在听时用）。 */
    public static void push(final File file, final OtaSocketPusher.PushOptions opt,
                            final OtaSocketPusher.Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                Link link = null;
                try {
                    // m03003：单 BIN 先包成官方同款 zip（连车之前做好）。
                    File pushFile = preparePushFile(file, cb);
                    String ip = localIpForHost(carHostFirst());
                    cb.onLog(ip != null ? "源地址绑 " + ip : "⚠ 未找到车机网段本机地址，用系统默认路由");
                    link = Link.connect(carHostFirst(), ip, 8000);
                    cb.onLog("已连接 " + link.s.getLocalSocketAddress()
                            + " → " + link.s.getRemoteSocketAddress());
                    runPushOnLink(link, carHostFirst(), pushFile, opt, cb);
                } catch (Exception e) {
                    cb.onDone(false, "连接失败：" + e);
                } finally {
                    if (link != null) {
                        link.close();
                    }
                }
            }
        }, "ota-official-push").start();
    }

    // ============================================================ 主流程

    /**
     * 在已建立的连接上跑完整官方序列。每一步 ACK <b>硬门控 code=="1"</b>，
     * 不满足立即终止并给出人话原因（不再像旧协议那样宽松放行）。
     */
    private static void runPushOnLink(Link link, String host, File file,
                                      OtaSocketPusher.PushOptions opt,
                                      OtaSocketPusher.Callback cb) throws Exception {
        long sent = 0;
        OtaSocketPusher.PkgInfo info = preflight(file, opt, cb);
        if (info == null) {
            cb.onDone(false, "包体检未通过，未发送任何数据");
            return;
        }
        // m03003：单 BIN 包直推 10950 —— 车机收到后固定 unzip 到
        // /media/flash/userdata/，所以先把裸 GEMINI_PACK.BIN 包成官方同款
        // 「单条目 GEMINI_PACK.BIN」zip 再推（官方 1.6.0 包即此形状）。
        File pushFile = file;
        if (OtaPackVerify.isRawPack(file)) {
            pushFile = wrapPackAsZip(file, cb);
        }
        long size = pushFile.length();
        String digest = pushFile == file ? info.zipMd5 : md5Of(pushFile);
        if (pushFile != file) {
            cb.onLog("  推送体 : 裸 BIN 已包成官方同款单条目 zip（" + size + " 字节）");
        }
        cb.onLog("  落盘名 : update.zip（车机写死 /media/flash/userdata/update.zip）");
        cb.onLog("  块长   : " + CHUNK + "（共 " + ((size + CHUNK - 1) / CHUNK) + " 帧，官方实证值）");

        // ① 复位（cmd7，软门控）：清上一场会话残留的 otaStarted/verify 标志
        softReset(link, cb);

        // ② 版本协商（硬门控）：车型/当前版本/VIN + 降级基准
        OtaSocketPusher.VehicleInfo car = new OtaSocketPusher.VehicleInfo();
        if (!negotiateInto(link, host, cb, car)) {
            cb.onDone(false, "版本协商未通过，未推送数据。10950 连上了但车机不回版本 ——"
                    + "多为固件太旧（AE5i 1.01.15 旧协议家族）或连接被拆。");
            return;
        }
        // ★ AE7 车型门不再在客户端预判（2026-11-25 车主指示）：1.00.48/1.00.61 固件
        //   内置 checkUpgradeRequirements 自己比对项目码与 vehicleType，START code=2
        //   由下方 gatedStep 按人话提示；自制包安全性由包体检 ⑦ 的母包血缘把关。
        int target = info.targetSw > 0 ? info.targetSw : TARGET_SW;
        if (car.isNewerThan(target) && !opt.allowDowngrade) {
            cb.onLog("✖ 车机版本 SW." + car.sw + " 已高于包内目标 v" + target + " —— 降级推送，已拒绝。");
            cb.onDone(false, "拒绝降级：车机 v" + car.sw + " > 包目标 v" + target
                    + "（确认要降级请打开「允许降级推送」再试）");
            return;
        }
        if (car.isNewerThan(target)) {
            cb.onLog("⚠ 已显式允许降级：车机 v" + car.sw + " → 包目标 v" + target
                    + (info.packVersion.isEmpty() ? "" : "（" + info.packVersion + "）"));
        }

        // ③ START（硬门控 code=="1"）：车机 fopen /media/flash/userdata/update.zip
        String vehicleType = car.vehicleType != null ? car.vehicleType : "AE5I";
        String version = info.packVersion.isEmpty() ? "1.0.1" : info.packVersion;
        byte[] startPayload = json(new JSONObject()
                .put("fileName", "update.zip")
                .put("fileSize", size)
                .put("md5", digest)
                .put("vehicleType", vehicleType)
                .put("version", version));
        if (!gatedStep(link, CMD_START, startPayload, CHAN_CTRL, "OTA 启动", 8000, cb)) {
            return;
        }

        // ④ 进度（cmd6，DATA 通道）：官方在 START ACK 后、PREPARE 前发一次 {"progress":"0"}
        stepPlain(link, CMD_PROGRESS, json(new JSONObject().put("progress", "0")),
                CHAN_DATA, "下载进度", 1500, cb);

        // ⑤ PREPARE（空载荷，硬门控）
        if (!gatedStep(link, CMD_PREPARE, EMPTY, CHAN_CTRL, "准备传输", 8000, cb)) {
            return;
        }

        // ⑥ DATA ×N（64KiB/帧，DATA 通道）
        cb.onLog("→ 传输数据 …");
        InputStream in = new FileInputStream(pushFile);
        try {
            byte[] buf = new byte[CHUNK];
            int last = 0;
            long t0 = System.currentTimeMillis();
            long sinceDrain = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                byte[] payload = new byte[n];
                System.arraycopy(buf, 0, payload, 0, n);
                link.send(CMD_DATA, payload, CHAN_DATA);
                sent += n;
                sinceDrain += n;
                if (sinceDrain >= DRAIN_EVERY_BYTES) {
                    link.readQuick();
                    sinceDrain = 0;
                }
                int pct = (int) (sent * 100 / size);
                if (pct >= last + 5) {
                    last = pct;
                    double dt = Math.max(System.currentTimeMillis() - t0, 1) / 1000.0;
                    cb.onProgress(pct, sent, size);
                    safeLog(cb, "   %3d%%  %d/%d  %.2f MB/s  ETA %ds",
                            pct, sent, size, sent / dt / 1048576.0,
                            (long) ((size - sent) / Math.max(sent / dt, 1)));
                }
            }
            link.s.getOutputStream().flush();
            safeLog(cb, "   100%%  %d/%d  用时 %.0fs", sent, size,
                    (System.currentTimeMillis() - t0) / 1000.0);
        } finally {
            closeQuietly(in);
        }
        if (sent != size) {
            cb.onDone(false, "实际发出 " + sent + " ≠ 文件 " + size
                    + " 字节。不要续传（长度不符车机会拒收尾），整包重推。");
            return;
        }

        // ⑦ END（空载荷，硬门控）—— 车机随即开始 md5 + unzip + verify（~71s），进度条 50% 拐点
        if (!gatedStep(link, CMD_END, EMPTY, CHAN_CTRL, "结束传输", 20000, cb)) {
            return;
        }

        // ⑧ 心跳守候：1Hz cmdFF 空帧直到车机 cmd4 校验请求
        boolean acked = heartbeatUntilVerify(link, cb, opt);

        String verdict;
        if (!opt.autoFlash) {
            verdict = "包已完整送到车机（/media/flash/userdata/update.zip）并收到校验请求，"
                    + "但「传完自动触发刷写」是关的 → 未回 ack，车机停在等确认，不会进 U-Boot。"
                    + "确认要刷时打开开关再推一次（或用旧通道补 ack）。";
        } else {
            verdict = acked
                    ? "已回校验确认（空载荷 0x80000004）—— 车机 VerifyChecksum 后进入 U-Boot 刷写。"
                    + "接下来丢 P2P / 10950 CLOSED / 中控全黑都属正常，勿反复上电。"
                    : "未收到车机的校验请求（cmd4），未触发刷写。检查电量/档位/车速条件。";
        }
        cb.onDone(opt.autoFlash ? acked : true,
                String.format("已发出 %d 字节 / %d 帧（官方协议）。%s",
                        sent, (size + CHUNK - 1) / CHUNK, verdict));
    }

    // ============================================================ 协议步骤

    private static final byte[] EMPTY = new byte[0];

    /**
     * cmd7 复位（软门控）。车端 otaCancelOtaReqMessage：清 otaStarted/verify 标志、
     * 停校验与自动关机定时器、回 0x80000007 {"code":n}。无回包也继续 ——
     * 官方失败日志里有此帧，成功日志未录到（hook 时机），不作为门控。
     */
    private static void softReset(Link link, OtaSocketPusher.Callback cb) {
        cb.onLog(String.format("→ 复位  cmd=0x%08X（清上一场会话残留状态）", CMD_RESET));
        try {
            link.send(CMD_RESET, EMPTY, CHAN_CTRL);
        } catch (Exception e) {
            cb.onLog("   ! 复位帧发送失败：" + e + "（继续，不作为门控）");
            return;
        }
        for (Rx r : link.read(2000)) {
            cb.onLog(String.format("   ← cmd=0x%08X len=%d%s", r.cmd, r.payload.length, r.text()));
            if (r.cmd == (CMD_RESET | RSP_SUFFIX)) {
                cb.onLog("   ✔ 车机已复位（ACK " + r.text().trim() + "）");
            }
        }
    }

    /** 版本协商 + 打印 + 填 VehicleInfo（复用旧推送器的探测结果类）。 */
    private static boolean negotiateInto(Link link, String host, OtaSocketPusher.Callback cb,
                                         OtaSocketPusher.VehicleInfo out) {
        List<Rx> got;
        try {
            cb.onLog(String.format("→ 版本协商  cmd=0x%08X", CMD_VERSION));
            link.send(CMD_VERSION, json(new JSONObject()
                    .put("versionCode", 1)
                    .put("SP_CONFIG_MODEL_GEMINI_PROJECT_CODE", host)), CHAN_CTRL);
            got = link.read(3000);
        } catch (Exception e) {
            cb.onLog("   ! 版本协商发送失败：" + e);
            return false;
        }
        boolean ok = false;
        for (Rx r : got) {
            cb.onLog(String.format("   ← cmd=0x%08X len=%d%s", r.cmd, r.payload.length, r.text()));
            if (r.cmd == (CMD_VERSION | RSP_SUFFIX)) {
                out.host = host;
                out.applyVersion(r.json());
                ok = true;
            }
        }
        if (!ok) {
            cb.onLog("   ✖ 没收到 0x80000011 版本回包 —— 车机不在新协议 OTA 状态。");
            cb.onLog("     · 确认 P2P 组已建立、仪表是组主（192.168.0.1）");
            cb.onLog("     · 仍无回包可改走同级 10086 通道（OTA Update 窗口 + p2pTool，同一等级的路径）");
            return false;
        }
        if (out.code != null && !out.code.isEmpty() && !"1".equals(out.code)) {
            cb.onLog("   ✖ 车机版本回包 code=" + out.code + "（期望 1）—— 拒绝继续");
            return false;
        }
        cb.onLog("   ✔ 车型 " + out.vehicleType + " / 版本 " + out.versionCode
                + " / VIN " + (out.vin == null || out.vin.isEmpty() ? "—" : out.vin));
        return true;
    }

    /**
     * 硬门控步骤：发一帧、等 ACK（cmd = REQ|0x80000000）且 code=="1"。
     * 车机每步 ACK 会<b>重复两帧</b>（docs/108 实证），读到第一帧即判定，
     * 第二帧仅打印。code≠1 给出人话原因并终止。
     *
     * @return true=通过；false=已通过 cb 告知原因并应终止
     */
    private static boolean gatedStep(Link link, int cmd, byte[] payload, int chan,
                                     String label, int waitMs, OtaSocketPusher.Callback cb) {
        int expect = cmd | RSP_SUFFIX;
        cb.onLog(String.format("→ %s  cmd=0x%08X  %d B%s", label, cmd, payload.length,
                payload.length > 0 && payload[0] == '{' ? "  " + new String(payload) : ""));
        try {
            link.send(cmd, payload, chan);
        } catch (Exception e) {
            cb.onLog("   ! 发送失败：" + e);
            cb.onDone(false, label + "：发送失败（" + e + "）");
            return false;
        }
        long deadline = System.currentTimeMillis() + waitMs;
        JSONObject first = null;
        int dup = 0;
        while (System.currentTimeMillis() < deadline) {
            for (Rx r : link.read(1500)) {
                if (r.cmd != expect) {
                    cb.onLog(String.format("   ← cmd=0x%08X len=%d%s",
                            r.cmd, r.payload.length, r.text()));
                    continue;
                }
                if (first == null) {
                    first = r.json();
                    cb.onLog(String.format("   ← ACK cmd=0x%08X len=%d%s",
                            r.cmd, r.payload.length, r.text()));
                } else {
                    dup++;
                }
            }
            if (first != null) {
                break;
            }
        }
        if (first == null) {
            cb.onDone(false, label + "：超时未收到车机 ACK（cmd=0x" + Integer.toHexString(expect)
                    + "）。连接可能已被拆，或车机不在 OTA 状态。");
            return false;
        }
        String code = first.optString("code", "");
        if (dup > 0) {
            cb.onLog("   （重复 ACK ×" + dup + "，官方固件每步两帧，已忽略）");
        }
        if (!"1".equals(code)) {
            cb.onLog("   ✖ " + label + " 被拒：code=" + code + " —— " + startCodeMeaning(code));
            cb.onDone(false, label + "被车机拒绝（code=" + code + "）："
                    + startCodeMeaning(code));
            return false;
        }
        cb.onLog("   ✔ " + label + " 通过（code=1）");
        return true;
    }

    /** 宽松步骤（cmd6 进度等）：发一帧、把回包打出来，不门控。 */
    private static void stepPlain(Link link, int cmd, byte[] payload, int chan,
                                  String label, int waitMs, OtaSocketPusher.Callback cb) {
        cb.onLog(String.format("→ %s  cmd=0x%08X  %d B%s", label, cmd, payload.length,
                payload.length > 0 && payload[0] == '{' ? "  " + new String(payload) : ""));
        try {
            link.send(cmd, payload, chan);
        } catch (Exception e) {
            cb.onLog("   ! 发送失败：" + e + "（不门控，继续）");
            return;
        }
        for (Rx r : link.read(waitMs)) {
            cb.onLog(String.format("   ← cmd=0x%08X len=%d%s", r.cmd, r.payload.length, r.text()));
        }
    }

    /**
     * END ACK 之后的<b>心跳守候</b>：1Hz 发 cmdFF 空帧，直到车机 cmd4 校验请求
     * （0x10000004 {"code":"1"}）。官方 104MB 包此窗口 ~71s（车机 md5+unzip+verify）。
     *
     * <p>cmd4 到达后：autoFlash 开 → 回<b>空载荷</b> 0x80000004（车端只置
     * this[0xb2]=1，载荷任意）→ 返回 true；关 → 不回，返回 false。
     * cmd4 code≠1（5=非P档 6=有车速 7=电量&lt;20）→ 不回，打印原因。</p>
     */
    private static boolean heartbeatUntilVerify(Link link, OtaSocketPusher.Callback cb,
                                                OtaSocketPusher.PushOptions opt) {
        long timeoutMs = opt.verifyWindowMs > 0 ? opt.verifyWindowMs : VERIFY_WINDOW_MS;
        cb.onLog("→ 50% 拐点：车机开始 md5+解压+校验（官方 104MB 实测 ~71s），"
                + "1Hz 心跳保活等待校验请求（最多 " + timeoutMs / 1000 + "s）…");
        long deadline = System.currentTimeMillis() + timeoutMs;
        long t0 = System.currentTimeMillis();
        long lastPhase = 0;
        int beats = 0;
        boolean sawVerify = false;
        while (System.currentTimeMillis() < deadline) {
            if (link.isDead()) {
                cb.onLog("   ! 连接已断（未收到校验请求）—— 车机可能已重启或网络被拆。");
                break;
            }
            try {
                link.send(CMD_HEARTBEAT, EMPTY, CHAN_CTRL);
                beats++;
            } catch (Exception e) {
                cb.onLog("   ! 心跳发送失败：" + e);
                break;
            }
            for (Rx r : link.read((int) HEARTBEAT_MS)) {
                cb.onLog(String.format("   ← cmd=0x%08X len=%d%s",
                        r.cmd, r.payload.length, r.text()));
                if (r.cmd != CMD_OTA_VERIFY) {
                    continue;
                }
                sawVerify = true;
                JSONObject o = r.json();
                String code = o == null ? "" : o.optString("code", "");
                if (!"1".equals(code)) {
                    cb.onLog("   ✖ 校验请求 code=" + code + " —— " + verifyCodeMeaning(code)
                            + "。不回 ack。");
                    return false;
                }
                if (!opt.autoFlash) {
                    cb.onLog("   ★ 收到校验请求（code=1），但「传完自动触发刷写」是关的 → 不回 ack");
                    cb.onLog("     包已完整落盘；车机会停在等确认，不进 U-Boot。");
                    return false;
                }
                try {
                    link.send(CMD_OTA_VERIFY_ACK, EMPTY, CHAN_CTRL);
                    cb.onLog(String.format("   ★ 收到校验请求，回空载荷 ack cmd=0x%08X"
                            + " → 车机 VerifyChecksum → U-Boot 刷写", CMD_OTA_VERIFY_ACK));
                } catch (Exception e) {
                    cb.onLog("   ! ack 发送失败：" + e);
                    return false;
                }
                // ack 后车机不再回包；再听一小会儿把重复的 cmd4 打出来
                for (Rx r2 : link.read(1500)) {
                    cb.onLog(String.format("   ← cmd=0x%08X len=%d%s",
                            r2.cmd, r2.payload.length, r2.text()));
                }
                cb.onLog(String.format("   心跳共 %d 次 / %.0fs，已回 ack —— 等车机重启刷写",
                        beats, (System.currentTimeMillis() - t0) / 1000.0));
                return true;
            }
            long now = System.currentTimeMillis();
            if (now - lastPhase > 15000) {
                lastPhase = now;
                cb.onProgress(-1, 0, 0);
                safeLog(cb, "   校验等待中… %ds / %ds（心跳 %d 次）",
                        (now - t0) / 1000, timeoutMs / 1000, beats);
            }
        }
        if (!sawVerify) {
            cb.onLog("   ⚠ 未等到车机的校验请求（cmd4）。检查电量≥20%、P档、静止。");
        }
        return false;
    }

    /** START/PREPARE/END 的拒绝码 → 人话（Ghidra checkUpgradeRequirements）。 */
    private static String startCodeMeaning(String code) {
        if ("2".equals(code)) return "车型/项目码不符（START vehicleType ≠ 车机项目码）";
        if ("3".equals(code)) return "车不在 P 档";
        if ("4".equals(code)) return "车有车速（阈值 11）";
        if ("5".equals(code)) return "电量 < 20%";
        return "未知拒绝码 " + code;
    }

    /** cmd4 的拒绝码 → 人话（Ghidra checkOtaVerifyRequirements）。 */
    private static String verifyCodeMeaning(String code) {
        if ("5".equals(code)) return "车不在 P 档";
        if ("6".equals(code)) return "车有车速";
        if ("7".equals(code)) return "电量 < 20%";
        return "未知拒绝码 " + code;
    }

    // ============================================================ 包自检（与旧推送器同门槛）

    private static OtaSocketPusher.PkgInfo preflight(File file,
                                                     OtaSocketPusher.PushOptions opt,
                                                     OtaSocketPusher.Callback cb) {
        if (file == null || !file.isFile()) {
            cb.onLog("✖ 找不到包");
            return null;
        }
        long size = file.length();
        cb.onLog("=== 推送前自检（六项检查，与 U-Boot 同一套）===");
        cb.onLog("  包     : " + file.getAbsolutePath());
        cb.onLog("  大小   : " + size + " 字节");
        if (size < 1024) {
            cb.onLog("  ✖ 体积异常小，未推送");
            return null;
        }
        OtaSocketPusher.PkgInfo info = opt.pkg;
        if (info == null || !info.zipMd5.equals(md5Of(file))) {
            cb.onLog("  算 MD5 并跑六项检查（约 30~90 秒）…");
            info = OtaSocketPusher.inspectPackage(file, new OtaPackVerify.Progress() {
                @Override
                public void onStage(String line) {
                    cb.onLog("  " + line);
                }
            });
        }
        if (info == null || info.verify == null) {
            cb.onLog("  ✖ " + (info == null ? "自检未完成" : info.note) + " —— 拒绝推送");
            return null;
        }
        for (OtaPackVerify.Check c : info.verify.checks) {
            cb.onLog(c.line());
        }
        for (String n : info.verify.notes) {
            cb.onLog("  " + n);
        }
        if (!info.matchedBaseline.isEmpty()) {
            cb.onLog("  参考   : 内层与 " + info.matchedBaseline);
        }
        cb.onLog("  判定   : " + info.gradeLabel());
        if (!info.pushable()) {
            cb.onLog("  ✖ " + info.note);
            cb.onLog("  ✖ 拒绝推送（未发送任何数据）。先修包，别拿仪表试。");
            return null;
        }
        if (!info.zipMd5.equals(md5Of(file))) {
            cb.onLog("  ✖ 自检后包内容变化，拒绝推送");
            return null;
        }
        return info;
    }

    // ============================================================ 链路（官方帧：首字节 0x01）

    /**
     * 一条 socket 链路 + 持久接收缓冲（半帧跨 TCP 段不丢）。
     * 与旧 OtaSocketPusher.Link 的唯一差异：send 出的帧首字节 = 0x01。
     */
    private static final class Link {
        final Socket s;
        final ByteArrayOutputStream rx = new ByteArrayOutputStream();

        private Link(Socket s) {
            this.s = s;
        }

        static Link connect(String host, String srcIp, int timeoutMs) throws Exception {
            Socket s = new Socket();
            if (srcIp != null) {
                s.bind(new InetSocketAddress(srcIp, 0));
            }
            s.connect(new InetSocketAddress(host, CAR_PORT), timeoutMs);
            try {
                s.setTcpNoDelay(true);
                s.setSendBufferSize(1 << 20);
                s.setReceiveBufferSize(1 << 20);
            } catch (Exception ignored) {
            }
            return new Link(s);
        }

        void send(int cmd, byte[] payload, int chan) throws Exception {
            s.getOutputStream().write(frame(cmd, payload, chan));
            s.getOutputStream().flush();
        }

        List<Rx> read(int waitMs) {
            List<Rx> out = new ArrayList<>();
            long end = System.currentTimeMillis() + waitMs;
            byte[] buf = new byte[65536];
            try {
                s.setSoTimeout(300);
            } catch (Exception ignored) {
            }
            while (System.currentTimeMillis() < end) {
                int n;
                try {
                    n = s.getInputStream().read(buf);
                } catch (SocketTimeoutException e) {
                    if (!out.isEmpty()) {
                        break;
                    }
                    continue;
                } catch (Exception e) {
                    break;
                }
                if (n <= 0) {
                    break;
                }
                rx.write(buf, 0, n);
                drainRxInto(out);
                if (!out.isEmpty()) {
                    break;
                }
            }
            drainRxInto(out);
            return out;
        }

        void readQuick() {
            try {
                s.setSoTimeout(1);
            } catch (Exception ignored) {
                return;
            }
            byte[] buf = new byte[16384];
            try {
                int n = s.getInputStream().read(buf);
                if (n > 0) {
                    rx.write(buf, 0, n);
                }
            } catch (Exception ignored) {
            }
        }

        void drainRxInto(List<Rx> out) {
            byte[] all = rx.toByteArray();
            int off = 0;
            while (all.length - off >= 10) {
                int cmd = ((all[off + 2] & 0xFF) << 24) | ((all[off + 3] & 0xFF) << 16)
                        | ((all[off + 4] & 0xFF) << 8) | (all[off + 5] & 0xFF);
                int len = ((all[off + 6] & 0xFF) << 24) | ((all[off + 7] & 0xFF) << 16)
                        | ((all[off + 8] & 0xFF) << 8) | (all[off + 9] & 0xFF);
                if (len < 0 || all.length - off - 10 < len) {
                    break;
                }
                byte[] p = new byte[len];
                System.arraycopy(all, off + 10, p, 0, len);
                out.add(new Rx(cmd, p));
                off += 10 + len;
            }
            if (off > 0) {
                byte[] rest = new byte[all.length - off];
                System.arraycopy(all, off, rest, 0, rest.length);
                rx.reset();
                rx.write(rest, 0, rest.length);
            }
        }

        boolean isDead() {
            return s.isClosed() || s.isInputShutdown() || !s.isConnected();
        }

        void close() {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 收到的一帧。 */
    private static final class Rx {
        final int cmd;
        final byte[] payload;

        Rx(int cmd, byte[] payload) {
            this.cmd = cmd;
            this.payload = payload;
        }

        String text() {
            if (payload == null || payload.length == 0) {
                return "";
            }
            if (payload[0] == '{') {
                return "  " + new String(payload);
            }
            return "  [" + new String(payload).replaceAll("[^\\x20-\\x7e]", ".") + "]";
        }

        JSONObject json() {
            if (payload == null || payload.length == 0 || payload[0] != '{') {
                return null;
            }
            try {
                return new JSONObject(new String(payload));
            } catch (Exception e) {
                return null;
            }
        }
    }

    /** 官方帧：[0]=0x01，[1]=通道，[2..5]=cmd BE，[6..9]=载荷长度 BE。 */
    private static byte[] frame(int cmd, byte[] payload, int chan) {
        byte[] f = new byte[10 + payload.length];
        f[0] = 0x01;
        f[1] = (byte) chan;
        f[2] = (byte) (cmd >>> 24);
        f[3] = (byte) (cmd >>> 16);
        f[4] = (byte) (cmd >>> 8);
        f[5] = (byte) cmd;
        f[6] = (byte) (payload.length >>> 24);
        f[7] = (byte) (payload.length >>> 16);
        f[8] = (byte) (payload.length >>> 8);
        f[9] = (byte) payload.length;
        System.arraycopy(payload, 0, f, 10, payload.length);
        return f;
    }

    private static byte[] json(JSONObject o) {
        return o.toString().getBytes();
    }

    // ============================================================ 工具

    private static String[] carHostCandidates() {
        Set<String> set = new LinkedHashSet<>();
        String r = OtaSocketPusher.carHost();
        if (r != null && !r.isEmpty()) {
            set.add(r);
        }
        for (String h : CAR_HOSTS) {
            set.add(h);
        }
        return set.toArray(new String[0]);
    }

    private static String carHostFirst() {
        String r = OtaSocketPusher.carHost();
        return (r == null || r.isEmpty()) ? CAR_IP : r;
    }

    /** 找与指定车机地址同 /24 的活动本机地址（p2p 优先）。 */
    private static String localIpForHost(String host) {
        if (host == null) return null;
        int dot = host.lastIndexOf('.');
        if (dot < 0) return null;
        String prefix = host.substring(0, dot + 1);
        String fallback = null;
        try {
            java.util.Enumeration<java.net.NetworkInterface> en =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    String ip = addrs.nextElement().getHostAddress();
                    if (ip != null && ip.startsWith(prefix) && ip.indexOf('%') < 0) {
                        if (ni.getName().startsWith("p2p")) return ip;
                        if (fallback == null) fallback = ip;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static String summarizeConnectError(Exception e) {
        String message = e == null ? "" : e.getMessage();
        if (message != null && message.contains("Connection refused")) {
            return "ECONNREFUSED";
        }
        if (message != null && (message.contains("timed out") || message.contains("timeout"))) {
            return "连接超时";
        }
        if (message != null && message.contains("No route to host")) {
            return "无路由";
        }
        return e == null ? "连接失败" : e.getClass().getSimpleName();
    }

    /**
     * m03003：推送体定形 —— 裸 {@code GEMINI_PACK.BIN} 包成官方同款「单条目 zip」，
     * 否则原样返回。放在<b>守候/连车之前</b>做：连上 10950 后零打包等待。
     */
    private static File preparePushFile(File file, OtaSocketPusher.Callback cb) throws Exception {
        if (!OtaPackVerify.isRawPack(file)) {
            return file;
        }
        return wrapPackAsZip(file, cb);
    }

    /**
     * m03003：把裸 {@code GEMINI_PACK.BIN} 包成官方同款「单条目 zip」。
     *
     * <p>车端 unZIPPackage 写死 {@code unzip … update.zip … /media/flash/userdata/}，
     * 所以 10950 通道必须送 zip 容器；官方 1.6.0 包就是「单条目 GEMINI_PACK.BIN」
     * 的 deflate 压缩（104.7MB zip ↔ 126.4MB BIN 实证）。产物写在源文件同目录
     * {@code <名>.ota.zip}，1 MiB 缓冲流式拷贝，失败直接终止本次推送。</p>
     */
    private static File wrapPackAsZip(File bin, OtaSocketPusher.Callback cb) throws Exception {
        File out = new File(bin.getParentFile(), bin.getName() + ".ota.zip");
        InputStream in = new FileInputStream(bin);
        try {
            OutputStream fos = new FileOutputStream(out);
            try {
                ZipOutputStream zos = new ZipOutputStream(fos);
                try {
                    ZipEntry entry = new ZipEntry("GEMINI_PACK.BIN");
                    entry.setSize(bin.length());
                    zos.putNextEntry(entry);
                    byte[] buf = new byte[1 << 20];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        zos.write(buf, 0, n);
                    }
                    zos.closeEntry();
                    zos.finish();
                } finally {
                    closeQuietly(zos);
                }
            } finally {
                closeQuietly(fos);
            }
        } finally {
            closeQuietly(in);
        }
        safeLog(cb, "  打包   : %s（单条目 GEMINI_PACK.BIN，deflate）→ %d 字节",
                out.getName(), out.length());
        return out;
    }

    private static String md5Of(File f) {
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "md5fail:" + e;
        } finally {
            closeQuietly(in);
        }
    }

    private static void safeLog(OtaSocketPusher.Callback cb, String fmt, Object... args) {
        try {
            cb.onLog(String.format(fmt, args));
        } catch (Exception e) {
            try {
                cb.onLog(fmt + "（日志格式化出错：" + e + "）");
            } catch (Exception ignored) {
            }
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }
}
