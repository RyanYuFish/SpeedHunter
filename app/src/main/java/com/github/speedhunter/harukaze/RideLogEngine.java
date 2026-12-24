package com.github.speedhunter.harukaze;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * v2.18：SSH 已连接时，只读提取车端骑行日志（/media/flash/userdata/log_service）到手机。
 *
 * <p>车端 3 字节 LOG 通道要用 P2P 且 tar 生成慢，容易只收到前缀；SSH 直接 tar .stdout
 * 是二进制安全路径。这里把原始 .gz 逐条入 7z，同时离线解压生成雷达关键词摘要，
 * 供 BSD / RCW 触发记录检查。绝不向车端写文件、不触发 OTA。</p>
 */
public final class RideLogEngine {
    static final String REMOTE_DIR = "/media/flash/userdata/log_service";
    /** 车端 tar：只写到 stdout，stderr 由 SshLink 丢弃。 */
    private static final String TAR_CMD = "cd /media/flash/userdata && tar -cf - log_service";

    private static final Pattern RADAR_LINE = Pattern.compile(
            "(?i)(BSD|RCW|BRS_|RADAR|0x82|21709610|NewBSDLight|NewRCWLight)");
    private static final String[] COUNT_KEYS = {
            "BRS_RCW_Warning", "BRS_RCW_Func_Setting_Status", "BSD_RCW_Sound",
            "BSDStatusLamp_pos", "RCWStatusLamp_pos", "BRS_BSDDetnArSetSts",
            "BRS_RcwOnOffSts", "bsd_status", "rcw_warn_status", "NewBSDLight", "NewRCWLight"
    };
    private static final int MAX_SUMMARY_LINES = 20000;
    private static final int MAX_SUMMARY_CHARS = 2 * 1024 * 1024;

    public static final class Result {
        public final File archive;
        public final long tarBytes;
        public final int gzFiles;
        public final long totalLines;
        public final long matchedLines;
        public final boolean truncated;
        Result(File archive, long tarBytes, int gzFiles, long totalLines,
               long matchedLines, boolean truncated) {
            this.archive = archive; this.tarBytes = tarBytes; this.gzFiles = gzFiles;
            this.totalLines = totalLines; this.matchedLines = matchedLines; this.truncated = truncated;
        }
    }

