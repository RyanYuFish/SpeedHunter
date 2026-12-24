package com.github.speedhunter.harukaze;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 10088 公开通道文件管理器后端（对齐 hkd 0.9.2 / HaruLink 1.2.4，零 SSH/JSch 依赖）。
 * Phase 2 可直接迁移至 HaruLink。
 */
public final class HktpFileBackend implements RemoteFileBackend {

    private final Context context;
    private final String host;
    private final int port;

    public HktpFileBackend(Context context, String host) {
        this(context, host, HaruKazeClient.DEFAULT_PORT);
    }

    public HktpFileBackend(Context context, String host, int port) {
        this.context = context.getApplicationContext();
        this.host = host;
        this.port = port;
    }

    @Override public String channelId() { return ID_HKTP; }
    @Override public String channelTitle() { return "10088 公开通道"; }
    @Override public String rootDir() { return HaruKazeClient.HARUKAZE_ROOT_ABS; }
    @Override public boolean supportsChmod() { return false; }
    @Override public boolean supportsArbitraryPath() { return false; }

    private HaruKazeAuthKey.Key loadKey() throws IOException {
        return HaruKazeAuthStore.load(context);
    }

    @Override
    public List<RemoteFileItem> list(String absDir, Log log) throws IOException {
        HaruKazeAuthKey.Key key = loadKey();
        try {
            String rel = HaruKazeClient.normalizeRemoteDir(absDir);
            List<HaruKazeClient.FileEntry> entries = HaruKazeClient.listDir(
                    host, port, rel, HaruKazeAuthStore.signer(context, key),
                    log == null ? null : log::line);
            List<RemoteFileItem> out = new ArrayList<>(entries.size());
            for (HaruKazeClient.FileEntry e : entries) {
                String childRel = rel.isEmpty() ? e.name : rel + "/" + e.name;
                boolean prot = HaruKazeClient.isProtectedPath(childRel);
                out.add(new RemoteFileItem(e.name, e.dir, e.size, null, prot));
            }
            return out;
        } finally {
            key.destroy();
        }
    }

    @Override
    public long download(String absPath, OutputStream out, Progress progress, Log log) throws IOException {
        HaruKazeAuthKey.Key key = loadKey();
        try {
            HaruKazeClient.FileResult res = HaruKazeClient.fetchFile(
                    host, port, absPath, out, HaruKazeAuthStore.signer(context, key),
                    progress == null ? null : progress::onBytes,
                    log == null ? null : log::line);
            return res.transferred;
        } finally {
            key.destroy();
        }
    }

    @Override
    public long upload(String absDir, String fileName, InputStream in, long fileSize,
                       File stagedTempFile, Progress progress, Cancel cancel, Log log) throws IOException {
        if (fileSize <= 0 || fileSize > HaruKazeClient.MAX_FILE_BYTES) {
            throw new IOException("10088 单文件体积须在 1 B .. 8 MiB 之间");
        }
        String relDir = HaruKazeClient.normalizeRemoteDir(absDir);
        String targetAbs = relDir.isEmpty()
                ? HaruKazeClient.HARUKAZE_ROOT_ABS + fileName
                : HaruKazeClient.HARUKAZE_ROOT_ABS + relDir + "/" + fileName;
        File temp = stagedTempFile;
        boolean ownTemp = false;
        if (temp == null) {
            temp = File.createTempFile("hktp-up-", ".tmp", context.getCacheDir());
            ownTemp = true;
            try (OutputStream fos = new FileOutputStream(temp)) {
                byte[] buf = new byte[32768];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancel != null && cancel.isCancelled()) throw new IOException("上传已取消");
                    total += n;
                    if (total > HaruKazeClient.MAX_FILE_BYTES) {
                        throw new IOException("文件超过 8 MiB 上限");
                    }
                    fos.write(buf, 0, n);
                }
            }
        }
        HaruKazeAuthKey.Key key = loadKey();
        try {
            HaruKazeClient.FileResult res = HaruKazeClient.putFile(
                    host, port, targetAbs, temp, HaruKazeAuthStore.signer(context, key),
                    progress == null ? null : progress::onBytes,
                    log == null ? null : log::line);
            return res.transferred;
        } finally {
            key.destroy();
            if (ownTemp) { try { temp.delete(); } catch (Throwable ignored) { } }
        }
    }

    @Override
    public void mkdir(String absDir, Log log) throws IOException {
        HaruKazeAuthKey.Key key = loadKey();
        try {
            HaruKazeClient.mkdir(host, port, absDir, HaruKazeAuthStore.signer(context, key),
                    log == null ? null : log::line);
        } finally {
            key.destroy();
        }
    }

    @Override
    public void delete(String absPath, boolean recursive, Log log) throws IOException {
        HaruKazeAuthKey.Key key = loadKey();
        try {
            HaruKazeClient.deletePath(host, port, absPath, HaruKazeAuthStore.signer(context, key),
                    log == null ? null : log::line);
        } finally {
            key.destroy();
        }
    }

    @Override
    public String chmod(String absPath, String mode, Log log) throws IOException {
        throw new IOException("10088 公开通道不支持 chmod，请切换至 SSH 通道");
    }
}
