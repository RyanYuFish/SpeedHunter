package com.github.speedhunter.harukaze;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/** 私人车辆 SSH 全路径文件管理器后端（复用 HaruLinkHub 中的活动会话）。 */
public final class SshFileBackend implements RemoteFileBackend {

    private SshLink requireSsh() throws IOException {
        SshLink s = HaruLinkHub.activeSsh();
        if (s == null) {
            throw new IOException("SSH 未连接，请先在 HaruKaze 页面点击「一键连接 SSH」");
        }
        return s;
    }

    @Override public String channelId() { return ID_SSH; }
    @Override public String channelTitle() {
        SshLink s = HaruLinkHub.activeSsh();
        return s == null ? "SSH 全路径" : "SSH :" + s.getPort();
    }
    @Override public String rootDir() { return SafeUploadPolicy.USERDATA_PREFIX; }
    @Override public boolean supportsChmod() { return true; }
    @Override public boolean supportsArbitraryPath() { return true; }

    @Override
    public List<RemoteFileItem> list(String absDir, Log log) throws IOException {
        SshLink ssh = requireSsh();
        List<RemoteFileItem> items = ssh.listDir(absDir);
        if (log != null) log.line("✓ SSH 已列出 " + absDir + "（" + items.size() + " 项）");
        return items;
    }

    @Override
    public long download(String absPath, OutputStream out, Progress progress, Log log) throws IOException {
        SshLink ssh = requireSsh();
        final long[] total = {0};
        long bytes = ssh.downloadFile(absPath, (buf, off, len) -> {
            out.write(buf, off, len);
            total[0] += len;
            if (progress != null) progress.onBytes(total[0], -1);
        });
        out.flush();
        if (log != null) log.line("✓ SSH 已导出 " + absPath + "（" + bytes + " B）");
        return bytes;
    }

    @Override
    public long upload(String absDir, String fileName, InputStream in, long fileSize,
                       File stagedTempFile, Progress progress, Cancel cancel, Log log) throws IOException {
        SshLink ssh = requireSsh();
        String base = absDir.endsWith("/") ? absDir : absDir + "/";
        String target = base + fileName;
        SafeUploadEngine.Result res = SafeUploadEngine.upload(
                ssh, in, fileSize, target, false, true,
                progress == null ? null : progress::onBytes,
                cancel == null ? null : cancel::isCancelled,
                log == null ? null : log::line);
        return res.bytes;
    }

    @Override
    public void mkdir(String absDir, Log log) throws IOException {
        SshLink ssh = requireSsh();
        String created = ssh.mkdir(absDir);
        if (log != null) log.line("✓ SSH 已创建目录 " + created);
    }

    @Override
    public void delete(String absPath, boolean recursive, Log log) throws IOException {
        SshLink ssh = requireSsh();
        String out = ssh.delete(absPath, recursive);
        if (!"GONE".equals(out)) {
            throw new IOException("删除未确认（远端返回：" + out + "）");
        }
        if (log != null) log.line("✓ SSH 已删除 " + absPath);
    }

    @Override
    public String chmod(String absPath, String mode, Log log) throws IOException {
        SshLink ssh = requireSsh();
        String actual = ssh.chmod(absPath, mode);
        if (log != null) log.line("✓ chmod " + mode + " " + absPath + "（回读 " + actual + "）");
        return actual;
    }
}
