package org.lengper.lingclient.launch;

import org.lengper.client.agent.LengPerClientRuntime;
import org.lengper.lingclient.loader.TriLoaderDeduplicator;
import org.lengper.lingclient.multicore.LingClientMultiCoreModLoader;

import java.lang.reflect.Method;
import java.nio.file.Path;

/**
 * LingClient 26.2 客户端独立启动引导器（对标 Fabric {@code KnotClient} 与 NeoForge {@code BootstrapLauncher}）：
 * <ol>
 *   <li>解析启动器传入的 {@code --gameDir} 与原版 MC 启动参数；</li>
 *   <li>并行扫描 {@code mods/} 并通过 {@link TriLoaderDeduplicator} 消解三加载器重复模组冲突；</li>
 *   <li>初始化 {@link LengPerClientRuntime} 后台计算池与 CAS 缓存；</li>
 *   <li>反射拉起原版 {@code net.minecraft.client.main.Main#main(String[])}。</li>
 * </ol>
 */
public final class LingClientLauncher {

    private LingClientLauncher() {
    }

    public static void main(final String[] args) throws Throwable {
        final Path gameDir = resolveGameDir(args);
        final Path modsDir = gameDir.resolve("mods");

        final LengPerClientRuntime runtime = LengPerClientRuntime.getOrCreate();
        final LingClientMultiCoreModLoader modLoader = new LingClientMultiCoreModLoader(runtime.scheduler());
        final TriLoaderDeduplicator.ResolutionResult result = modLoader.scanAndResolveParallel(modsDir);

        System.out.println("[LingClient] Booting Minecraft 26.2 | activeMods=" + result.activeMods().size()
            + ", resolvedDuplicates=" + result.resolvedConflicts().size());
        for (final String conflict : result.resolvedConflicts()) {
            System.out.println("[LingClient] " + conflict);
        }

        final Class<?> mcMain = Class.forName("net.minecraft.client.main.Main");
        final Method mainMethod = mcMain.getMethod("main", String[].class);
        mainMethod.invoke(null, (Object) args);
    }

    private static Path resolveGameDir(final String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            if ("--gameDir".equals(args[i])) {
                return Path.of(args[i + 1]);
            }
        }
        return Path.of(".");
    }
}
