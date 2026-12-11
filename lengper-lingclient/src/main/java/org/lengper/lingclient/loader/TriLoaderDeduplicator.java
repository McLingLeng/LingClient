package org.lengper.lingclient.loader;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LingClient 核心去重与冲突消解器：
 * 当同一个 {@code modId} 同时存在于 Fabric、Forge、NeoForge 中时，
 * 不会报“重复模组（Duplicate Mod ID）”崩溃，而是按加载器优先级（{@code MIO > NEOFORGE > FORGE > FABRIC}）
 * 自动选出主实现并安全隔离其余副本。
 */
public final class TriLoaderDeduplicator {

    public record ResolutionResult(
        Map<String, TriLoaderModMetadata> activeMods,
        List<String> resolvedConflicts
    ) {
    }

    public ResolutionResult resolve(final List<TriLoaderModMetadata> discovered) {
        final Map<String, List<TriLoaderModMetadata>> grouped = new LinkedHashMap<>();
        for (final TriLoaderModMetadata meta : discovered) {
            grouped.computeIfAbsent(meta.modId().toLowerCase(), ignored -> new ArrayList<>()).add(meta);
        }

        final Map<String, TriLoaderModMetadata> active = new LinkedHashMap<>();
        final List<String> conflicts = new ArrayList<>();

        for (final Map.Entry<String, List<TriLoaderModMetadata>> entry : grouped.entrySet()) {
            final List<TriLoaderModMetadata> candidates = entry.getValue();
            candidates.sort(Comparator.comparingInt((TriLoaderModMetadata m) -> m.loaderType().defaultPriority()).reversed());
            final TriLoaderModMetadata winner = candidates.getFirst();
            active.put(entry.getKey(), winner);

            if (candidates.size() > 1) {
                final String suppressed = candidates.subList(1, candidates.size()).stream()
                    .map(m -> m.loaderType().name())
                    .reduce((a, b) -> a + ", " + b)
                    .orElse("");
                conflicts.add("Mod '" + entry.getKey() + "' duplicated across loaders -> selected "
                    + winner.loaderType() + " v" + winner.version() + " (suppressed: " + suppressed + ")");
            }
        }
        return new ResolutionResult(active, conflicts);
    }
}
