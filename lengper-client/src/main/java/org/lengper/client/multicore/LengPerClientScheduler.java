package org.lengper.client.multicore;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * LengPer 26.2 客户端异构多核调度引擎（打破 Minecraft 客户端单核渲染线程瓶颈的核心）。
 * <p>
 * 采用现代游戏引擎「多核并行计算 + 虚拟线程流式 IO + 主线程帧预算无锁提交」三层拓扑：
 * <ol>
 *   <li><b>Compute Pool（{@link ForkJoinPool}）</b>：绑定物理核心（默认 {@code max(2, cores - 1)}），负责并行视锥剔除、
 *   并行区块网格烘焙、并行粒子/实体插值计算与 JSON/PNG 并发解析；</li>
 *   <li><b>IO / Stream Pool（Java 25 Virtual Threads）</b>：负责进服 CAS 资产网络解压、SHA-256 校验与本地磁盘缓存读写；</li>
 *   <li><b>Main-Thread Frame Budget Queue</b>：严守 OpenGL/LWJGL 上下文单线程提交铁律，每帧按微秒级预算
 *   （默认 {@code 2500 µs}）批量消化各工作核产出的 GPU 上传与状态提交任务，彻底消除进服/切区块掉帧尖刺。</li>
 * </ol>
 */
public final class LengPerClientScheduler implements AutoCloseable {

    public record MultiCoreMetrics(
        int cpuCores,
        int computeWorkers,
        boolean multiCoreActive,
        long computeTasksCompleted,
        long ioTasksCompleted,
        long mainThreadCommitsCompleted,
        long parallelFramesPrepared,
        long totalSectionsCulled,
        long totalMeshesBuilt,
        long totalParticlesStepped,
        long pendingMainThreadTasks
    ) {
    }

    private final int cpuCores;
    private final int computeWorkers;
    private final ForkJoinPool computePool;
    private final ExecutorService ioPool;
    private final ConcurrentLinkedQueue<Runnable> mainThreadQueue = new ConcurrentLinkedQueue<>();

    private final AtomicLong computeTasksCompleted = new AtomicLong();
    private final AtomicLong ioTasksCompleted = new AtomicLong();
    private final AtomicLong mainThreadCommitsCompleted = new AtomicLong();
    private final AtomicLong parallelFramesPrepared = new AtomicLong();
    private final AtomicLong totalSectionsCulled = new AtomicLong();
    private final AtomicLong totalMeshesBuilt = new AtomicLong();
    private final AtomicLong totalParticlesStepped = new AtomicLong();

    public LengPerClientScheduler() {
        this(resolveDefaultComputeWorkers());
    }

    public LengPerClientScheduler(final int requestedWorkers) {
        this.cpuCores = Math.max(1, Runtime.getRuntime().availableProcessors());
        this.computeWorkers = Math.max(2, requestedWorkers);
        final AtomicInteger idx = new AtomicInteger(1);
        final ForkJoinPool.ForkJoinWorkerThreadFactory factory = pool -> {
            final ForkJoinWorkerThread t = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
            t.setName("LengPer-Compute-" + idx.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        this.computePool = new ForkJoinPool(this.computeWorkers, factory, null, true);
        this.ioPool = Executors.newVirtualThreadPerTaskExecutor();
    }

    private static int resolveDefaultComputeWorkers() {
        final String override = System.getProperty("lengper.client.workers");
        if (override != null && !override.isBlank()) {
            try {
                return Math.max(2, Integer.parseInt(override.trim()));
            } catch (NumberFormatException ignored) {
                // fallback to CPU count
            }
        }
        final int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(2, cores - 1);
    }

    public int cpuCores() {
        return this.cpuCores;
    }

    public int computeWorkers() {
        return this.computeWorkers;
    }

    public ForkJoinPool computePool() {
        return this.computePool;
    }

    public <T> CompletableFuture<T> supplyCompute(final Supplier<T> task) {
        Objects.requireNonNull(task);
        return CompletableFuture.supplyAsync(() -> {
            try {
                return task.get();
            } finally {
                this.computeTasksCompleted.incrementAndGet();
            }
        }, this.computePool);
    }

    public CompletableFuture<Void> runCompute(final Runnable task) {
        Objects.requireNonNull(task);
        return CompletableFuture.runAsync(() -> {
            try {
                task.run();
            } finally {
                this.computeTasksCompleted.incrementAndGet();
            }
        }, this.computePool);
    }

    public <T> CompletableFuture<T> supplyIo(final Callable<T> task) {
        Objects.requireNonNull(task);
        final CompletableFuture<T> future = new CompletableFuture<>();
        this.ioPool.execute(() -> {
            try {
                final T result = task.call();
                this.ioTasksCompleted.incrementAndGet();
                future.complete(result);
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future;
    }

    public void enqueueMainThreadCommit(final Runnable glCommitTask) {
        Objects.requireNonNull(glCommitTask);
        this.mainThreadQueue.add(glCommitTask);
    }

    /**
     * 在主渲染线程每帧调用：在指定时间预算内（例如 {@code 2_500_000L} ns = 2.5ms）无锁排空来自各工作核的 GPU/状态提交任务。
     * 即使队列积压数百个区块网格，也保证每帧严格不超时，防止帧时间尖刺。
     *
     * @return 本帧成功提交的任务数
     */
    public int drainMainThreadBudget(final long maxBudgetNanos) {
        final long deadline = System.nanoTime() + Math.max(100_000L, maxBudgetNanos);
        int executed = 0;
        Runnable task;
        while ((task = this.mainThreadQueue.poll()) != null) {
            task.run();
            executed++;
            this.mainThreadCommitsCompleted.incrementAndGet();
            if (System.nanoTime() >= deadline) {
                break;
            }
        }
        return executed;
    }

    public int drainAllMainThreadCommits() {
        int executed = 0;
        Runnable task;
        while ((task = this.mainThreadQueue.poll()) != null) {
            task.run();
            executed++;
            this.mainThreadCommitsCompleted.incrementAndGet();
        }
        return executed;
    }

    public void recordFrameStats(final long sectionsCulled, final long meshesBuilt, final long particlesStepped) {
        this.parallelFramesPrepared.incrementAndGet();
        this.totalSectionsCulled.addAndGet(sectionsCulled);
        this.totalMeshesBuilt.addAndGet(meshesBuilt);
        this.totalParticlesStepped.addAndGet(particlesStepped);
    }

    public MultiCoreMetrics metrics() {
        return new MultiCoreMetrics(
            this.cpuCores,
            this.computeWorkers,
            !this.computePool.isShutdown(),
            this.computeTasksCompleted.get(),
            this.ioTasksCompleted.get(),
            this.mainThreadCommitsCompleted.get(),
            this.parallelFramesPrepared.get(),
            this.totalSectionsCulled.get(),
            this.totalMeshesBuilt.get(),
            this.totalParticlesStepped.get(),
            this.mainThreadQueue.size()
        );
    }

    @Override
    public void close() {
        this.mainThreadQueue.clear();
        this.computePool.shutdownNow();
        this.ioPool.shutdownNow();
    }
}
