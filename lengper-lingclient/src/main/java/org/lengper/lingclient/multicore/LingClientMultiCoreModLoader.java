package org.lengper.lingclient.multicore;

import org.lengper.client.multicore.LengPerClientScheduler;
import org.lengper.lingclient.loader.ModLoaderType;
import org.lengper.lingclient.loader.TriLoaderDeduplicator;
import org.lengper.lingclient.loader.TriLoaderModMetadata;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * LingClient 多核并行模组扫描与加载器：
 * 利用 {@link LengPerClientScheduler} 多核计算池并发扫描 {@code mods/} 目录下的所有 JAR，
 * 自动识别 Fabric / Forge / NeoForge 元数据并交由 {@link TriLoaderDeduplicator} 去重，
 * 彻底告别传统客户端单核串行扫描上百个 Mod 导致的启动卡死。
 */
public final class LingClientMultiCoreModLoader {

    private final LengPerClientScheduler scheduler;
    private final TriLoaderDeduplicator deduplicator = new TriLoaderDeduplicator();

    public LingClientMultiCoreModLoader(final LengPerClientScheduler scheduler) {
        this.scheduler = scheduler;
    }

    public TriLoaderDeduplicator.ResolutionResult scanAndResolveParallel(final Path modsDir) throws IOException {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return this.deduplicator.resolve(List.of());
        }
        final List<Path> jars;
        try (Stream<Path> stream = Files.list(modsDir)) {
            jars = stream.filter(p -> p.toString().endsWith(".jar")).toList();
        }
        final List<CompletableFuture<TriLoaderModMetadata>> futures = jars.stream()
            .map(jar -> CompletableFuture.supplyAsync(() -> inspectJar(jar), this.scheduler.computePool()))
            .toList();

        final List<TriLoaderModMetadata> discovered = new ArrayList<>();
        for (final CompletableFuture<TriLoaderModMetadata> f : futures) {
            final TriLoaderModMetadata meta = f.join();
            if (meta != null) {
                discovered.add(meta);
            }
        }
        return this.deduplicator.resolve(discovered);
    }

    private static TriLoaderModMetadata inspectJar(final Path jarPath) {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            final String fileName = jarPath.getFileName().toString().replace(".jar", "");
            if (jar.getEntry("META-INF/neoforge.mods.toml") != null) {
                return new TriLoaderModMetadata(fileName, "1.0.0", ModLoaderType.NEOFORGE, jarPath);
            }
            if (jar.getEntry("META-INF/mods.toml") != null) {
                return new TriLoaderModMetadata(fileName, "1.0.0", ModLoaderType.FORGE, jarPath);
            }
            if (jar.getEntry("fabric.mod.json") != null) {
                return new TriLoaderModMetadata(fileName, "1.0.0", ModLoaderType.FABRIC, jarPath);
            }
        } catch (final IOException ignored) {
            // Skip unreadable jar
        }
        return null;
    }
}
