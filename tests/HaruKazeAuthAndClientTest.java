import com.github.speedhunter.harukaze.HaruKazeAuthKey;
import com.github.speedhunter.harukaze.HaruKazeClient;
import com.github.speedhunter.harukaze.HkEd25519;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class HaruKazeAuthAndClientTest {
    private static int count;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
        count++;
    }

    private static void rejects(RunnableEx r, String label) {
        try {
            r.run();
            throw new AssertionError("expected rejection: " + label);
        } catch (IOException expected) {
            count++;
        }
    }

    @FunctionalInterface
    interface RunnableEx {
        void run() throws IOException;
    }

    private static void sendFrame(DataOutputStream out, int chan, int cmd, byte[] body) throws IOException {
        out.writeByte('H');
        out.writeByte(chan);
        out.writeInt(cmd);
        out.writeInt(body.length);
        out.write(body);
        out.flush();
    }

    private static byte[] recvFrame(DataInputStream in) throws IOException {
        int magic = in.readUnsignedByte();
        if (magic != 'H') throw new IOException("bad magic " + magic);
        in.readUnsignedByte(); // chan
        in.readInt(); // cmd
        int len = in.readInt();
        byte[] body = new byte[len];
        in.readFully(body);
        return body;
    }

    public static void main(String[] args) throws Exception {
        // 1. HkEd25519 hash vector & deterministic 64-byte public-key signature
        String abc = HkEd25519.selfTestHashAbc();
        check(abc.length() == 128 && abc.matches("[0-9a-f]{128}"), "HkEd25519 hash abc format");

        HaruKazeAuthKey.Key defKey = HaruKazeAuthKey.defaultPublicKey();
        check(defKey.seed().length == 32 && defKey.publicKey().length == 32, "default public key sizes");
        byte[] verifier = HaruKazeAuthKey.parseVerifierPublic("ssh-ed25519 " + HaruKazeAuthKey.DEFAULT_PUBLIC_B64 + " public");
        check(Arrays.equals(verifier, defKey.publicKey()), "default public key matches ssh-ed25519 line");
        byte[] challenge = ("HKTP1-AUTH:" + "a".repeat(64)).getBytes(StandardCharsets.US_ASCII);
        byte[] sig1 = HkEd25519.signHkd(challenge, defKey.seed(), verifier);
        byte[] sig2 = HkEd25519.signHkd(challenge, defKey.seed(), verifier);
        check(sig1.length == 64 && Arrays.equals(sig1, sig2), "signHkd deterministic 64B");
        defKey.destroy();
        boolean zeroed = true;
        for (byte b : defKey.seed()) if (b != 0) zeroed = false;
        check(zeroed, "seed wiped on destroy");

        // 2. Key parser rejections
        rejects(() -> HaruKazeAuthKey.parsePrivateKey(new byte[0]), "empty key rejected");
        rejects(() -> HaruKazeAuthKey.parsePrivateKey("not-a-pem".getBytes(StandardCharsets.US_ASCII)), "bad pem rejected");
        rejects(() -> HaruKazeAuthKey.parseVerifierPublic("invalid!!!"), "bad pubkey rejected");

        // 3. Path normalization & delete protection
        check("".equals(HaruKazeClient.normalizeRemoteDir("/media/flash/userdata/harukaze/")), "root maps to empty");
        check("inbox/a.hkp".equals(HaruKazeClient.normalizeRemotePath("/media/flash/userdata/harukaze/inbox/a.hkp", true)), "abs to rel");
        check(HaruKazeClient.isProtectedPath("bin/hkd"), "bin protected");
        check(HaruKazeClient.isProtectedPath("lib/libharukaze.so"), "lib protected");
        check(HaruKazeClient.isProtectedPath("apps.json"), "apps.json protected");
        check(HaruKazeClient.isProtectedPath("inbox/.hidden"), "dotfile protected");
        check(!HaruKazeClient.isProtectedPath("inbox/test.hkp"), "inbox file unprotected");
        rejects(() -> HaruKazeClient.normalizeRemotePath("/media/flash/userdata/harukaze/../nvm/id", true), "traversal rejected");
        rejects(() -> HaruKazeClient.normalizeRemoteDir("/etc"), "outside root rejected");

        // 4. Forbidden port guard
        HaruKazeAuthKey.Key key2 = HaruKazeAuthKey.defaultPublicKey();
        HaruKazeClient.Signer signer = m -> HkEd25519.signHkd(m, key2.seed(), key2.publicKey());
        for (int badPort : new int[]{22, 5555, 10086, 10950}) {
            rejects(() -> HaruKazeClient.listDir("127.0.0.1", badPort, "", signer, null), "guard port " + badPort);
        }

        // 5. Loopback mock HKTP/1 E2E (HELLO -> AUTH -> STATUS / LIST / MKDIR / DELETE)
        String nonce = "0123456789abcdef".repeat(4);
        AtomicReference<Throwable> serverErr = new AtomicReference<>();
        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread srv = new Thread(() -> {
                try {
                    for (int reqIdx = 0; reqIdx < 5; reqIdx++) {
                        try (Socket s = ss.accept()) {
                            DataInputStream in = new DataInputStream(s.getInputStream());
                            DataOutputStream out = new DataOutputStream(s.getOutputStream());
                            String hello = "{\"code\":\"1\",\"proto\":\"HKTP/1\",\"auth\":\"ed25519\",\"nonce\":\"" + nonce + "\"}";
                            sendFrame(out, 2, 0x90000020, hello.getBytes(StandardCharsets.UTF_8));
                            byte[] authSig = recvFrame(in);
                            if (authSig.length != 64) throw new IOException("bad auth sig len " + authSig.length);
                            sendFrame(out, 2, 0x90000021, "{\"code\":\"1\"}".getBytes(StandardCharsets.UTF_8));
                            // command header
                            int magic = in.readUnsignedByte();
                            if (magic != 'H') throw new IOException("bad magic");
                            in.readUnsignedByte();
                            int cmd = in.readInt();
                            int len = in.readInt();
                            byte[] body = new byte[len];
                            in.readFully(body);
                            String rsp;
                            if (cmd == 0x10000011 && reqIdx == 0) {
                                rsp = "{\"code\":\"1\",\"version\":\"1.2\",\"runtime_version\":\"0.9.6\",\"port\":10088,\"total_bytes\":67108864,"
                                        + "\"used_bytes\":16777216,\"avail_bytes\":50331648,"
                                        + "\"inbox\":[\"demo.hkp\"],\"registry\":{\"apps\":[{\"id\":\"DINO\",\"name\":\"Dino\",\"version\":\"1.4.0\",\"category\":\"tools\"}]}}";
                                sendFrame(out, 2, cmd | 0x80000000, rsp.getBytes(StandardCharsets.UTF_8));
                                continue;
                            } else if (cmd == 0x10000011) {
                                rsp = "{\"code\":\"1\",\"version\":\"1.2\",\"port\":10088,\"total_bytes\":67108864,"
                                        + "\"used_bytes\":16777216,\"avail_bytes\":50331648,"
                                        + "\"inbox\":[\"demo.hkp\"],\"registry\":{\"apps\":[]}}";
                                sendFrame(out, 2, cmd | 0x80000000, rsp.getBytes(StandardCharsets.UTF_8));
                                // Serve CMD_FILE_GET fallback for legacy hkd without runtime_version
                                in.readUnsignedByte();
                                in.readUnsignedByte();
                                int cmd2 = in.readInt();
                                int len2 = in.readInt();
                                byte[] body2 = new byte[len2];
                                in.readFully(body2);
                                if (cmd2 != 0x10000030) throw new IOException("expected CMD_FILE_GET fallback, got " + cmd2);
                                byte[] verBytes = "0.9.5\n".getBytes(StandardCharsets.UTF_8);
                                String fack = "{\"code\":\"1\",\"size\":" + verBytes.length + ",\"offset\":0,\"len\":" + verBytes.length + "}";
                                sendFrame(out, 2, cmd2 | 0x80000000, fack.getBytes(StandardCharsets.UTF_8));
                                sendFrame(out, 0, cmd2 | 0x80000000, verBytes);
                                continue;
                            } else if (cmd == 0x10000033) {
                                rsp = "{\"code\":\"1\",\"entries\":[{\"n\":\"inbox\",\"d\":true,\"s\":0},{\"n\":\"apps.json\",\"d\":false,\"s\":42}]}";
                            } else if (cmd == 0x10000034) {
                                rsp = "{\"code\":\"1\"}";
                            } else if (cmd == 0x10000035) {
                                rsp = "{\"code\":\"1\"}";
                            } else {
                                rsp = "{\"code\":\"0\",\"msg\":\"unexpected cmd\"}";
                            }
                            sendFrame(out, 2, cmd | 0x80000000, rsp.getBytes(StandardCharsets.UTF_8));
                        }
                    }
                } catch (Throwable t) {
                    serverErr.set(t);
                }
            }, "mock-hktp");
            srv.start();

            HaruKazeClient.Status st = HaruKazeClient.queryStatus("127.0.0.1", port, signer, null);
            check("1.2".equals(st.version) && "0.9.6".equals(st.runtimeVersion)
                    && st.apps.size() == 1 && st.inboxFiles.size() == 1, "mock status runtime_version ok");

            HaruKazeClient.Status stOld = HaruKazeClient.queryStatus("127.0.0.1", port, signer, null);
            check("1.2".equals(stOld.version) && "0.9.5".equals(stOld.runtimeVersion),
                    "mock legacy status runtime.version fallback ok");

            List<HaruKazeClient.FileEntry> entries = HaruKazeClient.listDir("127.0.0.1", port, "", signer, null);
            check(entries.size() == 2 && entries.get(0).dir && "apps.json".equals(entries.get(1).name), "mock list ok");

            HaruKazeClient.mkdir("127.0.0.1", port, "/media/flash/userdata/harukaze/tmp_dir", signer, null);
            count++;

            HaruKazeClient.deletePath("127.0.0.1", port, "/media/flash/userdata/harukaze/tmp_dir", signer, null);
            count++;

            srv.join(3000);
            if (serverErr.get() != null) throw new AssertionError("mock server failed", serverErr.get());
        }
        key2.destroy();
        System.out.println("PASS: " + count + " HaruKaze auth & HKTP/1 client cases");
    }
}
