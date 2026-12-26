package com.github.speedhunter.diag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * AE7 OBD2 CAN1（500 kbps）直读辅助工具（纯 Java，零 Android 依赖，可主机自检）。
 *
 * <p>功能边界：严格只读（被动嗅探 + UDS 0x10 / 0x22 / 0x19 / 0x3E 探活），不构造任何
 * 0x2E / 0x31 写或刷写帧。物理上仅覆盖车端 OBD2 Pin 6/14 的整车 CAN1；FB70 CAN2
 * （CCP 0x100/0x101）未引到 OBD2 口。</p>
 */
public final class CanBusProbe {
    private CanBusProbe() {}

    /** 只读 probe 常用 AE7 ECU 地址预设。 */
    public enum EcuPreset {
        FB70(ZeehoRs485Ops.CAN_FB70_TX_ID, ZeehoRs485Ops.CAN_FB70_RX_ID, "FB70 控制器"),
        DASH(ZeehoRs485Ops.CAN_TX_ID, ZeehoRs485Ops.CAN_RX_ID, "DASH 仪表"),
        ABS(ZeehoRs485Ops.CAN_ABS_TX_ID, ZeehoRs485Ops.CAN_ABS_RX_ID, "ABS 模块");

        public final int txId;
        public final int rxId;
        public final String label;

        EcuPreset(int txId, int rxId, String label) {
            this.txId = txId;
            this.rxId = rxId;
            this.label = label;
        }

        public String displayText() {
            return String.format(Locale.US, "%s (0x%03X/0x%03X)", label, txId, rxId);
        }
    }

    /** 常用只读 DID 列表（仅 SID 0x22 ReadDataByIdentifier）。 */
    public static final int[] SAFE_READ_DIDS = {
            0xF190, // VIN
            0xF193, // 硬件版本
            0xF195, // 软件版本
            0xF187, // 部件号
            0xF18A, // 供应商
            0x0309, // 里程
    };

    /** 单 ID 轮询嗅探模式下的 AE7 常见广播 / 诊断应答 ID。 */
    public static final int[] COMMON_SNIFF_IDS = {
            0x106, 0x107, 0x301, 0x794, 0x7A1, 0x7E9,
    };

    /** 解析后的单帧 CAN 数据。 */
    public static final class CanFrame {
        public final long tsMs;
        public final int canId;
        public final int dlc;
        public final byte[] data;

        public CanFrame(long tsMs, int canId, int dlc, byte[] data) {
            this.tsMs = tsMs;
            this.canId = canId;
            this.dlc = dlc;
            this.data = data;
        }

        public String toJsonl() {
            return String.format(Locale.US,
                    "{\"ts\":%d,\"id\":\"0x%03X\",\"dlc\":%d,\"data\":\"%s\"}",
                    tsMs, canId, dlc, Hex.format(data).replace(" ", ""));
        }
    }

    /** 按 ID 聚合的实时统计条目。 */
    public static final class IdEntry {
        public final int canId;
        public long count;
        public long firstTsMs;
        public long lastTsMs;
        public byte[] lastData;

        IdEntry(int canId, long tsMs, byte[] data) {
            this.canId = canId;
            this.firstTsMs = tsMs;
            this.lastTsMs = tsMs;
            this.lastData = Arrays.copyOf(data, data.length);
            this.count = 1;
        }

        void update(long tsMs, byte[] data) {
            this.count++;
            this.lastTsMs = tsMs;
            this.lastData = Arrays.copyOf(data, data.length);
        }
    }

    /** 线程安全的被动嗅探统计表（独立于 DiagFragment 256 槽 UDS 缓冲）。 */
    public static final class SniffStats {
        private final LinkedHashMap<Integer, IdEntry> byId = new LinkedHashMap<>();
        private long startTsMs;
        private long lastTsMs;
        private long totalFrames;

        public synchronized void reset(long nowMs) {
            byId.clear();
            startTsMs = nowMs;
            lastTsMs = nowMs;
            totalFrames = 0;
        }

        public synchronized void record(CanFrame f) {
            if (startTsMs == 0) startTsMs = f.tsMs;
            lastTsMs = f.tsMs;
            totalFrames++;
            IdEntry entry = byId.get(f.canId);
            if (entry == null) {
                byId.put(f.canId, new IdEntry(f.canId, f.tsMs, f.data));
            } else {
                entry.update(f.tsMs, f.data);
            }
        }

        public synchronized long totalFrames() {
            return totalFrames;
        }

        public synchronized int uniqueIds() {
            return byId.size();
        }

        public synchronized double frameRateHz() {
            long spanMs = Math.max(100L, lastTsMs - startTsMs);
            return totalFrames * 1000.0 / spanMs;
        }

