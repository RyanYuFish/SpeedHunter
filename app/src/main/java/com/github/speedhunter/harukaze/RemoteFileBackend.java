package com.github.speedhunter.harukaze;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/** 统一文件管理器后端契约：HktpFileBackend（10088 公开通道）与 SshFileBackend（SSH 私人通道）。 */
public interface RemoteFileBackend {
    String ID_HKTP = "hktp";
    String ID_SSH = "ssh";

    interface Progress { void onBytes(long done, long total); }
    interface Cancel { boolean isCancelled(); }
    interface Log { void line(String msg); }

    String channelId();
    String channelTitle();
    String rootDir();
    boolean supportsChmod();
    boolean supportsArbitraryPath();

    List<RemoteFileItem> list(String absDir, Log log) throws IOException;
    long download(String absPath, OutputStream out, Progress progress, Log log) throws IOException;
    long upload(String absDir, String fileName, InputStream in, long fileSize,
                File stagedTempFile, Progress progress, Cancel cancel, Log log) throws IOException;
    void mkdir(String absDir, Log log) throws IOException;
    void delete(String absPath, boolean recursive, Log log) throws IOException;
    String chmod(String absPath, String mode, Log log) throws IOException;
}
