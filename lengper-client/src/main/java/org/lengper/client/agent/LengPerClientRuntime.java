package org.lengper.client.agent;

import org.lengper.client.gameplay.ClientHudManager;
import org.lengper.client.gameplay.ClientKeybindManager;
import org.lengper.client.gameplay.ClientPredictionEngine;
import org.lengper.client.gameplay.ClientVisualFxQueue;
import org.lengper.client.multicore.LengPerClientScheduler;
import org.lengper.client.multicore.ParallelAssetBakery;
import org.lengper.client.multicore.ParallelFramePrepPipeline;
import org.lengper.client.sync.ClientSyncSession;
import org.lengper.client.sync.ContentAddressedAssetCache;
import org.lengper.mio.api.MioKey;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * LengPer 26.2 纯自研客户端核心运行时单例：
 * 统筹异构多核计算引擎、进服 CAS 资产热流同步、多核模型烘焙、声明式 HUD/按键/物理预测及虚拟资源包挂载。
 */
public final class LengPerClientRuntime implements AutoCloseable {

    private static final AtomicReference<LengPerClientRuntime> INSTANCE = new AtomicReference<>();

    private final LengPerClientScheduler scheduler;
    private final ParallelFramePrepPipeline framePrepPipeline;
    private final ParallelAssetBakery assetBakery;
    private final ContentAddressedAssetCache assetCache;
    private final ClientHudManager hudManager;
    private final ClientKeybindManager keybindManager;
    private final ClientPredictionEngine predictionEngine;
    private final ClientVisualFxQueue visualFxQueue;
    private final ClientSyncSession syncSession;

    private final Set<String> transformedClientClasses = ConcurrentHashMap.newKeySet();
    private final AtomicLong renderFramesObserved = new AtomicLong();
    private final AtomicLong hudRenderCallbacks = new AtomicLong();
    private final AtomicLong sectionDispatcherBoots = new AtomicLong();
    private volatile BiConsumer<MioKey, byte[]> activePacketSender = (ch, bytes) -> {};
    private volatile long frameCommitBudgetNanos = 2_500_000L; // 2.5ms per frame budget

    public LengPerClientRuntime(final Path cacheDir, final int computeWorkers) {
        this.scheduler = new LengPerClientScheduler(computeWorkers);
        this.framePrepPipeline = new ParallelFramePrepPipeline(this.scheduler);
        this.assetBakery = new ParallelAssetBakery(this.scheduler);
        this.assetCache = new ContentAddressedAssetCache(cacheDir);
        this.hudManager = new ClientHudManager();
        this.keybindManager = new ClientKeybindManager();
        this.predictionEngine = new ClientPredictionEngine();
        this.visualFxQueue = new ClientVisualFxQueue();
        this.syncSession = new ClientSyncSession(
            this.scheduler,
            this.assetCache,
            this.assetBakery,
            this.hudManager,
            this.keybindManager,
            this.predictionEngine,
            this.visualFxQueue
        );
    }

    public static LengPerClientRuntime bootstrapGlobal(final Path cacheDir, final int computeWorkers) {
        final LengPerClientRuntime created = new LengPerClientRuntime(cacheDir, computeWorkers);
        INSTANCE.set(created);
        return created;
    }

    public static LengPerClientRuntime getOrCreate() {
        LengPerClientRuntime cur = INSTANCE.get();
        if (cur == null) {
            final int workers = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
            cur = new LengPerClientRuntime(ContentAddressedAssetCache.defaultCacheDirectory(), workers);
            if (!INSTANCE.compareAndSet(null, cur)) {
                cur.close();
                return INSTANCE.get();
            }
        }
        return cur;
    }

    public LengPerClientScheduler scheduler() { return this.scheduler; }
    public ParallelFramePrepPipeline framePrepPipeline() { return this.framePrepPipeline; }
    public ParallelAssetBakery assetBakery() { return this.assetBakery; }
    public ContentAddressedAssetCache assetCache() { return this.assetCache; }
    public ClientHudManager hudManager() { return this.hudManager; }
    public ClientKeybindManager keybindManager() { return this.keybindManager; }
    public ClientPredictionEngine predictionEngine() { return this.predictionEngine; }
    public ClientVisualFxQueue visualFxQueue() { return this.visualFxQueue; }
    public ClientSyncSession syncSession() { return this.syncSession; }

    public void setActivePacketSender(final BiConsumer<MioKey, byte[]> packetSender) {
        this.activePacketSender = Objects.requireNonNull(packetSender);
    }

    public BiConsumer<MioKey, byte[]> activePacketSender() {
        return this.activePacketSender;
    }

    public void setFrameCommitBudgetNanos(final long budgetNanos) {
        this.frameCommitBudgetNanos = Math.max(200_000L, budgetNanos);
    }

    public long frameCommitBudgetNanos() {
        return this.frameCommitBudgetNanos;
    }

    public void recordTransformedClass(final String dotClassName) {
        this.transformedClientClasses.add(dotClassName);
    }

    public Set<String> transformedClientClasses() {
        return Set.copyOf(this.transformedClientClasses);
    }

    public long recordRenderFrame() {
        this.scheduler.drainMainThreadBudget(this.frameCommitBudgetNanos);
        return this.renderFramesObserved.incrementAndGet();
    }

    public long renderFramesObserved() { return this.renderFramesObserved.get(); }
    public long recordHudRender() { return this.hudRenderCallbacks.incrementAndGet(); }
    public long hudRenderCallbacks() { return this.hudRenderCallbacks.get(); }
    public long recordSectionDispatcherBoot() { return this.sectionDispatcherBoots.incrementAndGet(); }
    public long sectionDispatcherBoots() { return this.sectionDispatcherBoots.get(); }

    public boolean dispatchIncomingServerPayload(final MioKey channel, final byte[] payload) {
        return this.syncSession.handleServerPayload(channel, payload, this.activePacketSender);
    }

    @Override
    public void close() {
        this.syncSession.resetForServerSwitch();
        this.scheduler.close();
        INSTANCE.compareAndSet(this, null);
    }
}