        public synchronized String formatSummary(int maxRows) {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(Locale.US, "总帧 %d · ID 数 %d · ≈%.1f 帧/秒\n",
                    totalFrames, byId.size(), frameRateHz()));
            if (byId.isEmpty()) {
                sb.append("（暂未收到 CAN 帧）");
                return sb.toString();
            }
            List<IdEntry> entries = new ArrayList<>(byId.values());
            entries.sort((a, b) -> Integer.compare(a.canId, b.canId));
            int shown = 0;
            for (IdEntry e : entries) {
                if (shown >= maxRows) {
                    sb.append("… 其余 ").append(entries.size() - shown).append(" 个 ID\n");
                    break;
                }
                sb.append(String.format(Locale.US, "0x%03X  ×%-5d  %s\n",
                        e.canId, e.count, Hex.format(e.lastData)));
                shown++;
            }
            return sb.toString().trim();
        }
    }

    /** 在 L3 数据帧中定位指定 CAN RX ID 的数据起始偏移（紧跟 [idHi idLo 08] 后）。 */
    public static int canRxOffset(byte[] d, int rxId) {
        if (d == null) return -1;
        int hi = (rxId >> 8) & 0xFF;
        int lo = rxId & 0xFF;
        for (int j = 0; j + 3 <= d.length; j++) {
            if ((d[j] & 0xFF) == hi && (d[j + 1] & 0xFF) == lo && (d[j + 2] & 0xFF) == 0x08) {
                return j + 3;
            }
        }
        return -1;
    }

    /**
     * 从 ZSCAN L3 RX 载荷提取 CAN 帧。
     * <ul>
     *   <li>{@code expectedRxId >= 0}：精确匹配 {@code [idHi idLo 08][8B data]}（零误判）；</li>
     *   <li>{@code expectedRxId < 0}：全通嗅探模式，匹配 11 位有效 ID（{@code 0x001..0x7FF}）且 {@code dlc == 8}。</li>
     * </ul>
     */
    public static List<CanFrame> extractCanFrames(byte[] l3Data, int expectedRxId, long tsMs) {
        List<CanFrame> out = new ArrayList<>();
        if (l3Data == null || l3Data.length < 11) return out;
        int j = 0;
        // 跳过 ZSCAN 常见的 3 字节通道前缀（01 00 xx），避免前缀字节误触发
        if ((l3Data[0] & 0xFF) == 0x01 && (l3Data[1] & 0xFF) == 0x00 && l3Data.length >= 14) {
            j = 3;
        }
        while (j + 11 <= l3Data.length) {
            int hi = l3Data[j] & 0xFF;
            int lo = l3Data[j + 1] & 0xFF;
            int dlc = l3Data[j + 2] & 0xFF;
            int id = (hi << 8) | lo;
            boolean match;
            if (expectedRxId >= 0) {
                match = (id == expectedRxId && dlc == 0x08);
            } else {
                match = (hi <= 0x07 && id > 0x000 && id <= 0x7FF && dlc == 0x08);
            }
            if (match) {
                byte[] payload = Arrays.copyOfRange(l3Data, j + 3, j + 11);
                out.add(new CanFrame(tsMs, id, dlc, payload));
                j += 11;
            } else {
                j++;
            }
        }
        return out;
    }

    /** 62 <didHi> <didLo> ... 转可读摘要。 */
    public static String formatDidResult(int did, byte[] resp) {
        String id = String.format(Locale.US, "0x%04X", did);
        if (resp == null || resp.length == 0) return id + " 无应答";
        if ((resp[0] & 0xFF) == 0x7F && resp.length >= 3) {
            return id + " 否定 " + formatNrc(resp);
        }
        if ((resp[0] & 0xFF) != 0x62 || resp.length < 3) {
            return id + " " + Hex.format(resp);
        }
        if (did == 0x0309 && resp.length >= 6) {
            int raw = ((resp[3] & 0xFF) << 16) | ((resp[4] & 0xFF) << 8) | (resp[5] & 0xFF);
            return String.format(Locale.US, "%s %.1f km (%s)", id, raw / 10.0, Hex.format(Arrays.copyOfRange(resp, 3, resp.length)));
        }
        byte[] val = Arrays.copyOfRange(resp, 3, resp.length);
        String asc = asciiPrintable(val);
        if (asc != null && asc.length() >= 3) {
            return id + " \"" + asc + "\" (" + Hex.format(val) + ")";
        }
        return id + " " + Hex.format(val);
    }

    public static String formatNrc(byte[] r) {
        if (r == null) return "无应答";
        if (r.length < 3 || (r[0] & 0xFF) != 0x7F) return Hex.format(r);
        int sid = r[1] & 0xFF;
        int code = r[2] & 0xFF;
        String desc;
        switch (code) {
            case 0x11: desc = "0x11 服务不支持"; break;
            case 0x12: desc = "0x12 子功能不支持"; break;
            case 0x13: desc = "0x13 长度/格式错"; break;
            case 0x22: desc = "0x22 条件不满足"; break;
            case 0x31: desc = "0x31 请求超范围"; break;
            case 0x33: desc = "0x33 安全访问拒绝"; break;
            case 0x35: desc = "0x35 密钥无效"; break;
            case 0x36: desc = "0x36 超出尝试次数"; break;
            case 0x72: desc = "0x72 编程失败"; break;
            case 0x78: desc = "0x78 响应挂起"; break;
            default: desc = String.format(Locale.US, "0x%02X", code); break;
        }
        return String.format(Locale.US, "7F %02X %s", sid, desc);
    }

    private static String asciiPrintable(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            int ch = b & 0xFF;
            if (ch < 0x20 || ch > 0x7E) return null;
            sb.append((char) ch);
        }
        return sb.length() == 0 ? null : sb.toString();
    }
}
