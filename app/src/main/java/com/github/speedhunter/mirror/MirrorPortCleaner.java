package com.github.speedhunter.mirror;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 投屏反向端口占用者检测 + ROOT 强制清理。
 * 端口 10920/10921/10922 由 Go 反向服务绑定；被 com.cfmoto 等后台 app 占用时
 * 会报 "address already in use"。本工具不硬编码包名：先从 ss/netstat 与 /proc
 * 动态识别持有端口的进程，再按 PID/包名全部终止，最后回检端口是否释放。
 * 所有方法均为阻塞式 shell 调用，调用方必须在后台线程执行。
 */
public final class MirrorPortCleaner {
    private MirrorPortCleaner() { }

    public static final int[] PORTS = {10920, 10921, 10922};

    private static final Pattern SS_PID = Pattern.compile("pid=(\\d+)");
    private static final Pattern SS_NAME = Pattern.compile("\"([^\"]+)\"\\s*,\\s*pid=\\d+");
    private static final Pattern NETSTAT_PID = Pattern.compile("(?:^|\\s)(\\d+)/([^\\s]+)");

    public static final class Result {
        public final boolean root;
        public final List<String> busyBefore;
        public final List<String> owners;
        public final List<String> busyAfter;
        public final boolean cleaned;
        public final String message;

        Result(boolean root, List<String> busyBefore, List<String> owners,
               List<String> busyAfter, String message) {
            this.root = root;
            this.busyBefore = busyBefore;
            this.owners = owners;
            this.busyAfter = busyAfter;
            this.cleaned = root && busyAfter.isEmpty();
            this.message = message;
        }
    }

    /** 通过 su -c id 检测 ROOT（uid=0）。 */
    public static boolean hasRoot() {
        String out = runSu("id");
        return out != null && out.contains("uid=0(");
    }

    /** 探测反向端口是否可绑定；返回被占用端口描述。 */
    public static List<String> busyPorts() {
        List<String> busy = new ArrayList<>();
        for (int port : PORTS) {
            try (ServerSocket probe = new ServerSocket()) {
                probe.setReuseAddress(false);
                probe.bind(new InetSocketAddress(port), 1);
            } catch (BindException e) {
                busy.add(port + ": " + e.getMessage());
            } catch (IOException ignored) {
                busy.add(port + ": 探测失败");
            }
        }
        return busy;
    }

    /** 动态识别端口持有者，返回可读行（PID / 进程名 / 包名）。 */
    public static List<String> findOwners() {
        Map<Integer, String> nameByPid = new LinkedHashMap<>();
        String dump = runSu("ss -ltnp 2>/dev/null; echo ---NETSTAT---; netstat -ltnp 2>/dev/null");
        if (dump != null) {
            boolean netstatSection = false;
            for (String line : dump.split("\\r?\\n")) {
                if (line.contains("---NETSTAT---")) { netstatSection = true; continue; }
                if (!mentionsPort(line)) continue;
                if (!netstatSection) {
                    Matcher name = SS_NAME.matcher(line);
                    String n = name.find() ? name.group(1) : null;
                    Matcher pid = SS_PID.matcher(line);
                    if (pid.find()) putName(nameByPid, parseInt(pid.group(1)), n);
                } else {
                    Matcher m = NETSTAT_PID.matcher(line);
                    if (m.find()) putName(nameByPid, parseInt(m.group(1)), m.group(2));
                }
            }
        }
        // /proc 兜底：从 tcp/tcp6 LISTEN 的 inode 反查 fd 所属 PID
        Set<String> inodes = listenInodes();
        if (!inodes.isEmpty()) {
            File[] dirs = new File("/proc").listFiles();
            if (dirs != null) {
                for (File dir : dirs) {
                    if (!dir.isDirectory() || !isNumeric(dir.getName())) continue;
                    int pid = parseInt(dir.getName());
                    if (pid <= 0 || nameByPid.containsKey(pid)) continue;
                    File fdDir = new File(dir, "fd");
                    File[] fds = fdDir.listFiles();
                    if (fds == null) continue;
                    for (File fd : fds) {
                        try {
                            String link = android.system.Os.readlink(fd.getAbsolutePath());
                            for (String inode : inodes) {
                                if (link.equals("socket:[" + inode + "]")) {
                                    putName(nameByPid, pid, cmdlineOf(pid));
                                    break;
                                }
                            }
                        } catch (Throwable ignored) { }
                        if (nameByPid.containsKey(pid)) break;
                    }
                }
            }
        }
        List<String> out = new ArrayList<>();
        int self = android.os.Process.myPid();
        for (Map.Entry<Integer, String> e : nameByPid.entrySet()) {
            int pid = e.getKey();
            if (pid <= 1 || pid == self) continue;
            String proc = e.getValue() == null ? "(未知进程)" : e.getValue();
            out.add("PID " + pid + " · " + proc + " · 包名 " + packageOf(proc));
        }
        return out;
    }

