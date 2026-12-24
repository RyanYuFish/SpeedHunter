package com.github.speedhunter.harukaze;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.KeyPair;
import com.jcraft.jsch.Session;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 私人车辆全功能 SSH 链路（dropbear，支持任意端口如 22 / 443，root + 无口令 OpenSSH Ed25519 私钥）。
 *
 * <p>已移除任何硬编码个人公钥白名单，接受任意经 SAF 导入的合法无口令 {@code ssh-ed25519} 私钥。
 * 不使用 {@code java.util.Base64}，完全兼容 {@code minSdk 24}。</p>
 */
public final class SshLink implements ShellLink {

    public interface Log { void line(String s); }

    public interface StreamListener {
        void onChunk(byte[] buf, int off, int len, long sent, long total) throws IOException;
        boolean isCancelled();
    }

    public static final class KeySummary {
        public final String type;
        public final String sha256Fingerprint;

        public KeySummary(String type, String sha256Fingerprint) {
            this.type = type;
            this.sha256Fingerprint = sha256Fingerprint;
        }
    }

    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int CHANNEL_TIMEOUT_MS = 8000;

    private Session session;
    private String fingerprint = "";
    private String serverVersion = "";
    private String lastHost;
    private int lastPort;
    private String lastUser;
    private String lastKeyPath;
    private String lastPassphrase;
    private Log lastLog;

    /** Android 平台 BC Provider 冲突的标准解法：移除系统裁剪版，装入完整 bcprov。 */
    public static void installBouncyCastle() {
        try {
            java.security.Security.removeProvider("BC");
        } catch (Throwable ignored) { }
        try {
            java.security.Security.insertProviderAt(
                    new org.bouncycastle.jce.provider.BouncyCastleProvider(), 1);
        } catch (Throwable ignored) { }
    }

    /**
     * 校验私钥为无口令 OpenSSH {@code ssh-ed25519} 私钥，不做硬编码个人公钥白名单限制。
     * @return 类型与 SHA-256 指纹（仅用于 UI 展示，不暴露密钥内容）
     */
    public static KeySummary validateEd25519Key(String path) throws IOException {
        installBouncyCastle();
        KeyPair kp = null;
        try {
            kp = KeyPair.load(new JSch(), path);
            if (kp == null) {
                throw new IOException("私钥无法解析（须无口令 OpenSSH Ed25519 格式）");
            }
            if (kp.isEncrypted()) {
                throw new IOException("私钥带口令，当前版本不支持");
            }
            String type = kp.getKeyTypeString();
            if (!"ssh-ed25519".equals(type)) {
                throw new IOException("私钥类型错误：" + type + "；仅接受 ssh-ed25519");
            }
            byte[] pubBlob = kp.getPublicKeyBlob();
            String fp = sha256Base64NoPad(pubBlob);
            return new KeySummary(type, "SHA256:" + fp);
        } catch (JSchException e) {
            throw new IOException("私钥无法解析（须无口令 OpenSSH 格式）: " + e.getMessage(), e);
        } finally {
            if (kp != null) kp.dispose();
        }
    }

