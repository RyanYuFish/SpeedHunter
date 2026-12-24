package com.github.speedhunter.harukaze;

import java.io.IOException;

/**
 * 车机 shell 链路抽象：ADB over TCP(5555) 与 SSH(22, v24.0+) 两种实现。
 * probe / dump / 一键命令统一走本接口，上层不关心传输。
 */
public interface ShellLink extends AutoCloseable {
    /** 文本 shell（UTF-8 解码），用于 id / ls / ps 等探测与一键命令。 */
    String shell(String command) throws IOException;

    /** 二进制安全 shell：stdout 原始字节写入 sink，用于 dd 分区镜像回传。 */
    long shellRaw(String command, ByteSink sink) throws IOException;

    /**
     * v2.6：同 shellRaw，但要求校验远端退出状态（SSH 可用 exit-status）。
     * 默认实现兼容无退出码语义的 ADB 链路；仅分区备份等关键路径使用。
     */
    default long shellRawChecked(String command, ByteSink sink) throws IOException {
        return shellRaw(command, sink);
    }

    @Override void close();
}