    /** 拉取 + 解包 + 摘要 + 入 7z。返回 7z 临时文件，调用方负责导出到 SAF。 */
    public static Result pull(ShellLink link, File tmpDir, String vehicleLabel,
                       String host, DumpEngine.Log log) throws IOException {
        if (!tmpDir.exists() && !tmpDir.mkdirs()) throw new IOException("缓存目录创建失败：" + tmpDir);
        File[] old = tmpDir.listFiles();
        if (old != null) for (File f : old) if (!f.delete()) log.line("  ⚠ 无法清理旧缓存：" + f);

        final File tar = new File(tmpDir, "log_service.tar");
        log.line("══ 提取骑行日志（SSH 只读）══");
        log.line("  来源：" + REMOTE_DIR + "（current + last_* 全部 .gz）");
        final long[] n = {0};
        try (OutputStream os = new FileOutputStream(tar)) {
            long bytes = link.shellRawChecked(TAR_CMD, (buf, off, len) -> {
                os.write(buf, off, len);
                n[0] += len;
            });
            if (bytes != n[0]) throw new IOException("tar 字节计数不一致：" + bytes + " vs " + n[0]);
        }
        if (n[0] < 512 || !isTar(tar)) {
            throw new IOException("车端未返回有效 tar（" + n[0] + " 字节）；"
                    + "确认 " + REMOTE_DIR + " 存在且车端 /bin/tar 可用。");
        }
        log.line("  ✓ tar 回传 " + n[0] + " 字节（" + (n[0] / 1024) + " KiB）");

        final File summary = new File(tmpDir, "radar-summary.txt");
        final File info = new File(tmpDir, "extract-info.txt");
        final StringBuilder sum = new StringBuilder();
        final StringBuilder inf = new StringBuilder();
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (String k : COUNT_KEYS) counts.put(k, 0);
        final int[] stat = new int[4]; // gzFiles, totalLines, matchedLines, warnings
        final int[] summaryLines = {0};
        final boolean[] truncated = {false};

        try (TarArchiveInputStream tin = new TarArchiveInputStream(new FileInputStream(tar))) {
            TarArchiveEntry e;
            while ((e = tin.getNextTarEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = safeName(e.getName());
                if (name.isEmpty() || !name.toLowerCase(Locale.ROOT).endsWith(".gz")) continue;
                stat[0]++;
                File gz = new File(tmpDir, "entry-" + stat[0] + ".gz");
                final long[] written = {0};
                try (OutputStream os = new FileOutputStream(gz)) {
                    byte[] buf = new byte[16384];
                    int r;
                    while ((r = tin.read(buf)) > 0) { os.write(buf, 0, r); written[0] += r; }
                }
                if (e.getSize() >= 0 && written[0] != e.getSize()) {
                    log.line("  ⚠ " + name + " 入包字节 " + written[0] + " ≠ tar 头 " + e.getSize());
                    stat[3]++;
                }
                int[] fileStat = new int[3]; // lines, matches, errors
                try {
                    scanGzip(gz, name, sum, counts, fileStat, summaryLines, truncated);
                } catch (EOFException ex) {
                    fileStat[2]++;
                    inf.append("  ⚠ ").append(name).append(" gzip 截断，仅解析已读部分\n");
                    stat[3]++;
                } catch (Exception ex) {
                    fileStat[2]++;
                    inf.append("  ⚠ ").append(name).append(" 解压失败：").append(ex).append('\n');
                    stat[3]++;
                }
                stat[1] += fileStat[0];
                stat[2] += fileStat[1];
                inf.append("  ").append(name).append("  ").append(written[0])
                        .append(" B / ").append(fileStat[0]).append(" 行 / 命中 ")
                        .append(fileStat[1]).append(fileStat[2] > 0 ? "（有警告）" : "").append('\n');
                gz.delete();
            }
        }

        // 7z 归档需要逐条写入；tar 流已落盘，二次遍历取原始 .gz 入包。
        File archive = new File(tmpDir, "ride-log.7z");
        org.apache.commons.compress.archivers.sevenz.SevenZOutputFile zos =
                new org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(archive);
        try {
            try (TarArchiveInputStream tin = new TarArchiveInputStream(new FileInputStream(tar))) {
                TarArchiveEntry e;
                int i = 0;
                while ((e = tin.getNextTarEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String name = safeName(e.getName());
                    if (name.isEmpty() || !name.toLowerCase(Locale.ROOT).endsWith(".gz")) continue;
                    i++;
                    File gz = new File(tmpDir, "pack-" + i + ".gz");
                    try (OutputStream os = new FileOutputStream(gz)) {
                        byte[] buf = new byte[16384];
                        int r;
                        while ((r = tin.read(buf)) > 0) os.write(buf, 0, r);
                    }
                    DumpEngine.addCopySevenZEntry(zos, "logs/" + name, gz, e.getSize(), log);
                }
            }
            writeSummary(sum, counts, vehicleLabel, host, n[0], stat, truncated[0], summary);
            DumpEngine.addSevenZEntry(zos, "radar-summary.txt", summary,
                    summary.length(), log);
            writeInfo(inf, vehicleLabel, host, n[0], stat, info);
            DumpEngine.addSevenZEntry(zos, "extract-info.txt", info, info.length(), log);
        } finally {
            try { zos.close(); } catch (Exception ignored) { }
        }
        tar.delete();
        return new Result(archive, n[0], stat[0], stat[1], stat[2], truncated[0]);
    }

    private static boolean isTar(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] head = new byte[512];
            int r = in.read(head);
            if (r < 262) return false;
            return head[257] == 'u' && head[258] == 's' && head[259] == 't'
                    && head[260] == 'a' && head[261] == 'r';
        }
    }

