package com.github.speedhunter.harukaze;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ADB over TCP 客户端 — 复刻 ZeeCare 的 {@code com.cfmoto.zeehoota.adb.ADBClient}，
 * 但增加二进制安全的 {@link #shellRaw}：ZeeCare 的 shell() 把 payload 转成 UTF-8 String，
 * 会破坏 dd/cat 出来的块设备字节；这里直接把原始 payload 写进 OutputStream。
 *
 * <p>只实现 dump 需要的三条能力：connect(CNXN) / shell(文本) / shellRaw(二进制)。
 * push/pull 的 sync: 协议未实现（dump 走 shell 的 stdout 流式回传）。</p>
 */
public final class AdbClient implements ShellLink {
    private static final int MAX_PAYLOAD = 0x100000; // ZeeCare ADB_MAX_PAYLOAD_SIZE
    private static final int CONNECT_TIMEOUT_MS = 5000;

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final AtomicInteger nextLocalId = new AtomicInteger(1);
    private volatile int maxPayload = MAX_PAYLOAD;
    private volatile String banner = "";

    public AdbClient(String host, int port, int readTimeoutMs) throws IOException {
        socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.setKeepAlive(true);
        socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        socket.setSoTimeout(readTimeoutMs);
        in = socket.getInputStream();
        out = socket.getOutputStream();
    }

    /** CNXN 握手：发 host::\\0，期望回 CNXN（车端无 AUTH）。 */
    public void handshake() throws IOException {
        send(cnxn());
        AdbPacket reply = readPacket();
        if (reply.command == AdbPacket.CMD_AUTH) {
            throw new IOException("车端要求 ADB RSA 鉴权(AUTH) — 本工具不支持；"
                    + "该车可能不是无鉴权 adbd，或不在 OTA 模式");
        }
        if (reply.command != AdbPacket.CMD_CNXN) {
            throw new IOException("握手失败：期望 CNXN(0x4e584e43)，收到 0x"
                    + Integer.toHexString(reply.command));
        }
        if (reply.arg1 > 0 && reply.arg1 < maxPayload) maxPayload = reply.arg1;
        banner = new String(reply.payload, StandardCharsets.UTF_8);
    }

    /** CNXN payload 必须是 host::\\0（ZeeCare 手工补 0），单独构造避免混淆。 */
    private AdbPacket cnxn() {
        byte[] raw = "host::".getBytes(StandardCharsets.UTF_8);
        byte[] z = new byte[raw.length + 1];
        System.arraycopy(raw, 0, z, 0, raw.length);
        z[raw.length] = 0;
        return new AdbPacket(AdbPacket.CMD_CNXN, 0x01000001, maxPayload, z);
    }

    public String getBanner() { return banner; }

    /** 文本 shell（用于 cat /proc/mounts、id 等），UTF-8 解码。 */
    @Override public String shell(String command) throws IOException {
        final StringBuilder sb = new StringBuilder();
        shellStream(command, (buf, off, len) -> sb.append(new String(buf, off, len, StandardCharsets.UTF_8)));
        return sb.toString();
    }

    /**
     * 二进制安全 shell：把 stdout 原始字节直接写入 {@code sink}。
     * 用于 {@code dd if=/dev/blockromX} / {@code cat /dev/mtdX} 这类分区镜像回传。
     *
     * @return 实际收到的字节数
     */
    @Override public long shellRaw(String command, ByteSink sink) throws IOException {
        final long[] total = {0};
        shellStream(command, (buf, off, len) -> {
            sink.write(buf, off, len);
            total[0] += len;
        });
        return total[0];
    }

    /** shell 通用循环：OPEN → 收 WRTE 回 OKAY → 遇 CLSE 结束。 */
    private void shellStream(String command, ByteSink sink) throws IOException {
        int localId = nextLocalId.getAndIncrement();
        send(AdbPacket.text(AdbPacket.CMD_OPEN, localId, 0, "shell:" + command));

        boolean opened = false;
        int remoteId = -1;
        for (int guard = 0; guard < 64; guard++) {
            AdbPacket p = readPacket();
            if (p.arg1 != localId && p.arg0 != localId) continue; // 不是本流的包，丢弃
            if (p.command == AdbPacket.CMD_OKAY && !opened) {
                opened = true;
                remoteId = p.arg0;
                break;
            }
            if (p.command == AdbPacket.CMD_CLSE) {
                throw new IOException("车端在 OPEN 阶段就关闭了 shell 流（命令不被允许？）: " + command);
            }
        }
        if (!opened) throw new IOException("shell OPEN 未收到 OKAY: " + command);

        while (true) {
            AdbPacket p = readPacket();
            // 车端 WRTE 的 arg1 = localId，arg0 = remoteId；兼容只匹配其中一端
            if (p.arg1 != localId && p.arg0 != remoteId) continue;
            if (p.command == AdbPacket.CMD_WRTE) {
                if (p.payload.length > 0) sink.write(p.payload, 0, p.payload.length);
                send(new AdbPacket(AdbPacket.CMD_OKAY, localId, remoteId, null));
            } else if (p.command == AdbPacket.CMD_CLSE) {
                send(new AdbPacket(AdbPacket.CMD_CLSE, localId, remoteId, null));
                return;
            }
        }
    }

    private void send(AdbPacket p) throws IOException {
        byte[] data = p.serialize();
        out.write(data);
        out.flush();
    }

    private AdbPacket readPacket() throws IOException {
        byte[] head = new byte[24];
        readFully(head);
        int len;
        try {
            len = AdbPacket.payloadLen(head);
        } catch (AdbPacket.IOExceptionCompat e) {
            throw new IOException(e.getMessage());
        }
        byte[] payload = new byte[len];
        readFully(payload);
        return AdbPacket.parse(head, payload);
    }

    private void readFully(byte[] b) throws IOException {
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n < 0) throw new IOException("ADB 连接被对端关闭（读到的字节不足）");
            off += n;
        }
    }

    /** 轻量 TCP 探测：不建 ADB 会话，只看端口是否 OPEN。 */
    public static boolean probe(String host, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public void close() {
        try { socket.close(); } catch (IOException ignored) { }
    }
}
