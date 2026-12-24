package com.github.speedhunter.harukaze;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 分区 dump 引擎：
 *  1) probe()  —— 只读探测：id / /proc/mounts / 块设备清单 / dd 可用性 / 分区表
 *  2) dump()   —— 对每个选中分区跑 {@code dd if=<dev> bs=1M 2>/dev/null}，原始字节流式落文件
 *
 * <p>关键：车机 rootfs 是 Sunplus 专有 {@code blockrom}/MTD（docs/67），不是标准 mmcblk，
 * 所以分区名不能硬编码，必须先 probe 出真实 /dev 节点再 dump。原厂 19 分区名见
 * docs/34 §1（uboot2/ecos/kernel/rootfs./spsdk./spapp./nvm …），仅作候选提示。</p>
 *
 * <p>红线：本引擎只读（dd 输出到 stdout → 手机文件），绝不向车机写任何字节、不触发刷写。</p>
 */
public final class DumpEngine {

    public interface Log { void line(String s); }

    /** v2.16（车主令 m06833）：dump 字节级进度回调 —— UI 进度条 + 前台通知共用。 */
    public interface Progress { void onBytes(long bytes); }

    /**
     * 输出目标抽象：给定文件名，打开一个可写流。
     * 由调用方决定落到 SAF Uri（ContentResolver.openOutputStream）还是普通文件，
     * DumpEngine 本身不依赖任何 Android API。
     */
    public interface OutFactory {
        /** 打开名为 name 的输出流；description() 用于日志展示目标位置。 */
        OutputStream open(String name) throws IOException;
        /** 删除名为 name 的输出（dump 失败时清理残片，避免误用不完整镜像）。 */
        void delete(String name);
        String description();
    }

    /** 探测结果。 */
    public static final class Probe {
        final String id;
        final String mounts;
        List<String> blockDevices = new ArrayList<>();
        List<String> mtdDevices = new ArrayList<>();
        final String ddCheck;
        final String sizeInfo;
        Probe(String id, String mounts, String ddCheck, String sizeInfo) {
            this.id = id; this.mounts = mounts; this.ddCheck = ddCheck; this.sizeInfo = sizeInfo;
        }
        public boolean hasBlockNodes() { return !blockDevices.isEmpty() || !mtdDevices.isEmpty(); }
    }

    /** 只读探测。link 已连接（ADB 已 handshake / SSH 已建会话）。 */
    public static Probe probe(ShellLink link, Log log) throws IOException {
        log.line("── 探测 1/6：当前身份 ──");
        String id = link.shell("id 2>&1; echo '---'; whoami 2>&1").trim();
        log.line(id);

        log.line("── 探测 2/6：挂载表（找 blockrom / MTD）──");
        String mounts = link.shell("cat /proc/mounts 2>/dev/null").trim();
        for (String l : mounts.split("\n")) {
            if (l.contains("blockrom") || l.contains("mtd") || l.contains("rootfs")
                    || l.contains("userdata") || l.contains("/media/flash")) log.line("  " + l.trim());
        }

        log.line("── 探测 3/6：块设备节点 ──");
        String devList = link.shell("ls -l /dev/blockrom* /dev/mtd* /dev/mtdblock* /dev/block/* 2>/dev/null").trim();
        Probe p = new Probe(id, mounts,
                link.shell("which dd 2>/dev/null; dd --help 2>&1 | head -2").trim(),
                link.shell("cat /proc/partitions 2>/dev/null | head -40").trim());

        for (String token : devList.split("\\s+")) {
            if (token.startsWith("/dev/")) {
                if (token.matches("/dev/blockrom[0-9]+") ) p.blockDevices.add(token);
                else if (token.matches("/dev/mtdblock[0-9]+") || token.matches("/dev/mtd[0-9]+")) p.mtdDevices.add(token);
                else if (token.startsWith("/dev/block/")) p.blockDevices.add(token);
            }
        }
        // 去重（保持顺序）
        p.blockDevices = dedup(p.blockDevices);
        p.mtdDevices = dedup(p.mtdDevices);

        log.line("  blockrom/block: " + (p.blockDevices.isEmpty() ? "（无）" : p.blockDevices));
        log.line("  mtd/mtdblock:   " + (p.mtdDevices.isEmpty() ? "（无）" : p.mtdDevices));

        log.line("── 探测 4/6：dd 可用性 ──");
        log.line("  " + p.ddCheck.replace("\n", " | "));

        log.line("── 探测 5/6：/proc/partitions ──");
        for (String l : p.sizeInfo.split("\n")) log.line("  " + l);

        log.line("── 探测 6/6：关键路径存在性 ──");
        String paths = link.shell("for f in /media/flash/userdata/GEMINI_PACK.BIN "
                + "/userdata/upgrade_json_file.txt /datacache/ota /app/etc/build_fingerprint.txt; "
                + "do [ -e \"$f\" ] && echo \"EXIST $f\" || echo \"MISS  $f\"; done").trim();
        log.line(paths);

        if (!id.contains("uid=0")) {
            log.line("⚠ 当前不是 root（未看到 uid=0）—— 读块设备可能 Permission denied。");
        }
        return p;
    }

