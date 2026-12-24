package com.github.speedhunter.harukaze;

import java.nio.charset.StandardCharsets;

/**
 * ADB 协议帧 — 精确复刻 ZeeCare v1.1.1 的 {@code com.cfmoto.zeehoota.adb.ADBPacket}。
 *
 * <p>24 字节小端头：[command, arg0, arg1, payloadLen, checksum, magic] + payload。
 * checksum = payload 各字节之和(注意：非标准 ADB，只累加 payload)；magic = ~command。</p>
 *
 * <p>常量取自反编译 smali（classes2.dex），不是凭记忆写的：
 * CMD_CNXN=0x4e584e43 / OPEN=0x4e45504f / WRTE=0x45545257 /
 * OKAY=0x59414b4f / CLSE=0x45534c43 / AUTH=0x48545541。
 * 车端 adbd 无鉴权（不回 AUTH），握手直接回 CNXN。</p>
 */
final class AdbPacket {
    static final int CMD_AUTH = 0x48545541;
    static final int CMD_CLSE = 0x45534c43;
    static final int CMD_CNXN = 0x4e584e43;
    static final int CMD_OKAY = 0x59414b4f;
    static final int CMD_OPEN = 0x4e45504f;
    static final int CMD_WRTE = 0x45545257;

    final int command;
    final int arg0;
    final int arg1;
    final byte[] payload;

    AdbPacket(int command, int arg0, int arg1, byte[] payload) {
        this.command = command;
        this.arg0 = arg0;
        this.arg1 = arg1;
        this.payload = payload == null ? new byte[0] : payload;
    }

    static AdbPacket text(int command, int arg0, int arg1, String s) {
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        byte[] z = new byte[raw.length + 1];
        System.arraycopy(raw, 0, z, 0, raw.length);
        z[raw.length] = 0; // C 字符串终止符 — ZeeCare connect/openDestination 都带
        return new AdbPacket(command, arg0, arg1, z);
    }

    byte[] serialize() {
        byte[] out = new byte[24 + payload.length];
        putInt(out, 0, command);
        putInt(out, 4, arg0);
        putInt(out, 8, arg1);
        putInt(out, 12, payload.length);
        int sum = 0;
        for (byte b : payload) sum += (b & 0xFF);
        putInt(out, 16, sum);
        putInt(out, 20, ~command);
        System.arraycopy(payload, 0, out, 24, payload.length);
        return out;
    }

    /** 从 24 字节头解析出长度（调用方再读 payload）。 */
    static int payloadLen(byte[] head) {
        if (head.length < 24) throw new IllegalArgumentException("ADB 头不足 24 字节");
        int magic = getInt(head, 20);
        int cmd = getInt(head, 0);
        if (magic != ~cmd) {
            throw new IOExceptionCompat("ADB magic 校验失败: cmd=0x" + Integer.toHexString(cmd)
                    + " magic=0x" + Integer.toHexString(magic) + "（车端可能不是这套 ADB 实现）");
        }
        int len = getInt(head, 12);
        if (len < 0 || len > 64 * 1024 * 1024) {
            throw new IOExceptionCompat("ADB payload 长度异常: " + len);
        }
        return len;
    }

    static AdbPacket parse(byte[] head, byte[] payload) {
        return new AdbPacket(getInt(head, 0), getInt(head, 4), getInt(head, 8), payload);
    }

    private static void putInt(byte[] b, int off, int v) {
        b[off]     = (byte) (v       );
        b[off + 1] = (byte) (v >>>  8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    private static int getInt(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    /** 免受检异常声明的 IOException（保持调用处代码简洁）。 */
    static final class IOExceptionCompat extends RuntimeException {
        IOExceptionCompat(String m) { super(m); }
    }
}
