package org.lengper.lingclient.loader;

/**
 * LingClient 支持的三加载器并肩兼容类型（+ 原生 Mio）。
 */
public enum ModLoaderType {
    MIO(4),
    NEOFORGE(3),
    FORGE(2),
    FABRIC(1);

    private final int defaultPriority;

    ModLoaderType(final int defaultPriority) {
        this.defaultPriority = defaultPriority;
    }

    public int defaultPriority() {
        return this.defaultPriority;
    }
}
