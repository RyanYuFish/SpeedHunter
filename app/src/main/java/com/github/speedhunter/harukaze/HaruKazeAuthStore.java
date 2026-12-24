package com.github.speedhunter.harukaze;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Local-only AUTH material. Public key is optional; private key never leaves the phone. */
public final class HaruKazeAuthStore {
    private static final String PREFS = "harukaze_auth";
    private static final String KEY_URI = "keyUri";
    private static final String PUB_URI = "pubUri";
    private static final int MAX_KEY_BYTES = 32 * 1024;

    private HaruKazeAuthStore() { }

    public static void saveKeyUri(Context context, Uri uri) throws IOException {
        byte[] pem = readUri(context, uri, MAX_KEY_BYTES);
        HaruKazeAuthKey.Key parsed = null;
        try {
            parsed = HaruKazeAuthKey.parsePrivateKey(pem);
            signer(context, parsed); // reject a key that does not match the selected verifier
            prefs(context).edit().putString(KEY_URI, uri.toString()).apply();
        } finally {
            if (parsed != null) parsed.destroy();
            Arrays.fill(pem, (byte) 0);
        }
    }

    public static void savePublicKeyUri(Context context, Uri uri) throws IOException {
        byte[] raw = readUri(context, uri, MAX_KEY_BYTES);
        try {
            HaruKazeAuthKey.parseVerifierPublic(new String(raw, StandardCharsets.UTF_8));
            prefs(context).edit().putString(PUB_URI, uri.toString()).apply();
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    public static boolean hasPrivateKey(Context context) {
        String value = prefs(context).getString(KEY_URI, null);
        return value != null && !value.isEmpty();
    }

    public static boolean hasPublicKey(Context context) {
        String value = prefs(context).getString(PUB_URI, null);
        return value != null && !value.isEmpty();
    }

    public static boolean isUsingDefaultKey(Context context) {
        return !hasPrivateKey(context) && !hasPublicKey(context);
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(KEY_URI).remove(PUB_URI).apply();
    }

    public static HaruKazeAuthKey.Key load(Context context) throws IOException {
        String value = prefs(context).getString(KEY_URI, null);
        if (value == null || value.isEmpty()) {
            if (!hasPublicKey(context)) {
                return HaruKazeAuthKey.defaultPublicKey();
            }
            throw new IOException("已导入自定义公钥，请导入对应的无口令 OpenSSH Ed25519 私钥，或点击「恢复默认」");
        }
        byte[] pem = readUri(context, Uri.parse(value), MAX_KEY_BYTES);
        try {
            return HaruKazeAuthKey.parsePrivateKey(pem);
        } finally {
            Arrays.fill(pem, (byte) 0);
        }
    }

    /** Imported public key if present; otherwise the public key embedded in hkd. */
    public static byte[] loadPublicKey(Context context) throws IOException {
        String value = prefs(context).getString(PUB_URI, null);
        if (value == null || value.isEmpty()) {
            return HaruKazeAuthKey.parseVerifierPublic(HaruKazeAuthKey.DEFAULT_PUBLIC_B64);
        }
        byte[] raw = readUri(context, Uri.parse(value), MAX_KEY_BYTES);
        try {
            return HaruKazeAuthKey.parseVerifierPublic(new String(raw, StandardCharsets.UTF_8));
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    public static HaruKazeClient.Signer signer(Context context, HaruKazeAuthKey.Key key) throws IOException {
        byte[] verifier = loadPublicKey(context);
        if (!Arrays.equals(verifier, key.publicKey())) {
            throw new IOException("导入的私钥与当前车机公钥不匹配");
        }
        return message -> HkEd25519.signHkd(message, key.seed(), verifier);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static byte[] readUri(Context context, Uri uri, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法读取选定的密钥文件");
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() + n > max) throw new IOException("密钥文件超过 " + max + " B");
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }
}
