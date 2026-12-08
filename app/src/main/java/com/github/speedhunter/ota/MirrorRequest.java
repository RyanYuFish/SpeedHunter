package com.github.speedhunter.ota;

import java.net.URI;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Keep the original QR URL; EC's parser needs name/action, not just SSID. */
public final class MirrorRequest {
    private static final String MAC_PATTERN = "(?:[0-9A-F]{2}:){5}[0-9A-F]{2}";

    public final String url, name, action, ssid, mac, modelId, serial;
    public final boolean hasPassword;
    private MirrorRequest(String url, String name, String action, Map<String, String> query) {
        this.url = url;
        this.name = name;
        this.action = action;
        this.ssid = first(query, "ssid", "network");
        String rawMac = first(query, "mac", "p2pmac", "p2p_mac");
        this.mac = normalizeMac(rawMac);
        this.modelId = first(query, "modelid", "model_id", "model");
        this.serial = first(query, "sn", "serial");
        this.hasPassword = !(first(query, "pwd", "password") == null);
    }

    private static String first(Map<String, String> query, String... keys) {
        for (String key : keys) {
            String value = query.get(key);
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return null;
    }

    /** Normalize P2P MAC for exact peer matching. Invalid input is rejected at parse time. */
    public static String normalizeMac(String value) {
        if (value == null || value.trim().isEmpty()) return null;
        String mac = value.trim().replace('-', ':').toUpperCase(Locale.ROOT);
        if (!mac.matches(MAC_PATTERN))
            throw new IllegalArgumentException("二维码 P2P MAC 格式无效：" + value);
        return mac;
    }

    public static boolean macEquals(String a, String b) {
        String left = normalizeOrNull(a), right = normalizeOrNull(b);
        return left != null && left.equals(right);
    }

    /** UI P2P scan path: no QR URL needed, only the selected dashboard device. */
    public static MirrorRequest forPeer(String name, String mac) {
        Map<String, String> query = new HashMap<>();
        if (mac != null && !mac.trim().isEmpty()) query.put("mac", mac.trim());
        String peer = name == null || name.trim().isEmpty() ? "仪表" : name.trim();
        return new MirrorRequest(null, peer, "9", query);
    }

    private static String normalizeOrNull(String value) {
        try { return normalizeMac(value); }
        catch (IllegalArgumentException e) { return null; }
    }

    public static MirrorRequest parse(String input) {
        if (input == null || input.trim().isEmpty()) throw new IllegalArgumentException("请粘贴仪表完整投屏二维码 URL");
        String raw = input.trim();
        if (raw.length() > 8192) throw new IllegalArgumentException("二维码 URL 过长");
        try {
            URI uri = new URI(raw);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawQuery() == null)
                throw new IllegalArgumentException("需要带参数的 http/https 投屏二维码 URL");
            Map<String, String> query = new HashMap<>();
            for (String part : uri.getRawQuery().split("&")) {
                int equal = part.indexOf('=');
                if (equal < 0) continue;
                // Same value decoding as official QrResult.parseResult.
                // QR keys are case-insensitive in official/geometry parsers (e.g. p2pMac).
                String key = part.substring(0, equal).toLowerCase(Locale.ROOT);
                if (query.containsKey(key)) throw new IllegalArgumentException("二维码存在重复参数：" + key);
                query.put(key, URLDecoder.decode(part.substring(equal + 1), "UTF-8"));
            }
            String name = query.get("name"), action = query.get("action");
            if (name == null || name.trim().isEmpty() || name.length() > 128)
                throw new IllegalArgumentException("二维码缺少有效 name，SSID 不能替代 P2P 设备名称");
            if (action == null) throw new IllegalArgumentException("二维码缺少 action");
            if (!"wifi".equalsIgnoreCase(action)) {
                int bits;
                try { bits = Integer.parseInt(action); }
                catch (NumberFormatException e) { throw new IllegalArgumentException("二维码 action 无效"); }
                if (bits <= 0 || (bits & 8) == 0)
                    throw new IllegalArgumentException("二维码未声明 Wi-Fi P2P 能力，请使用仪表投屏二维码");
            }
            // Constructor normalizes and validates P2P MAC when present.
            return new MirrorRequest(raw, name.trim(), action, query);
        } catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("投屏二维码 URL 格式错误"); }
    }
}
