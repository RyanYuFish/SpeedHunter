package com.github.speedhunter.harukaze;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v2.22：SSH 终端「安全上传」的纯 Java 策略层。
 *
 * <p>本类刻意不依赖 Android / JSch，便于用普通 javac + java 做离线单元测试。
 * 所有会进入远端 shell 的路径都必须先经过这里：统一归一化、白名单拦截、单引号转义，
 * 并提供 15 MiB 空间门禁、短临时名、校验命令与原子提交命令的构造。</p>
 */
public final class SafeUploadPolicy {

    public static final String HARUKAZE_PREFIX = "/media/flash/userdata/harukaze/";
    public static final String TMP_PREFIX = "/tmp/";
    /** v2.27：图形化文件管理器的默认根（仪表 userdata）。 */
    public static final String USERDATA_PREFIX = "/media/flash/userdata/";
    /** 实车剩余空间只约 63 MiB；门禁固定读 userdata，即使目标在 /tmp。 */
    public static final String SPACE_CHECK_DIR = "/media/flash/userdata";
    public static final long RESERVE_BYTES = 15L * 1024L * 1024L;

    private static final int MAX_PATH_BYTES = 180;
    private static final int MAX_BASENAME_BYTES = 88;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 明确禁止的系统/车控路径；白名单本身已经排除它们，这里再做一层显式拦截。 */
    private static final String[] FORBIDDEN = {
            "/", "/application", "/usr", "/sbin", "/lib", "/lib64", "/dev",
            "/etc", "/system", "/data", "/cache", "/media/flash/nvm"
    };

    private SafeUploadPolicy() { }

    /** 目标路径预设解析结果。 */
    static final class Target {
        final String path;
        /** 预设推荐的权限；最终是否 0755 还要与用户勾选取或。 */
        final boolean executable;

        Target(String path, boolean executable) {
            this.path = path;
            this.executable = executable;
        }
    }

    /** 远端校验结果摘要。 */
    public static final class Checksum {
        public final String kind;
        public final String value;

        Checksum(String kind, String value) {
            this.kind = kind;
            this.value = value;
        }

        @Override public String toString() { return kind + " " + value; }
    }

    // ---------- 路径白名单 ----------