    private static String sha256Base64NoPad(byte[] data) throws IOException {
        try {
            byte[] dig = MessageDigest.getInstance("SHA-256").digest(data);
            return android.util.Base64.encodeToString(
                    dig, android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        } catch (Exception e) {
            throw new IOException("计算公钥指纹失败: " + e.getMessage(), e);
        }
    }

    public void connect(String host, int port, String user, String keyPath,
                        String passphrase, Log log) throws IOException {
        if (port < 1 || port > 65535) {
            throw new IOException("SSH 端口超出范围（1..65535）：" + port);
        }
        installBouncyCastle();
        JSch jsch = new JSch();
        try {
            jsch.addIdentity(keyPath, passphrase);
        } catch (JSchException e) {
            throw new IOException("私钥加载失败（须 OpenSSH 格式 ed25519）: " + e.getMessage(), e);
        }
        lastHost = host;
        lastPort = port;
        lastUser = user;
        lastKeyPath = keyPath;
        lastPassphrase = passphrase;
        lastLog = log;
        try {
            session = jsch.getSession(user, host, port);
            session.setConfig("StrictHostKeyChecking", "no");
            session.setConfig("PreferredAuthentications", "publickey");
            // dropbear 2024.86 server-sig-algs 兼容：关闭过滤并锁定 ssh-ed25519
            session.setConfig("enable_server_sig_algs", "no");
            session.setConfig("PubkeyAcceptedAlgorithms", "ssh-ed25519");
            session.setServerAliveInterval(15000);
            session.setServerAliveCountMax(4);
            session.connect(CONNECT_TIMEOUT_MS);
        } catch (JSchException e) {
            session = null;
            throw new IOException("SSH 连接失败（" + host + ":" + port + "）: " + e.getMessage(), e);
        }
        serverVersion = session.getServerVersion() == null ? "?" : session.getServerVersion();
        HostKey hk = session.getHostKey();
        fingerprint = hk == null ? "?" : hk.getFingerPrint(jsch);
        if (log != null) {
            log.line("  server: " + serverVersion);
            log.line("  host key (" + (hk == null ? "?" : hk.getType()) + "): " + fingerprint);
        }
    }

    public boolean isConnected() {
        return session != null && session.isConnected();
    }

    public String getHost() { return lastHost; }
    public int getPort() { return lastPort; }
    public String getUser() { return lastUser; }
    public String getFingerprint() { return fingerprint; }
    public String getServerVersion() { return serverVersion; }

    public ChannelShell openShell(int cols, int rows) throws IOException {
        ensureConnected();
        try {
            ChannelShell ch = (ChannelShell) session.openChannel("shell");
            ch.setPtyType("vt100", cols, rows, 0, 0);
            ch.connect(CHANNEL_TIMEOUT_MS);
            return ch;
        } catch (JSchException e) {
            throw new IOException("打开 shell 通道失败: " + e.getMessage(), e);
        }
    }

    @Override
    public String shell(String command) throws IOException {
        final StringBuilder sb = new StringBuilder();
        exec(command, (buf, off, len) ->
                sb.append(new String(buf, off, len, StandardCharsets.UTF_8)));
        return sb.toString();
    }

    @Override
    public long shellRaw(String command, ByteSink sink) throws IOException {
        return execCounted(command, sink, false);
    }

    @Override
    public long shellRawChecked(String command, ByteSink sink) throws IOException {
        return execCounted(command, sink, true);
    }

    public String shellChecked(String command) throws IOException {
        StringBuilder sb = new StringBuilder();
        exec(command, (buf, off, len) ->
                sb.append(new String(buf, off, len, StandardCharsets.UTF_8)), true);
        return sb.toString();
    }

    private long execCounted(String command, ByteSink sink, boolean checkExit) throws IOException {
        final long[] total = {0};
        exec(command, (buf, off, len) -> {
            sink.write(buf, off, len);
            total[0] += len;
        }, checkExit);
        return total[0];
    }

    public static String readFileCommand(String path) throws IOException {
        if (path == null || !path.startsWith("/") || path.endsWith("/")) {
            throw new IOException("请输入绝对文件路径");
        }
        String quoted = SafeUploadPolicy.shellSingleQuote(path);
        return "test -f " + quoted + " && cat " + quoted;
    }

    public long downloadFile(String path, ByteSink sink) throws IOException {
        final long[] total = {0};
        exec(readFileCommand(path), (buf, off, len) -> {
            if (Thread.currentThread().isInterrupted()) throw new IOException("导出已取消");
            sink.write(buf, off, len);
            total[0] += len;
        }, false, true);
        return total[0];
    }

    /** 列出任意远端目录条目（busybox stat 优先，失败退回 ls -p1a）。 */
    public List<RemoteFileItem> listDir(String dir) throws IOException {
        String normalized = dir == null || dir.isEmpty() ? "/" : dir;
        if (!normalized.startsWith("/")) {
            throw new IOException("请输入绝对目录路径：" + normalized);
        }
        String q = SafeUploadPolicy.shellSingleQuote(normalized);
        String cmd = "cd " + q + " 2>/dev/null || exit 1; for f in .[!.]* *; do "
                + "case \"$f\" in .|..) continue;; esac; [ -e \"$f\" ] || continue; "
                + "if [ -d \"$f\" ]; then printf 'D\\t0\\t%s\\t%s\\n' "
                + "\"$(stat -c %a \"$f\" 2>/dev/null || echo -)\" \"$f\"; "
                + "else printf 'F\\t%s\\t%s\\t%s\\n' "
                + "\"$(stat -c %s \"$f\" 2>/dev/null || echo 0)\" "
                + "\"$(stat -c %a \"$f\" 2>/dev/null || echo -)\" \"$f\"; fi; done";
        String out = shell(cmd);
        List<RemoteFileItem> dirs = new ArrayList<>();
        List<RemoteFileItem> files = new ArrayList<>();
        for (String raw : out.split("\n")) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.isEmpty()) continue;
            String[] f = line.split("\t", 4);
            if (f.length < 4) continue;
            boolean isDir = "D".equals(f[0].trim());
            long size = 0;
            try { size = Long.parseLong(f[1].trim()); } catch (NumberFormatException ignored) { }
            String mode = "-".equals(f[2].trim()) ? null : f[2].trim();
            RemoteFileItem item = new RemoteFileItem(f[3], isDir, size, mode, false);
            if (isDir) dirs.add(item);
            else files.add(item);
        }
        if (dirs.isEmpty() && files.isEmpty()) {
            String fallback = shell("ls -p1a " + q + " 2>/dev/null");
            for (String raw : fallback.split("\n")) {
                String name = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
                if (name.isEmpty() || ".".equals(name) || "..".equals(name)) continue;
                boolean isDir = name.endsWith("/");
                if (isDir) name = name.substring(0, name.length() - 1);
                RemoteFileItem item = new RemoteFileItem(name, isDir, 0, null, false);
                if (isDir) dirs.add(item);
                else files.add(item);
            }
        }
        dirs.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        files.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        List<RemoteFileItem> merged = new ArrayList<>(dirs.size() + files.size());
        merged.addAll(dirs);
        merged.addAll(files);
        return merged;
    }

    public String mkdir(String path) throws IOException {
        String target = SafeUploadPolicy.validateUserdataPath(path);
        shellChecked(SafeUploadPolicy.mkdirCommand(target));
        return target;
    }

    public String chmod(String path, String mode) throws IOException {
        String target = SafeUploadPolicy.validateUserdataPath(path);
        return shellChecked(SafeUploadPolicy.chmodCommand(target, mode)).trim();
    }

    public String delete(String path, boolean recursive) throws IOException {
        String target = SafeUploadPolicy.validateUserdataPath(path);
        return shellChecked(SafeUploadPolicy.deleteCommand(target, recursive)).trim();
    }

    public String execWithInput(String command, InputStream input, long total,
                                boolean checkExit, StreamListener listener) throws IOException {
        ensureConnected();
        ChannelExec ch = null;
        Thread drainer = null;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        AtomicReference<Throwable> drainError = new AtomicReference<>();
        try {
            ch = (ChannelExec) session.openChannel("exec");
            ch.setCommand(command);
            ch.setInputStream(null);
            ch.setErrStream(null);
            final InputStream stdout = ch.getInputStream();
            drainer = new Thread(() -> {
                try {
                    byte[] b = new byte[16384];
                    int n;
                    while ((n = stdout.read(b)) > 0) captured.write(b, 0, n);
                } catch (Throwable t) {
                    drainError.set(t);
                }
            }, "sh-exec-drain");
            drainer.setDaemon(true);
            ch.connect(CHANNEL_TIMEOUT_MS);
            drainer.start();

            OutputStream stdin = ch.getOutputStream();
            byte[] buf = new byte[32768];
            long sent = 0;
            int n;
            while ((n = input.read(buf)) > 0) {
                if (listener != null && listener.isCancelled()) throw new IOException("上传已取消");
                if (listener != null) listener.onChunk(buf, 0, n, sent + n, total);
                stdin.write(buf, 0, n);
                sent += n;
            }
            stdin.flush();
            stdin.close();

            try {
                drainer.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("等待远端输出结束被中断", e);
            }
            if (drainer.isAlive()) throw new IOException("远端命令输出读取超时：" + command);
            Throwable de = drainError.get();
            if (de != null) throw new IOException("读取远端命令输出失败：" + de.getMessage(), de);
            if (checkExit) {
                int status = ch.getExitStatus();
                if (status > 0) throw new IOException("远端命令退出码 " + status + "：" + command);
            }
            return new String(captured.toByteArray(), StandardCharsets.UTF_8);
        } catch (JSchException e) {
            throw new IOException("SSH exec 通道失败: " + e.getMessage(), e);
        } finally {
            if (ch != null) ch.disconnect();
        }
    }

    private void exec(String command, ByteSink sink) throws IOException {
        exec(command, sink, false, false);
    }

    private void exec(String command, ByteSink sink, boolean checkExit) throws IOException {
        exec(command, sink, checkExit, false);
    }

    private void exec(String command, ByteSink sink, boolean checkExit, boolean requireExit) throws IOException {
        ensureConnected();
        ChannelExec ch = null;
        try {
            ch = (ChannelExec) session.openChannel("exec");
            ch.setCommand(command);
            ch.setInputStream(null);
            ch.setErrStream(null);
            InputStream in = ch.getInputStream();
            ch.connect(CHANNEL_TIMEOUT_MS);
            byte[] buf = new byte[16384];
            while (true) {
                int n = in.read(buf);
                if (n < 0) break;
                if (n > 0) sink.write(buf, 0, n);
            }
            if (requireExit) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                while (ch.getExitStatus() < 0 && ch.isConnected() && System.nanoTime() < deadline) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("导出已取消", e);
                    }
                }
                int status = ch.getExitStatus();
                if (status < 0) throw new IOException("SSH 未确认文件读取完成");
                if (status != 0) throw new IOException("车辆无法读取该文件（退出码 " + status + "）");
            } else if (checkExit) {
                int status = ch.getExitStatus();
                if (status > 0) throw new IOException("远端命令退出码 " + status + "：" + command);
            }
        } catch (JSchException e) {
            throw new IOException("exec 通道失败: " + e.getMessage(), e);
        } finally {
            if (ch != null) ch.disconnect();
        }
    }

    private void ensureConnected() throws IOException {
        if (isConnected()) return;
        if (lastHost == null) throw new IOException("SSH 会话已断开，请重新连接");
        final long[] delays = {2000, 12000, 30000};
        IOException last = null;
        for (int round = 0; round <= delays.length; round++) {
            final int attemptNo = round + 1;
            try {
                if (session != null) {
                    try { session.disconnect(); } catch (Throwable ignored) { }
                    session = null;
                }
                connect(lastHost, lastPort, lastUser, lastKeyPath, lastPassphrase,
                        s -> { if (lastLog != null) lastLog.line("  [重连" + attemptNo + "] " + s); });
                return;
            } catch (IOException e) {
                last = e;
                if (round == delays.length) break;
                if (lastLog != null) {
                    lastLog.line("  [重连] 第 " + attemptNo + " 次失败：" + e.getMessage()
                            + "；" + (delays[round] / 1000) + "s 后再试");
                }
                try {
                    Thread.sleep(delays[round]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new IOException("SSH 会话已断开且自动重连失败：" + (last == null ? "" : last.getMessage()), last);
    }

    @Override
    public void close() {
        if (session != null) {
            session.disconnect();
            session = null;
        }
    }
}
