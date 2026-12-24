package com.github.speedhunter.harukaze;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * HaruKaze / 私人 SSH 维护通道本地偏好与私钥存储（与 10088 公版密钥槽严格隔离）。
 */
public final class HaruLinkPrefs {

    public static final int DEFAULT_SSH_PORT = 22;
    public static final int PRESET_SSH_PORT_ALT = 443;
    public static final String DEFAULT_HOST = "192.168.0.1";
    public static final String DEFAULT_SSH_USER = "root";

    private static final String PREFS = "harukaze_link";
    private static final String KEY_HOST = "host";
    private static final String KEY_SSH_PORT = "ssh_port";
    private static final String KEY_SSH_USER = "ssh_user";
    private static final String KEY_SSH_FP = "ssh_key_fp";
    private static final String KEY_SAF_DIR = "saf_dir";

    private HaruLinkPrefs() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String host(Context ctx) {
        String h = prefs(ctx).getString(KEY_HOST, DEFAULT_HOST);
        return h == null || h.trim().isEmpty() ? DEFAULT_HOST : h.trim();
    }

    public static void setHost(Context ctx, String host) {
        String v = host == null ? "" : host.trim();
        prefs(ctx).edit().putString(KEY_HOST, v.isEmpty() ? DEFAULT_HOST : v).apply();
    }

    public static int sshPort(Context ctx) {
        int p = prefs(ctx).getInt(KEY_SSH_PORT, DEFAULT_SSH_PORT);
        return (p >= 1 && p <= 65535) ? p : DEFAULT_SSH_PORT;
    }

    public static void setSshPort(Context ctx, int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("端口须在 1..65535 之间");
        prefs(ctx).edit().putInt(KEY_SSH_PORT, port).apply();
    }

    public static String sshUser(Context ctx) {
        String u = prefs(ctx).getString(KEY_SSH_USER, DEFAULT_SSH_USER);
        return u == null || u.trim().isEmpty() ? DEFAULT_SSH_USER : u.trim();
    }

    public static void setSshUser(Context ctx, String user) {
        String v = user == null ? "" : user.trim();
        prefs(ctx).edit().putString(KEY_SSH_USER, v.isEmpty() ? DEFAULT_SSH_USER : v).apply();
    }

    public static File sshKeyFile(Context ctx) {
        return new File(new File(ctx.getFilesDir(), "harukaze"), "ssh_ed25519");
    }

    public static boolean hasSshKey(Context ctx) {
        File f = sshKeyFile(ctx);
        return f.isFile() && f.length() > 0;
    }

    public static String sshKeyFingerprint(Context ctx) {
        return prefs(ctx).getString(KEY_SSH_FP, "");
    }

    /** 通过 SAF 导入任意无口令 OpenSSH Ed25519 私钥到 App 私有目录（0600）。 */
    public static SshLink.KeySummary importSshKey(Context ctx, Uri uri) throws IOException {
        File dir = sshKeyFile(ctx).getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建密钥目录：" + dir);
        }
        File staging = new File(ctx.getCacheDir(), "ssh-key-import.tmp");
        try {
            try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(staging)) {
                if (in == null) throw new IOException("无法读取所选私钥文件");
                byte[] buf = new byte[4096];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 32 * 1024) throw new IOException("私钥文件过大（上限 32 KiB）");
                    out.write(buf, 0, n);
                }
            }
            SshLink.KeySummary summary = SshLink.validateEd25519Key(staging.getAbsolutePath());
            File dst = sshKeyFile(ctx);
            copyFile(staging, dst);
            dst.setReadable(false, false);
            dst.setWritable(false, false);
            dst.setExecutable(false, false);
            dst.setReadable(true, true);
            dst.setWritable(true, true);
            prefs(ctx).edit().putString(KEY_SSH_FP, summary.sha256Fingerprint).apply();
            return summary;
        } finally {
            try { staging.delete(); } catch (Throwable ignored) { }
        }
    }

    public static void clearSshKey(Context ctx) {
        File f = sshKeyFile(ctx);
        if (f.exists()) f.delete();
        prefs(ctx).edit().remove(KEY_SSH_FP).apply();
    }

    public static Uri safDir(Context ctx) {
        String s = prefs(ctx).getString(KEY_SAF_DIR, null);
        if (s == null || s.isEmpty()) return null;
        try {
            Uri uri = Uri.parse(s);
            for (android.content.UriPermission up : ctx.getContentResolver().getPersistedUriPermissions()) {
                if (up.getUri().equals(uri) && up.isWritePermission()) return uri;
            }
        } catch (Exception ignored) { }
        return null;
    }

    public static void setSafDir(Context ctx, Uri uri) {
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (uri == null) ed.remove(KEY_SAF_DIR);
        else ed.putString(KEY_SAF_DIR, uri.toString());
        ed.apply();
    }

    /** API 24 兼容文件拷贝（替代 java.nio.file.Files.copy）。 */
    public static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
