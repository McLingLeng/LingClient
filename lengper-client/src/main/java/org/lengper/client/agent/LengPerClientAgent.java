package org.lengper.client.agent;

import org.lengper.client.sync.ContentAddressedAssetCache;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;

/**
 * LengPer 26.2 纯自研客户端 Pre-Main JVM Agent 入口。
 * <p>
 * 玩家启动原版 Minecraft 26.2 客户端时附带：
 * <pre>
 * java -javaagent:lengper-client-all.jar=workers=6 -jar minecraft-26.2-client.jar ...
 * </pre>
 * 即可零第三方 ModLoader 依赖地激活客户端多核渲染准备管线、进服 CAS 增量资产热流与声明式玩法引擎。
 */
public final class LengPerClientAgent {

    private static volatile boolean attached;

    private LengPerClientAgent() {
    }

    public static void premain(final String agentArgs, final Instrumentation inst) {
        initialize(agentArgs, inst, "premain");
    }

    public static void agentmain(final String agentArgs, final Instrumentation inst) {
        initialize(agentArgs, inst, "agentmain");
    }

    public static boolean isAttached() {
        return attached;
    }

    private static void initialize(final String agentArgs, final Instrumentation inst, final String mode) {
        int workers = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
        Path cacheDir = ContentAddressedAssetCache.defaultCacheDirectory();

        if (agentArgs != null && !agentArgs.isBlank()) {
            for (final String token : agentArgs.split(",")) {
                final int eq = token.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                final String k = token.substring(0, eq).trim();
                final String v = token.substring(eq + 1).trim();
                if ("workers".equalsIgnoreCase(k)) {
                    workers = Math.max(2, Integer.parseInt(v));
                } else if ("cacheDir".equalsIgnoreCase(k)) {
                    cacheDir = Path.of(v);
                }
            }
        }

        final LengPerClientRuntime runtime = LengPerClientRuntime.bootstrapGlobal(cacheDir, workers);
        inst.addTransformer(new LengPerClientBytecodeTransformer(), true);
        attached = true;

        Runtime.getRuntime().addShutdownHook(new Thread(runtime::close, "LengPer-Client-Shutdown"));

        System.out.println("[LengPer-Client-Agent] Attached via " + mode
            + " (Pinned MC 26.2) | cpuCores=" + runtime.scheduler().cpuCores()
            + ", computeWorkers=" + runtime.scheduler().computeWorkers()
            + ", cacheDir=" + cacheDir.toAbsolutePath());
    }
}
