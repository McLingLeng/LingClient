package org.lengper.lingclient;

import org.lengper.client.agent.LengPerClientRuntime;
import org.lengper.lingclient.loader.TriLoaderDeduplicator;
import org.lengper.lingclient.loader.TriLoaderModMetadata;

import java.util.List;

/**
 * LingClient 26.2 三加载器并肩兼容客户端主引导入口（Fabric + Forge + NeoForge + LengPer 多核引擎）。
 */
public final class LingClientBootstrap {

    private final TriLoaderDeduplicator deduplicator = new TriLoaderDeduplicator();

    public TriLoaderDeduplicator.ResolutionResult bootWithMods(final List<TriLoaderModMetadata> mods) {
        final LengPerClientRuntime runtime = LengPerClientRuntime.getOrCreate();
        final TriLoaderDeduplicator.ResolutionResult result = this.deduplicator.resolve(mods);
        System.out.println("[LingClient] Multi-Core Engine ready (workers=" + runtime.scheduler().computeWorkers()
            + "), activeMods=" + result.activeMods().size()
            + ", resolvedDuplicates=" + result.resolvedConflicts().size());
        return result;
    }
}