    /** 归一化绝对路径；绝对路径穿越、控制字符、反斜杠、超长路径一律拒绝。 */
    public static String normalizeAbsolute(String path) throws IOException {
        if (path == null || path.isEmpty()) throw new IOException("目标路径不能为空");
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == 0 || c < 0x20 || c == 0x7f) throw new IOException("目标路径含非法控制字符");
        }
        if (path.indexOf('\\') >= 0) throw new IOException("目标路径不允许反斜杠（请使用 POSIX 路径）");
        if (path.charAt(0) != '/') throw new IOException("目标路径必须是绝对路径：" + path);

        List<String> parts = new ArrayList<>();
        for (String seg : path.split("/", -1)) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (parts.isEmpty()) throw new IOException("目标路径越界：" + path);
                parts.remove(parts.size() - 1);
                continue;
            }
            if (seg.getBytes(StandardCharsets.UTF_8).length > MAX_BASENAME_BYTES) {
                throw new IOException("路径单级名称过长（上限 " + MAX_BASENAME_BYTES + " 字节）：" + seg);
            }
            parts.add(seg);
        }
        String normalized = parts.isEmpty() ? "/" : "/" + String.join("/", parts);
        if (normalized.getBytes(StandardCharsets.UTF_8).length > MAX_PATH_BYTES) {
            throw new IOException("目标路径过长（上限 " + MAX_PATH_BYTES + " 字节）");
        }
        for (String f : FORBIDDEN) {
            if ("/".equals(f) ? normalized.equals("/") : isUnderDir(normalized, f)) {
                throw new IOException("禁止写入系统/车控分区：" + normalized);
            }
        }
        return normalized;
    }

    /** 只放行 harukaze 目录及其子目录，或 /tmp/ 下文件。 */
    public static String validateTargetPath(String path) throws IOException {
        String normalized = normalizeAbsolute(path);
        if (!(isStrictUnderDir(normalized, HARUKAZE_PREFIX)
                || isStrictUnderDir(normalized, TMP_PREFIX))) {
            throw new IOException("目标路径不在白名单内：只允许 "
                    + HARUKAZE_PREFIX + "** 或 " + TMP_PREFIX + "**；实际：" + normalized);
        }
        if (basename(normalized).isEmpty()) throw new IOException("目标路径必须指向文件，不能是目录");
        return normalized;
    }

    /**
     * v2.27：图形化文件管理器上传 —— 目标可以是 userdata 全树（含 harukaze/**、logs/** 等）
     * 或 /tmp/**；系统/车控分区仍由 {@link #normalizeAbsolute} 的 FORBIDDEN 兜底拦截。
     * 与 {@link #validateTargetPath} 的区别只在于放宽到 userdata，其他校验完全一致。
     */
    public static String validateUserdataTarget(String path) throws IOException {
        String normalized = normalizeAbsolute(path);
        if (!(isStrictUnderDir(normalized, USERDATA_PREFIX)
                || isStrictUnderDir(normalized, TMP_PREFIX))) {
            throw new IOException("目标路径不在白名单内：只允许 "
                    + USERDATA_PREFIX + "** 或 " + TMP_PREFIX + "**；实际：" + normalized);
        }
        if (basename(normalized).isEmpty()) throw new IOException("目标路径必须指向文件，不能是目录");
        return normalized;
    }

    /** v2.27：文件管理器 chmod —— 目录或文件均可，但同样限定 userdata/** 与 /tmp/**。 */
    public static String validateUserdataPath(String path) throws IOException {
        String normalized = normalizeAbsolute(path);
        if (!(isStrictUnderDir(normalized, USERDATA_PREFIX)
                || isStrictUnderDir(normalized, TMP_PREFIX))) {
            throw new IOException("只允许对 " + USERDATA_PREFIX + "** 或 " + TMP_PREFIX
                    + "** 执行权限变更；实际：" + normalized);
        }
        return normalized;
    }

    private static boolean isUnderDir(String path, String dirWithoutTrailingSlash) {
        return path.equals(dirWithoutTrailingSlash) || path.startsWith(dirWithoutTrailingSlash + "/");
    }

    private static boolean isStrictUnderDir(String path, String prefixWithTrailingSlash) {
        return path.length() > prefixWithTrailingSlash.length()
                && path.startsWith(prefixWithTrailingSlash);
    }

    public static String parentDir(String normalizedPath) throws IOException {
        int slash = normalizedPath.lastIndexOf('/');
        if (slash <= 0) throw new IOException("目标路径缺少父目录：" + normalizedPath);
        return normalizedPath.substring(0, slash);
    }

    public static String basename(String normalizedPath) {
        int slash = normalizedPath.lastIndexOf('/');
        return slash < 0 ? normalizedPath : normalizedPath.substring(slash + 1);
    }

    // ---------- 远端 shell 安全 ----------

    /** POSIX 单引号转义：' → '"'"'；控制字符/NUL 直接拒绝。 */
    public static String shellSingleQuote(String s) throws IOException {
        if (s == null) throw new IOException("shell 参数不能为 null");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 0 || c < 0x20 || c == 0x7f) throw new IOException("shell 参数含非法控制字符");
        }
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    /** v2.27：文件管理器一键授权 —— 只接受 3~4 位八进制权限值。 */
    public static String chmodCommand(String path, String mode) throws IOException {
        if (mode == null || !mode.matches("[0-7]{3,4}")) throw new IOException("权限值非法：" + mode);
        return "chmod " + mode + " " + shellSingleQuote(path) + " && stat -c %a "
                + shellSingleQuote(path) + " 2>/dev/null";
    }

    /** v2.28：文件管理器删除 —— 文件用 rm -f，目录用 rm -rf；删除后回读存在性确认。 */
    public static String deleteCommand(String path, boolean recursive) throws IOException {
        String q = shellSingleQuote(path);
        String rm = recursive ? "rm -rf " + q : "rm -f " + q;
        return rm + "; [ -e " + q + " ] && echo STILL_THERE || echo GONE";
    }

    /** 文件管理器新建目录（含父目录）。 */
    public static String mkdirCommand(String path) throws IOException {
        String q = shellSingleQuote(path);
        return "mkdir -p " + q + " && test -d " + q;
    }

    // ---------- 空间门禁 ----------

    /** 解析 `df -k` 输出，取最后一行的 Available（KiB）；失败返回 -1。 */
    public static long parseAvailableKiB(String dfOut) {
        if (dfOut == null) return -1L;
        long found = -1L;
        for (String line : dfOut.split("\\R")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("Filesystem")) continue;
            String[] cols = t.split("\\s+");
            if (cols.length < 4) continue;
            try {
                long kb = Long.parseLong(cols[3]);
                if (kb >= 0) found = kb;
            } catch (NumberFormatException ignored) { }
        }
        return found;
    }

    /** 可用字节 - 文件大小 >= 15 MiB。 */
    public static boolean hasRequiredSpace(long availableBytes, long fileBytes) {
        if (availableBytes <= 0 || fileBytes <= 0 || fileBytes > availableBytes) return false;
        return availableBytes - fileBytes >= RESERVE_BYTES;
    }

    public static long availableBytesFromKiB(long availableKiB) {
        return availableKiB < 0 ? -1L : availableKiB * 1024L;
    }

    // ---------- 临时名与校验 ----------

    /** 临时名：yaffs2 友好短临时名 */
    public static String tempName() {
        byte[] r = new byte[3];
        RANDOM.nextBytes(r);
        return ".jt_" + hex(r);
    }

    public static boolean isValidTempName(String name) {
        return name != null && name.length() == 10 && name.startsWith(".jt_")
                && name.substring(4).matches("[0-9a-f]{6}");
    }

    public static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return sb.toString();
    }

    /** 比对远端回读值：优先 SHA-256，降级 MD5，最后才接受尺寸。 */
    public static Checksum verifyChecksum(String remoteOut, String sha256Hex, String md5Hex, long sentBytes)
            throws IOException {
        String got = remoteOut == null ? "" : remoteOut.trim();
        if (got.isEmpty()) throw new IOException("远端未返回校验值");
        if (got.matches("(?i)^[0-9a-f]{64}$")) {
            if (!got.equalsIgnoreCase(sha256Hex)) {
                throw new IOException("SHA-256 校验失败：本地 " + sha256Hex + "，远端 " + got);
            }
            return new Checksum("SHA-256", sha256Hex);
        }
        if (got.matches("(?i)^[0-9a-f]{32}$")) {
            if (!got.equalsIgnoreCase(md5Hex)) {
                throw new IOException("MD5 校验失败：本地 " + md5Hex + "，远端 " + got);
            }
            return new Checksum("MD5", md5Hex);
        }
        if (got.matches("^\\d+$")) {
            long actual;
            try {
                actual = Long.parseLong(got);
            } catch (NumberFormatException e) {
                throw new IOException("远端尺寸校验值溢出：" + got, e);
            }
            if (actual != sentBytes) {
                throw new IOException("尺寸校验失败：本地发送 " + sentBytes + " B，远端 " + actual + " B");
            }
            return new Checksum("SIZE", Long.toString(sentBytes));
        }
        throw new IOException("无法识别的远端校验值：" + got);
    }

    // ---------- 预设与远端命令 ----------

    /** 三个预设：0=收件箱，1=hkd，2=自定义（v2.24 移除 libharukaze.so / hk-install 选项）。 */
    static Target resolvePreset(int preset, String displayName, String customPath) throws IOException {
        switch (preset) {
            case 0: {
                String name = sanitizeFileName(displayName);
                return new Target(HARUKAZE_PREFIX + "inbox/" + name, false);
            }
            case 1:
                return new Target(HARUKAZE_PREFIX + "bin/hkd", true);
            case 2: {
                String path = validateTargetPath(customPath);
                return new Target(path, defaultExecutable(path));
            }
            default:
                throw new IOException("未知的目标预设：" + preset);
        }
    }

    /** SAF 显示名 → 安全的 yaffs2 文件名；空格/控制字符转 _，绝不保留路径分隔符。 */
    public static String sanitizeFileName(String displayName) {
        String n = displayName == null ? "" : displayName.replace('\\', '/');
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        StringBuilder sb = new StringBuilder();
        for (char c : n.toCharArray()) {
            if (c < 0x20 || c == 0x7f || c == '/' || c == '\\') sb.append('_');
            else if (Character.isWhitespace(c)) sb.append('_');
            else sb.append(c);
        }
        while (sb.length() > 0 && sb.charAt(0) == '.') sb.deleteCharAt(0);
        if (sb.length() == 0) sb.append("upload.bin");
        while (sb.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BASENAME_BYTES) {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    static boolean defaultExecutable(String normalizedPath) {
        String lower = normalizedPath == null ? "" : normalizedPath.toLowerCase(Locale.ROOT);
        return lower.endsWith(".so") || lower.contains("/bin/");
    }

    public static String spaceCheckCommand() throws IOException {
        return "df -k " + shellSingleQuote(SPACE_CHECK_DIR) + " 2>/dev/null";
    }

    public static String uploadCommand(String tmpDir, String tmpPath) throws IOException {
        return "umask 077 && mkdir -p " + shellSingleQuote(tmpDir)
                + " && cat > " + shellSingleQuote(tmpPath);
    }

    public static String verifyCommand(String tmpPath) throws IOException {
        String q = shellSingleQuote(tmpPath);
        return "if command -v sha256sum >/dev/null 2>&1; then sha256sum < " + q
                + " | awk '{print $1}'; "
                + "elif command -v md5sum >/dev/null 2>&1; then md5sum < " + q
                + " | awk '{print $1}'; "
                + "else wc -c < " + q + "; fi";
    }

    public static String finalizeCommand(String tmpPath, String targetPath, boolean executable) throws IOException {
        String qTmp = shellSingleQuote(tmpPath);
        String qDst = shellSingleQuote(targetPath);
        String mode = executable ? "0755" : "0644";
        return "if chmod " + mode + " " + qTmp + " && mv -f " + qTmp + " " + qDst
                + " && sync; then printf '%s\\n' " + qDst
                + "; else rm -f " + qTmp + "; exit 1; fi";
    }

    public static String cleanupCommand(String tmpPath) throws IOException {
        return "rm -f " + shellSingleQuote(tmpPath);
    }
}
