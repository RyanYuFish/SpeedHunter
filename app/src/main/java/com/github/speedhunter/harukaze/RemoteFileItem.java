package com.github.speedhunter.harukaze;

/** 统一文件管理器条目（兼容 10088 公开通道与 SSH 全路径通道）。 */
public final class RemoteFileItem {
    public final String name;
    public final boolean dir;
    public final long sizeBytes;
    public final String modeOctal;
    public final boolean deleteProtected;

    public RemoteFileItem(String name, boolean dir, long sizeBytes,
                          String modeOctal, boolean deleteProtected) {
        this.name = name;
        this.dir = dir;
        this.sizeBytes = sizeBytes;
        this.modeOctal = modeOctal;
        this.deleteProtected = deleteProtected;
    }
}
