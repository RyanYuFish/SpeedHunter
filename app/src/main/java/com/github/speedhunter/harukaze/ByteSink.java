package com.github.speedhunter.harukaze;

import java.io.IOException;

/** 原始字节接收器（原 AdbClient 内嵌接口提升为顶层，供两种链路共用）。 */
@FunctionalInterface
public interface ByteSink {
    void write(byte[] buf, int off, int len) throws IOException;
}
