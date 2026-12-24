import com.github.speedhunter.harukaze.SafeUploadPolicy;

import java.io.IOException;

public class SafeUploadPolicyTest {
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

    public static void main(String[] args) throws Exception {
        // Normalization & forbidden system paths
        check("/media/flash/userdata/harukaze/inbox/app.hkp".equals(
                SafeUploadPolicy.normalizeAbsolute("/media/flash/userdata//harukaze/./inbox/app.hkp")),
                "normalize slashes/dot");
        check("/media/flash/userdata/harukaze/bin/hkd".equals(
                SafeUploadPolicy.validateTargetPath("/media/flash/userdata/harukaze/bin/hkd")),
                "validate target harukaze");
        check("/tmp/test.bin".equals(
                SafeUploadPolicy.validateTargetPath("/tmp/test.bin")),
                "validate target tmp");
        check("/media/flash/userdata/logs/a.txt".equals(
                SafeUploadPolicy.validateUserdataTarget("/media/flash/userdata/logs/a.txt")),
                "validate userdata target");
        check("/media/flash/userdata/harukaze".equals(
                SafeUploadPolicy.validateUserdataPath("/media/flash/userdata/harukaze/")),
                "validate userdata dir");

        rejects(() -> SafeUploadPolicy.normalizeAbsolute("/"), "root forbidden");
        rejects(() -> SafeUploadPolicy.normalizeAbsolute("/application/appinfo.rc"), "application forbidden");
        rejects(() -> SafeUploadPolicy.normalizeAbsolute("/media/flash/nvm/ssh/id"), "nvm forbidden");
        rejects(() -> SafeUploadPolicy.normalizeAbsolute("/etc/passwd"), "etc forbidden");
        rejects(() -> SafeUploadPolicy.normalizeAbsolute("/tmp/../../etc/passwd"), "traversal forbidden");
        rejects(() -> SafeUploadPolicy.normalizeAbsolute("/tmp/a\\b"), "backslash forbidden");
        rejects(() -> SafeUploadPolicy.normalizeAbsolute("relative/path"), "relative forbidden");
        rejects(() -> SafeUploadPolicy.validateTargetPath("/media/flash/userdata/other.bin"),
                "strict target outside harukaze");
        rejects(() -> SafeUploadPolicy.validateUserdataTarget("/media/flash/userdata/"),
                "userdata dir is not a file");

        // 15 MiB reserve gate
        long reserve = 15L * 1024L * 1024L;
        check(SafeUploadPolicy.hasRequiredSpace(reserve + 1024, 1024), "exact reserve ok");
        check(!SafeUploadPolicy.hasRequiredSpace(reserve + 1023, 1024), "below reserve rejected");
        check(!SafeUploadPolicy.hasRequiredSpace(100, 0), "zero file rejected");
        check(!SafeUploadPolicy.hasRequiredSpace(-1, 100), "negative avail rejected");
        check(SafeUploadPolicy.parseAvailableKiB(
                "Filesystem 1K-blocks Used Available Use% Mounted on\n/dev/mtd1 65536 10000 55536 15% /media/flash/userdata\n")
                == 55536L, "df -k parse");

        // Quoting & commands
        check("'a'\"'\"'b'".equals(SafeUploadPolicy.shellSingleQuote("a'b")), "single quote escape");
        rejects(() -> SafeUploadPolicy.shellSingleQuote("bad\0arg"), "nul rejected");
        check(SafeUploadPolicy.chmodCommand("/tmp/x", "0755").startsWith("chmod 0755 "), "chmod cmd");
        rejects(() -> SafeUploadPolicy.chmodCommand("/tmp/x", "777;id"), "chmod injection rejected");
        check(SafeUploadPolicy.deleteCommand("/tmp/x", false).startsWith("rm -f "), "rm -f cmd");
        check(SafeUploadPolicy.deleteCommand("/tmp/dir", true).startsWith("rm -rf "), "rm -rf cmd");
        check(SafeUploadPolicy.mkdirCommand("/tmp/newdir").startsWith("mkdir -p "), "mkdir cmd");

        // Checksum verification
        String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String md5 = "0123456789abcdef0123456789abcdef";
        check("SHA-256".equals(SafeUploadPolicy.verifyChecksum(sha, sha, md5, 10).kind), "sha256 ok");
        check("MD5".equals(SafeUploadPolicy.verifyChecksum(md5, sha, md5, 10).kind), "md5 ok");
        check("SIZE".equals(SafeUploadPolicy.verifyChecksum("10", sha, md5, 10).kind), "size ok");
        rejects(() -> SafeUploadPolicy.verifyChecksum("11", sha, md5, 10), "size mismatch rejected");
        rejects(() -> SafeUploadPolicy.verifyChecksum("not-a-hash", sha, md5, 10), "bad hash rejected");

        // Filename sanitization
        check("my_app_1.0.hkp".equals(SafeUploadPolicy.sanitizeFileName("../dir/.my app 1.0.hkp")),
                "sanitize display name");
        check("upload.bin".equals(SafeUploadPolicy.sanitizeFileName("...")), "sanitize fallback");

        System.out.println("PASS: " + count + " SafeUploadPolicy cases");
    }
}
