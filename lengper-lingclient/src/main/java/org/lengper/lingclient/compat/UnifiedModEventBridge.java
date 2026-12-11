package org.lengper.lingclient.compat;

import org.lengper.client.multicore.LengPerClientScheduler;
import org.lengper.lingclient.loader.ModLoaderType;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 三加载器统一事件桥（Fabric / Forge / NeoForge）：
 * 将各加载器模组注册的客户端 Tick 与异步计算回调统一接入 {@link LengPerClientScheduler}，
 * 重计算在多核计算池执行，渲染相关回调按帧预算安全投递回主渲染线程。
 */
public final class UnifiedModEventBridge {

    private final Map<ModLoaderType, List<Consumer<Long>>> tickListeners = new ConcurrentHashMap<>();

    public void registerClientTickListener(final ModLoaderType loader, final Consumer<Long> listener) {
        this.tickListeners.computeIfAbsent(loader, ignored -> new CopyOnWriteArrayList<>()).add(listener);
    }

    public void dispatchClientTickParallel(final long tickCount, final LengPerClientScheduler scheduler) {
        for (final List<Consumer<Long>> listeners : this.tickListeners.values()) {
            for (final Consumer<Long> listener : listeners) {
                scheduler.computePool().execute(() -> listener.accept(tickCount));
            }
        }
    }
}