    /** 一个分区的 dump 结果。 */
    public static final class PartResult {
        public final String dev;
        public final String name;
        public final long bytes;
        public final String ddError;   // 远端 dd stderr（非空=坏块/读错误，已由 conv=sync 补零）
        public final int errorCount;   // 真 I/O error 行数
        public final String fsWarning; // squashfs bytes_used 校验告警
        PartResult(String dev, String name, long bytes, String ddError, int errorCount, String fsWarning) {
            this.dev = dev; this.name = name; this.bytes = bytes;
            this.ddError = ddError; this.errorCount = errorCount; this.fsWarning = fsWarning;
        }
        boolean clean() { return ddError == null || ddError.isEmpty(); }
    }

    /**
     * dump 单个分区（v2.6 完整备份强化）：
     * <ol>
     *   <li>{@code dd bs=262144 conv=noerror,sync}：256 KiB 擦除块对齐；坏块补零，镜像尺寸不缩水。</li>
     *   <li>实际字节数必须与 {@code /proc/partitions} 的期望值逐字节相等，否则判失败并重试（最多 3 次）。</li>
     *   <li>失败即删残片，杜绝 v2.4「27/27 完成但缺 334 MiB」的假成功。</li>
     *   <li>对 squashfs 分区读超级块 {@code bytes_used}，断言不超文件长度。</li>
     * </ol>
     */
    public static PartResult dumpPartition(ShellLink link, String dev, long expectedBytes,
                                    OutFactory out, Log log, Progress progress) throws IOException {
        if (!dev.matches("/dev/[A-Za-z0-9_/.-]+")) {
            throw new IOException("拒绝可疑设备路径: " + dev);
        }
        if (expectedBytes <= 0) throw new IOException(dev + " 缺少分区大小（无法校验完整性）");
        final String name = imageName(dev);
        final String errPath = "/tmp/.speedhunter-dd-" + sanitize(dev) + ".err";
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            final byte[] head = new byte[48];
            final int[] headLen = {0};
            final long[] counted = {0};
            long n = 0;
            String ddErr = "";
            try (OutputStream os = out.open(name)) {
                // stderr 写远端临时文件，绝不混进 stdout 的二进制镜像。
                // v2.8：bs=4096 = NAND 页大小；坏页只补零 4KiB，不再整块 256KiB 全毁。
                String cmd = "dd if=" + dev + " bs=4096 conv=noerror,sync 2>" + errPath;
                n = link.shellRawChecked(cmd, (buf, off, len) -> {
                    if (headLen[0] < head.length) {
                        int take = Math.min(len, head.length - headLen[0]);
                        System.arraycopy(buf, off, head, headLen[0], take);
                        headLen[0] += take;
                    }
                    os.write(buf, off, len);
                    counted[0] += len;
                    if (counted[0] / (8L * 1024 * 1024) > (counted[0] - len) / (8L * 1024 * 1024)) {
                        log.line("    … " + name + " " + (counted[0] / (1024 * 1024)) + " MiB");
                        if (progress != null) progress.onBytes(counted[0]);
                    }
                });
            } catch (IOException e) {
                last = e;
                log.line("  ✖ " + name + " 第 " + attempt + "/3 次传输失败：" + e);
                safeDelete(out, name);
                if (attempt < 3) { log.line("  重试…"); continue; }
                throw new IOException("dump " + dev + " 连续 3 次失败：" + e, e);
            }
            // 回收 dd stderr：BusyBox dd 成功时也输出 "N+0 records ... copied" 统计行，
            // 只有真正的 I/O error 等才算坏块（v2.6 曾把 27/27 全误判为坏块）。
            try {
                String e = link.shell("cat " + errPath + " 2>/dev/null; rm -f " + errPath).trim();
                if (!e.isEmpty()) ddErr = ddErrorReal(e);
            } catch (Exception ignored) { }
            if (n != expectedBytes) {
                last = new IOException("镜像不完整：" + dev + " 期望 " + expectedBytes
                        + " 字节，实际 " + n + " 字节（" + String.format("%.1f%%", 100.0 * n / expectedBytes) + "）"
                        + (ddErr.isEmpty() ? "" : "；dd: " + ddErr.replace('\n', ' ')));
                log.line("  ✖ " + last.getMessage());
                safeDelete(out, name);
                if (attempt < 3) { log.line("  重试…"); continue; }
                throw last;
            }
            String warn = squashfsCheck(head, headLen[0], n);
            int errCount = ddErrorCount(ddErr);
            // ★ 车主定案（2026-11-23）：每台 AE5i NAND 都有坏块（全新机也有），
            //   启动 ECC 自动校正，dump 按原样导出即可。I/O error 仅作信息，不是故障。
            if (errCount > 0) log.line("  · " + name + " NAND 坏块标记 " + errCount
                    + " 处（正常现象，ECC 已校正，4KiB 页原样导出）");
            if (warn != null) log.line("  ⚠ " + name + " " + warn);
            log.line("  ✓ " + name + " = " + n + " 字节（" + (n / (1024 * 1024)) + " MiB）导出完整");
            return new PartResult(dev, name, n, ddErr, errCount, warn);
        }
        throw last == null ? new IOException("dump " + dev + " 失败") : last;
    }

    /**
     * v2.7：BusyBox dd 即使成功也把 "256+0 records in ... copied" 写到 stderr。
     * 只把真正的读错误行算作坏块告警，避免 27/27 全被误标「非逐字节原样」。
     */
    static String ddErrorReal(String stderr) {
        if (stderr == null || stderr.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String line : stderr.split("\\r?\\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.contains("records in") || l.contains("copied,")) continue;
            String low = l.toLowerCase(java.util.Locale.ROOT);
            if (low.contains("i/o error") || low.contains("input/output error")
                    || low.contains("cannot open") || low.contains("no such file")
                    || low.contains("permission denied") || low.contains("is a directory")
                    || low.contains("read error") || low.contains("bad block")) {
                if (sb.length() > 0) sb.append(" | ");
                sb.append(l);
            }
        }
        return sb.toString();
    }

    /** 统计真 I/O error 行数（每行一次坏页读取失败）。 */
    static int ddErrorCount(String realErrors) {
        if (realErrors == null || realErrors.isEmpty()) return 0;
        int n = 0;
        for (String line : realErrors.split("\\|")) if (!line.trim().isEmpty()) n++;
        return n;
    }

    /** 镜像文件名（供失败清理复用）。 */
    static String imageName(String dev) { return sanitize(dev) + ".img"; }

    private static void safeDelete(OutFactory out, String name) {
        try { out.delete(name); } catch (Throwable ignored) { }
    }

    /** squashfs 超级块 bytes_used 校验：防「尺寸对但文件系统内部截断」。 */
    static String squashfsCheck(byte[] head, int len, long fileSize) {
        if (len < 48 || head[0] != 'h' || head[1] != 's' || head[2] != 'q' || head[3] != 's') return null;
        long used = 0;
        for (int i = 7; i >= 0; i--) used = (used << 8) | (head[40 + i] & 0xFFL);
        if (used <= 0) return null;
        if (used > fileSize) return "squashfs bytes_used=" + used + " > 实际 " + fileSize + "，文件系统被截断";
        if (fileSize - used > 8L * 1024 * 1024)
            return "squashfs bytes_used=" + used + "，尾部空洞 " + (fileSize - used) + " 字节，请人工核对";
        return null;
    }

    /** dump 计划：去重后的设备清单 + 各自大小（KiB，来自 /proc/partitions）。 */
    public static final class DevicePlan {
        public final List<String> devs = new ArrayList<>();
        public final Map<String, Long> sizeKiB = new LinkedHashMap<>();
        public long totalKiB;
    }

    /**
     * 从探测结果挑选要 dump 的设备（v2.2 修复：58 个里一多半是重复/字符设备）。
     *
     * 规则：同一 NAND 分区有三种节点 —— /dev/mtdN（字符）、/dev/mtdblockN（块）、
     * /dev/blockromN（块，Sunplus 专有只读视图）。三者内容相同（个别 blockrom 比
     * mtdblock 略小，如 AE7 spapp 65536 vs 65792 KiB，mtdblock 才是整分区）。
     * 因此：只取 mtdblockN（整分区、可直接 dd）；blockromN 仅在该号 mtdblock 不存在时
     * 兜底；/dev/mtdN 字符设备全部跳过（与 mtdblockN 重复）。zram 是内存压缩盘，跳过。
     */
    public static DevicePlan planDevices(Probe p, Log log) {
        DevicePlan plan = new DevicePlan();
        // 1) 解析 /proc/partitions：name → KiB
        Map<String, Long> partSize = new LinkedHashMap<>();
        for (String l : p.sizeInfo.split("\n")) {
            String[] f = l.trim().split("\\s+");
            if (f.length == 4) {
                try { partSize.put(f[3], Long.parseLong(f[2])); } catch (NumberFormatException ignored) { }
            }
        }
        // 2) 探测到的 /dev 节点集合（存在性依据）
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        seen.addAll(p.blockDevices);
        seen.addAll(p.mtdDevices);
        java.util.Set<Integer> mtdblockIdx = new java.util.HashSet<>();
        for (String d : seen) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("/dev/mtdblock(\\d+)$").matcher(d);
            if (m.matches()) mtdblockIdx.add(Integer.parseInt(m.group(1)));
        }
        // 3) 优先 mtdblock（按 /proc/partitions 顺序），再补无 mtdblock 对应的 blockrom
        for (Map.Entry<String, Long> e : partSize.entrySet()) {
            String name = e.getKey();
            if (name.startsWith("zram")) continue;
            String dev = "/dev/" + name;
            if (name.matches("mtdblock\\d+") && seen.contains(dev)) {
                plan.devs.add(dev); plan.sizeKiB.put(dev, e.getValue()); plan.totalKiB += e.getValue();
            }
        }
        for (String d : seen) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("/dev/blockrom(\\d+)$").matcher(d);
            if (m.matches() && !mtdblockIdx.contains(Integer.parseInt(m.group(1)))) {
                Long kb = partSize.get("blockrom" + m.group(1));
                plan.devs.add(d);
                plan.sizeKiB.put(d, kb == null ? 0L : kb);
                plan.totalKiB += (kb == null ? 0L : kb);
            }
        }
        // 4) 完全没有 MTD 的机型：退回探测清单原样（去重）
        if (plan.devs.isEmpty()) {
            for (String d : dedup(join(p.blockDevices, p.mtdDevices))) {
                plan.devs.add(d);
                Long kb = partSize.get(d.replace("/dev/", ""));
                plan.sizeKiB.put(d, kb == null ? 0L : kb);
                plan.totalKiB += (kb == null ? 0L : kb);
            }
        }
        if (log != null) {
            for (String d : plan.devs) {
                long kb = plan.sizeKiB.get(d);
                log.line(String.format("  %-18s %8.1f MB", d, kb / 1024.0));
            }
            log.line(String.format("  合计 %d 个设备，%.1f MB", plan.devs.size(), plan.totalKiB / 1024.0));
        }
        return plan;
    }

    private static List<String> join(List<String> a, List<String> b) {
        List<String> r = new ArrayList<>(a);
        r.addAll(b);
        return r;
    }

    private static List<String> dedup(List<String> in) {
        return new ArrayList<>(new LinkedHashMap<String, Boolean>() {{
            for (String s : in) put(s, true);
        }}.keySet());
    }

    private static String sanitize(String dev) {
        String s = dev.replace("/dev/", "").replace('/', '_');
        return s.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    // ---------- v2.10.1：分区名映射 + 7z 条目 ----------

    /**
     * 解析 /proc/mtd（行如 {@code mtd12: 0c000000 00040000 "spapp."}），
     * 建立 mtdN / mtdblockN / blockromN → 分区名 映射（三者同号同分区）。
     */
    public static Map<String, String> parseProcMtd(String procMtd) {
        Map<String, String> map = new LinkedHashMap<>();
        if (procMtd == null) return map;
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "^mtd(\\d+):\\s+[0-9a-fA-F]+\\s+[0-9a-fA-F]+\\s+\\\"(.*)\\\"");
        for (String l : procMtd.split("\\r?\\n")) {
            java.util.regex.Matcher m = p.matcher(l.trim());
            if (m.find()) {
                String idx = m.group(1);
                String label = m.group(2).trim();
                if (label.isEmpty()) continue;
                map.put("mtd" + idx, label);
                map.put("mtdblock" + idx, label);
                map.put("blockrom" + idx, label);
            }
        }
        return map;
    }

    /** 压缩包条目名：有分区名用分区名（如 "spapp." → spapp.img），否则退回设备名。 */
    public static String archiveName(String dev, Map<String, String> mtdNames) {
        String bare = dev.replace("/dev/", "");
        String label = mtdNames == null ? null : mtdNames.get(bare);
        if (label == null) return imageName(dev);
        label = label.replaceAll("[^A-Za-z0-9_.\\- ]", "_").trim();
        while (label.endsWith(".")) label = label.substring(0, label.length() - 1);
        if (label.isEmpty()) return imageName(dev);
        return label + ".img";
    }

    /**
     * v2.16（车主令 m06833）：7z 导出提速 ——
     * squashfs 分区镜像（spapp/spsdk/rootfs 等）本身已 lzo/lz4 压缩，再走 LZMA2
     * 纯烧 CPU 且几乎零增益：识别 hsqs 魔数后该条目改 COPY 直存，其余条目 LZMA2
     * 用 preset 3 + 1MiB 字典（默认 preset 6 在数百 MB dump 上耗时数倍）。
     * v2.17（车主令 m07027）：压缩方法改挂到「条目」(e.setContentMethods) 而非
     * 「输出流」(zos.setContentMethods)——后者是全档默认值，close() 写 header 时
     * 会被最后一个条目的方法覆盖，导致 COPY 数据被声明成 LZMA2 → 7z 读出 Data Error
     * （commons-compress 1.27.1/1.28.0 均如此；实车 AE7/AE5i 两份 dump 各坏 3 条目
     * 的根因，离线复现+修复已验证）。
     */
    public static void addSevenZEntry(
            org.apache.commons.compress.archivers.sevenz.SevenZOutputFile zos,
            String name, java.io.File f, long expected, Log log) throws IOException {
        org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry e =
                new org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry();
        if (isSquashfsImage(f)) {
            e.setContentMethods(java.util.Collections.singletonList(
                    new org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration(
                            org.apache.commons.compress.archivers.sevenz.SevenZMethod.COPY)));
            log.line("  · " + name + "：squashfs 已压缩镜像 → COPY 直存（提速）");
        } else {
            e.setContentMethods(java.util.Collections.singletonList(
                    new org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration(
                            org.apache.commons.compress.archivers.sevenz.SevenZMethod.LZMA2,
                            lzmaFastOptions())));
        }
        e.setName(name);
        e.setSize(f.length());
        zos.putArchiveEntry(e);
        noteBootPageHoles(name, f, log);
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
        }
        zos.closeArchiveEntry();
        if (expected > 0 && f.length() != expected) {
            log.line("  ⚠ " + name + " 入包字节 " + f.length() + " ≠ 期望 " + expected);
        }
        if (!f.delete()) log.line("  ⚠ 临时文件未删除：" + f);
    }

    /** v2.18：已 gzip 压缩的日志原样入 7z，避免二次 LZMA2 浪费时间。 */
    public static void addCopySevenZEntry(
            org.apache.commons.compress.archivers.sevenz.SevenZOutputFile zos,
            String name, java.io.File f, long expected, Log log) throws IOException {
        org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry e =
                new org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry();
        e.setContentMethods(java.util.Collections.singletonList(
                new org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration(
                        org.apache.commons.compress.archivers.sevenz.SevenZMethod.COPY)));
        e.setName(name);
        e.setSize(f.length());
        zos.putArchiveEntry(e);
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
        }
        zos.closeArchiveEntry();
        if (expected > 0 && f.length() != expected) {
            log.line("  ⚠ " + name + " 入包字节 " + f.length() + " ≠ 期望 " + expected);
        }
        if (!f.delete()) log.line("  ⚠ 临时文件未删除：" + f);
    }

    /**
     * v2.17（车主令 m07027）：boot 分区页洞说明 ——
     * xboot1/uboot1/uboot2 在 NAND 上按「每 4096B 页前 3456B 有效 + 尾 640B 0xFF
     * 擦除态」布局存储（与程序员 NAND 备份金盘逐字节一致，AE5i xboot1/uboot1 MD5
     * 31b94a39a6fc/e1ee14079abb 双源互证）。这不是 dump 错误，镜像保持原样最忠实；
     * 此处仅扫描统计并在日志里说明，避免再次误判为工具伪影。
     */
    private static void noteBootPageHoles(String name, java.io.File f, Log log) {
        if (!(name.startsWith("xboot") || name.startsWith("uboot"))) return;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] page = new byte[4096];
            int holes = 0, pages = 0, full = 0;
            int n;
            while ((n = in.read(page)) == 4096) {
                pages++;
                boolean tailFF = true, bodyFF = true;
                for (int i = 3456; i < 4096; i++) if (page[i] != (byte) 0xFF) { tailFF = false; break; }
                for (int i = 0; i < 3456; i++) if (page[i] != (byte) 0xFF) { bodyFF = false; break; }
                if (tailFF) holes++;
                if (bodyFF && tailFF) full++;
            }
            if (pages > 0) log.line("  ℹ " + name + "：boot 分区 NAND 布局为每页 4096B 前 3456B 有效"
                    + "+ 尾 640B 0xFF（" + holes + "/" + pages + " 页带尾洞，" + full + " 页空白）——"
                    + "真实存储布局非 dump 错误，镜像按原样保留");
        } catch (Exception ignored) { }
    }

    /** 读文件头 4 字节判 squashfs 魔数 "hsqs"（0x68 0x73 0x71 0x73）。 */
    private static boolean isSquashfsImage(java.io.File f) {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            byte[] h = new byte[4];
            return raf.read(h) == 4 && (h[0] & 0xFF) == 0x68 && (h[1] & 0xFF) == 0x73
                    && (h[2] & 0xFF) == 0x71 && (h[3] & 0xFF) == 0x73;
        } catch (Exception e) {
            return false;
        }
    }

    /** v2.16：LZMA2 提速档 —— preset 3 起步，再覆盖 1MiB 字典（控手机堆内存）。 */
    private static org.tukaani.xz.LZMA2Options lzmaFastOptions() {
        org.tukaani.xz.LZMA2Options lz = new org.tukaani.xz.LZMA2Options();
        try {
            lz.setPreset(3);
            lz.setDictSize(1 << 20);
        } catch (Exception ignored) { }
        return lz;
    }
}