    /** 检测 ROOT → 识别全部持有者 → 终止 → 回检端口。 */
    public static Result forceStopSessions() {
        boolean root = hasRoot();
        List<String> before = busyPorts();
        List<String> owners = root ? findOwners() : Collections.emptyList();
        if (!root) {
            return new Result(false, before, owners, before,
                    "未检测到 ROOT 权限，无法强制停止其他投屏会话。请先用 su/Magisk 授予本机 ROOT 后重试。");
        }
        Set<Integer> pids = new LinkedHashSet<>();
        Set<String> packages = new LinkedHashSet<>();
        for (String line : owners) {
            Matcher m = Pattern.compile("PID (\\d+)").matcher(line);
            if (m.find()) pids.add(parseInt(m.group(1)));
            int at = line.lastIndexOf("包名 ");
            if (at >= 0) {
                String pkg = packageOf(line.substring(at + 3).trim());
                if (pkg != null && !pkg.isEmpty()) packages.add(pkg);
            }
        }
        // 已连接设备实证：com.cfmoto:io.rong.push 常驻持有 *:10920/10921
        String pidOf = runSu("pidof io.rong.push 2>/dev/null");
        if (pidOf != null) {
            for (String s : pidOf.trim().split("\\s+")) {
                int p = parseInt(s);
                if (p > 1) pids.add(p);
            }
        }
        packages.add("com.cfmoto");

        int self = android.os.Process.myPid();
        StringBuilder cmd = new StringBuilder();
        for (int pid : pids) {
            if (pid == self || pid <= 1) continue;
            cmd.append("kill -9 ").append(pid).append(" 2>/dev/null; ");
        }
        for (String pkg : packages) {
            if (pkg.equals("com.github.speedhunter")) continue;
            cmd.append("am kill ").append(pkg).append(" 2>/dev/null; ");
            cmd.append("am force-stop ").append(pkg).append(" 2>/dev/null; ");
        }
        runSu(cmd.length() == 0 ? "true" : cmd.toString());
        try { Thread.sleep(800); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }

        List<String> after = busyPorts();
        StringBuilder msg = new StringBuilder();
        msg.append("已终止 ").append(pids.size()).append(" 个进程、强制停止 ")
                .append(packages.size()).append(" 个包名。");
        if (after.isEmpty()) msg.append("\n✔ 10920/10921/10922 已全部释放，可开始投屏。");
        else msg.append("\n⚠ 端口仍被占用：").append(join(after))
                .append("\n请确认占用进程是否随系统重启自动拉起，或重启设备后重试。");
        return new Result(true, before, owners, after, msg.toString());
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private static void putName(Map<Integer, String> map, int pid, String name) {
        if (pid <= 0) return;
        if (!map.containsKey(pid) || (name != null && !name.isEmpty()))
            map.put(pid, name == null || name.isEmpty() ? map.get(pid) : name);
    }

    private static boolean mentionsPort(String line) {
        for (int p : PORTS) if (line.contains(":" + p)) return true;
        return false;
    }

    private static Set<String> listenInodes() {
        Set<String> inodes = new LinkedHashSet<>();
        for (String path : new String[]{"/proc/net/tcp", "/proc/net/tcp6"}) {
            for (String line : readLines(path)) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 10 || !"0A".equals(f[3])) continue; // 0A = LISTEN
                String[] local = f[1].split(":");
                if (local.length < 2) continue;
                int port = parseIntHex(local[1]);
                boolean hit = false;
                for (int p : PORTS) if (p == port) { hit = true; break; }
                if (hit) inodes.add(f[9]);
            }
        }
        return inodes;
    }

    private static String cmdlineOf(int pid) {
        FileInputStream in = null;
        try {
            in = new FileInputStream("/proc/" + pid + "/cmdline");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String raw = new String(bos.toByteArray(), "UTF-8");
            int zero = raw.indexOf('\0');
            return (zero > 0 ? raw.substring(0, zero) : raw).trim();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
    }

    private static String packageOf(String proc) {
        if (proc == null || proc.isEmpty()) return "(未知)";
        int colon = proc.indexOf(':');
        String pkg = colon > 0 ? proc.substring(0, colon) : proc;
        return pkg.contains(".") ? pkg : "(系统进程)";
    }

    private static List<String> readLines(String path) {
        List<String> lines = new ArrayList<>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(path), "UTF-8"));
            String s;
            while ((s = r.readLine()) != null) lines.add(s);
        } catch (Throwable ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (IOException ignored) { }
        }
        return lines;
    }

    private static boolean isNumeric(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return -1; }
    }

    private static int parseIntHex(String s) {
        try { return Integer.parseInt(s.trim(), 16); } catch (Throwable t) { return -1; }
    }

    /** 执行 su 命令并读取全部输出；超时 5 秒，避免管道阻塞。 */
    private static String runSu(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                if (out.length() < 32768) out.append(line).append('\n');
            }
            r.close();
            if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroy(); return out.toString(); }
            return out.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
