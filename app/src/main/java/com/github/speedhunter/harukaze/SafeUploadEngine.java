package com.github.speedhunter.harukaze;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * v2.22：SSH exec 流式安全上传引擎。
 *
 * <p>不依赖 sftp-server / scp；复用 LinkHub 中已建立的 SSH Session，每条命令开独立
 * ChannelExec，不碰终端的 ChannelShell。上传方向是本地 ContentResolver 输入流 → 远端
 * `cat > 同目录短临时名`，本地边发边算 SHA-256/MD5；远端按 sha256sum → md5sum → wc -c
 * 自动降级校验，再 chmod + mv -f + sync 原子落盘。任何失败/取消都先 rm -f 临时文件。</p>
 */
public final class SafeUploadEngine {

    public interface Progress { void onBytes(long sent, long total); }
    public interface Cancel { boolean isCancelled(); }
    public interface Log { void line(String s); }

    public static final class Result {
        public final String targetPath;
        public final String tmpPath;
        public final long bytes;
        public final String mode;
        public final String checksumKind;
        public final String checksumValue;

        Result(String targetPath, String tmpPath, long bytes, String mode,
               String checksumKind, String checksumValue) {
            this.targetPath = targetPath;
            this.tmpPath = tmpPath;
            this.bytes = bytes;
            this.mode = mode;
            this.checksumKind = checksumKind;
            this.checksumValue = checksumValue;
        }
    }

    private SafeUploadEngine() { }

    public static Result upload(SshLink ssh, InputStream input, long fileSize, String targetPath,
                         boolean forceExecutable, Progress progress, Cancel cancel, Log log)
            throws IOException {
        return upload(ssh, input, fileSize, targetPath, forceExecutable, false, progress, cancel, log);
    }

    /**
     * v2.27：文件管理器上传 —— {@code allowUserdata=true} 时目标放宽到 userdata 全树
     * （含 harukaze/**、logs/** 等），系统/车控分区仍在策略层硬拦。原子落盘/校验/清理
     * 逻辑与原上传完全相同。
     */
    public static Result upload(SshLink ssh, InputStream input, long fileSize, String targetPath,
                         boolean forceExecutable, boolean allowUserdata,
                         Progress progress, Cancel cancel, Log log)
            throws IOException {
        if (ssh == null || !ssh.isConnected()) throw new IOException("SSH 会话未连接，无法上传");
        if (input == null) throw new IOException("本地文件输入流不可用");
        if (fileSize <= 0) throw new IOException("所选文件大小为 0，无法上传");

        final String target = allowUserdata
                ? SafeUploadPolicy.validateUserdataTarget(targetPath)
                : SafeUploadPolicy.validateTargetPath(targetPath);
        final String tmpDir = SafeUploadPolicy.parentDir(target);
        final String tmpPath = tmpDir + "/" + SafeUploadPolicy.tempName();
        final boolean executable = forceExecutable || SafeUploadPolicy.defaultExecutable(target);
        final String mode = executable ? "0755" : "0644";

        line(log, "══ SSH 安全上传 → " + target + " ══");
        line(log, "  临时文件: " + tmpPath + "（" + SafeUploadPolicy.basename(tmpPath).length() + " 字符）");
        line(log, "  落盘权限: " + mode + (executable ? "（可执行）" : ""));

        // 1. 空间门禁：固定读 userdata，可用 - 文件大小 >= 15 MiB。
        String df;
        try {
            df = ssh.shellChecked(SafeUploadPolicy.spaceCheckCommand());
        } catch (IOException e) {
            throw new IOException("远端空间探测失败：" + e.getMessage(), e);
        }
        long availKiB = SafeUploadPolicy.parseAvailableKiB(df);
        if (availKiB < 0) {
            throw new IOException("无法解析车机 " + SafeUploadPolicy.SPACE_CHECK_DIR
                    + " 可用空间（df 输出：" + df.trim() + "）");
        }
        long available = SafeUploadPolicy.availableBytesFromKiB(availKiB);
        if (!SafeUploadPolicy.hasRequiredSpace(available, fileSize)) {
            throw new IOException("车机 " + SafeUploadPolicy.SPACE_CHECK_DIR + " 可用 "
                    + fmtMiB(available) + "，待传 " + fmtMiB(fileSize)
                    + "，保留 15 MiB 后不足，已中止（未写入任何文件）");
        }
        line(log, "  空间门禁通过：可用 " + fmtMiB(available) + " - 待传 " + fmtMiB(fileSize)
                + " ≥ 15 MiB");

        final MessageDigest sha256;
        final MessageDigest md5;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
            md5 = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("本机摘要算法不可用：" + e.getMessage(), e);
        }

        final long[] sent = {0};
        SshLink.StreamListener listener = new SshLink.StreamListener() {
            @Override public void onChunk(byte[] buf, int off, int len, long totalSent, long total)
                    throws IOException {
                if (cancel != null && cancel.isCancelled()) throw new IOException("上传已取消");
                sha256.update(buf, off, len);
                md5.update(buf, off, len);
                sent[0] = totalSent;
                if (progress != null) progress.onBytes(totalSent, total);
            }

            @Override public boolean isCancelled() {
                return cancel != null && cancel.isCancelled();
            }
        };

        try {
            // 2. 同目录短临时名流式写入（绝不 truncate 目标，避免 Launcher mmap 的 .so SIGBUS）。
            String uploadCmd = SafeUploadPolicy.uploadCommand(tmpDir, tmpPath);
            ssh.execWithInput(uploadCmd, input, fileSize, true, listener);
            if (sent[0] != fileSize) {
                throw new IOException("发送字节数不符：本地 " + fileSize + " B，实际写出 " + sent[0] + " B");
            }
            line(log, "  → 已流式写入 " + sent[0] + " B 到临时文件");

            // 3. 远端回读校验：sha256sum → md5sum → wc -c 自动降级。
            String shaHex = SafeUploadPolicy.hex(sha256.digest());
            String md5Hex = SafeUploadPolicy.hex(md5.digest());
            String remoteChecksum = ssh.shellChecked(SafeUploadPolicy.verifyCommand(tmpPath));
            SafeUploadPolicy.Checksum ck = SafeUploadPolicy.verifyChecksum(
                    remoteChecksum, shaHex, md5Hex, sent[0]);
            line(log, "  ✓ 完整性校验通过：" + ck.kind + " " + ck.value);

            // 4. chmod + 原子 mv + sync；失败时远端脚本自行 rm -f 临时文件。
            String finalizeOut = ssh.shellChecked(
                    SafeUploadPolicy.finalizeCommand(tmpPath, target, executable));
            line(log, "  ✓ 原子落盘：" + finalizeOut.trim());

            return new Result(target, tmpPath, sent[0], mode, ck.kind, ck.value);
        } catch (Exception e) {
            try {
                ssh.shellChecked(SafeUploadPolicy.cleanupCommand(tmpPath));
                line(log, "  已清理远端临时文件：" + tmpPath);
            } catch (Exception cleanup) {
                line(log, "  ⚠ 远端临时文件清理失败（" + tmpPath + "）：" + cleanup.getMessage());
            }
            if (e instanceof IOException) throw (IOException) e;
            if (e instanceof RuntimeException) throw (RuntimeException) e;
            throw new IOException(e);
        }
    }

    private static String fmtMiB(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0));
    }

    private static void line(Log log, String s) {
        if (log != null) log.line(s);
    }
}
