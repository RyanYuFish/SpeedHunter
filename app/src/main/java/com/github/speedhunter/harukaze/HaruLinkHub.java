package com.github.speedhunter.harukaze;

/** 跨页面共享的 SSH 链路与日志回调持有者（只持链路不持 View）。 */
public final class HaruLinkHub {
    public static volatile SshLink ssh;
    public static volatile String sshInfo = "";

    public interface Log { void line(String s); }
    public static volatile Log terminalLog;

    private HaruLinkHub() { }

    public static void terminal(String s) {
        Log l = terminalLog;
        if (l != null) l.line(s);
    }

    public static SshLink activeSsh() {
        SshLink s = ssh;
        return s != null && s.isConnected() ? s : null;
    }

    public static ShellLink active() {
        return activeSsh();
    }

    public static void closeSsh() {
        SshLink s = ssh;
        ssh = null;
        sshInfo = "";
        if (s != null) s.close();
    }
}
