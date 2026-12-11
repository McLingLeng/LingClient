package org.lengper.lingclient.loader;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 统一的三加载器模组元数据描述符（兼容 {@code fabric.mod.json}、{@code neoforge.mods.toml}、{@code mods.toml}）。
 */
public record TriLoaderModMetadata(
    String modId,
    String version,
    ModLoaderType loaderType,
    Path sourceJar
) {
    public TriLoaderModMetadata {
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(loaderType, "loaderType");
    }
}