    /** 防路径穿越：tar 条目只取相对路径，去掉 ../ 与绝对路径。 */
    private static String safeName(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\\', '/');
        while (s.startsWith("/") || s.startsWith("../")) {
            s = s.startsWith("/") ? s.substring(1) : s.substring(3);
        }
        s = s.replace("../", "_/");
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** 解压一个 .gz，扫描雷达关键词行；返回 [总行数, 命中数, 错误数]。 */
    private static void scanGzip(File gz, String name, StringBuilder sum,
                                 Map<String, Integer> counts, int[] stat, int[] summaryLines,
                                 boolean[] truncated) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(new FileInputStream(gz)), StandardCharsets.UTF_8))) {
            String line;
            int lineNo = 0;
            while ((line = r.readLine()) != null) {
                stat[0]++;
                lineNo++;
                if (!RADAR_LINE.matcher(line).find()) continue;
                stat[1]++;
                String lower = line.toLowerCase(Locale.ROOT);
                for (Map.Entry<String, Integer> en : counts.entrySet()) {
                    if (lower.contains(en.getKey().toLowerCase(Locale.ROOT)))
                        en.setValue(en.getValue() + 1);
                }
                if (truncated[0]) continue;
                String out = "[" + name + ":" + lineNo + "] " + line + "\n";
                if (sum.length() + out.length() > MAX_SUMMARY_CHARS
                        || summaryLines[0] >= MAX_SUMMARY_LINES) {
                    if (!truncated[0]) {
                        sum.append("… 摘要截断：超过 ").append(MAX_SUMMARY_LINES)
                                .append(" 行 / ").append(MAX_SUMMARY_CHARS)
                                .append(" 字符，原始 .gz 已在 7z 内保留。\n");
                        summaryLines[0]++;
                        truncated[0] = true;
                    }
                    continue;
                }
                sum.append(out);
                summaryLines[0]++;
            }
        }
    }

    private static void writeSummary(StringBuilder matched, Map<String, Integer> counts,
                                     String vehicle, String host, long tarBytes,
                                     int[] stat, boolean truncated, File out) throws IOException {
        StringBuilder h = new StringBuilder();
        h.append("SpeedHunter 骑行日志摘要 · 雷达触发记录\n");
        h.append("生成时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                .format(new Date())).append('\n');
        h.append("车辆：").append(vehicle).append("    车机：").append(host).append('\n');
        h.append("来源：").append(REMOTE_DIR).append("（只读 tar.stdout）\n");
        h.append("tar 字节：").append(tarBytes).append("；.gz 文件：").append(stat[0])
                .append("；总行数：").append(stat[1]).append("；雷达关键词命中：").append(stat[2]).append('\n');
        h.append("说明：命中只是候选行，需结合原始日志上下文判断真实 BSD/RCW 触发。\n");
        h.append("分类计数：\n");
        for (Map.Entry<String, Integer> en : counts.entrySet())
            h.append("  ").append(en.getKey()).append(" = ").append(en.getValue()).append('\n');
        if (truncated) h.append("  ⚠ 摘要已截断；原始 .gz 未截断。\n");
        h.append("──────── 命中行 ────────\n");
        h.append(matched);
        try (OutputStream os = new FileOutputStream(out)) {
            os.write(h.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void writeInfo(StringBuilder files, String vehicle, String host,
                                  long tarBytes, int[] stat, File out) throws IOException {
        StringBuilder s = new StringBuilder();
        s.append("SpeedHunter 骑行日志提取清单\n");
        s.append("车辆：").append(vehicle).append("    车机：").append(host).append('\n');
        s.append("tar 字节：").append(tarBytes).append("；.gz 文件：").append(stat[0])
                .append("；警告：").append(stat[3]).append('\n');
        s.append("命令：").append(TAR_CMD).append("（SSH exec，stdout 二进制）\n");
        s.append("──────── 文件 ────────\n").append(files);
        try (OutputStream os = new FileOutputStream(out)) {
            os.write(s.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
