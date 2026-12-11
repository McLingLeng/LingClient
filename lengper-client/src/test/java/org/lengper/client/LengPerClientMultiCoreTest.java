package org.lengper.client;

import org.junit.jupiter.api.Test;
import org.lengper.client.multicore.LengPerClientScheduler;
import org.lengper.client.multicore.ParallelFramePrepPipeline;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class LengPerClientMultiCoreTest {

    @Test
    void parallelFramePrepMatchesSingleCoreBitForBitAndUsesMultipleWorkers() {
        try (LengPerClientScheduler scheduler = new LengPerClientScheduler(4)) {
            final ParallelFramePrepPipeline pipeline = new ParallelFramePrepPipeline(scheduler);

            final int sectionCount = 16_384;
            final int[] ids = new int[sectionCount];
            final float[] minX = new float[sectionCount];
            final float[] minY = new float[sectionCount];
            final float[] minZ = new float[sectionCount];
            final float[] maxX = new float[sectionCount];
            final float[] maxY = new float[sectionCount];
            final float[] maxZ = new float[sectionCount];
            final boolean[] dirty = new boolean[sectionCount];
            final int[] blocks = new int[sectionCount];

            int idx = 0;
            for (int cx = -16; cx < 16; cx++) {
                for (int cz = -16; cz < 16; cz++) {
                    for (int cy = 0; cy < 16; cy++) {
                        ids[idx] = idx;
                        minX[idx] = cx * 16f;
                        minY[idx] = cy * 16f;
                        minZ[idx] = cz * 16f;
                        maxX[idx] = minX[idx] + 16f;
                        maxY[idx] = minY[idx] + 16f;
                        maxZ[idx] = minZ[idx] + 16f;
                        dirty[idx] = (idx % 17 == 0);
                        blocks[idx] = 200 + (idx % 400);
                        idx++;
                    }
                }
            }

            final ParallelFramePrepPipeline.SectionBatch sections = new ParallelFramePrepPipeline.SectionBatch(
                sectionCount, ids, minX, minY, minZ, maxX, maxY, maxZ, dirty, blocks
            );
            final ParallelFramePrepPipeline.FrustumPlanes frustum =
                ParallelFramePrepPipeline.FrustumPlanes.boxAroundCamera(0f, 64f, 0f, 128f);

            final int particleCount = 20_000;
            final ParallelFramePrepPipeline.ParticleBatch pParallel = createParticles(particleCount, 42L);
            final ParallelFramePrepPipeline.ParticleBatch pSingle = createParticles(particleCount, 42L);

            final var singleRes = pipeline.prepareFrameSingleCore(frustum, sections, pSingle, 0.016f, 9.8f);
            final var parallelRes = pipeline.prepareFrameParallel(frustum, sections, pParallel, 0.016f, 9.8f);

            // 1. Exact mathematical equivalence across culling, distance sort, mesh baking & 20,000 particles
            assertEquals(singleRes.totalSectionsEvaluated(), parallelRes.totalSectionsEvaluated());
            assertEquals(singleRes.visibleSectionCount(), parallelRes.visibleSectionCount());
            assertArrayEquals(singleRes.visibleSectionIdsSorted(), parallelRes.visibleSectionIdsSorted());
            assertEquals(singleRes.builtMeshes().size(), parallelRes.builtMeshes().size());
            assertTrue(parallelRes.builtMeshes().size() > 50, "Expected substantial dirty visible meshes rebuilt");

            for (int i = 0; i < singleRes.builtMeshes().size(); i++) {
                final var sm = singleRes.builtMeshes().get(i);
                final var pm = parallelRes.builtMeshes().get(i);
                assertEquals(sm.sectionId(), pm.sectionId());
                assertEquals(sm.vertexCount(), pm.vertexCount());
                assertEquals(sm.aoChecksum(), pm.aoChecksum());
                assertArrayEquals(sm.packedVertices(), pm.packedVertices());
            }

            assertEquals(singleRes.aliveParticlesAfterStep(), parallelRes.aliveParticlesAfterStep());
            for (int i = 0; i < particleCount; i++) {
                assertEquals(pSingle.alive[i], pParallel.alive[i]);
                assertEquals(pSingle.x[i], pParallel.x[i]);
                assertEquals(pSingle.y[i], pParallel.y[i]);
                assertEquals(pSingle.z[i], pParallel.z[i]);
            }

            // 2. Confirm multiple distinct OS compute worker threads actually ran in parallel
            assertTrue(parallelRes.distinctWorkerThreadsUsed() >= 2,
                "Expected >= 2 parallel worker threads, observed: " + parallelRes.distinctWorkerThreadsUsed());

            // 3. Confirm Main-Thread Frame Budget Commit Queue drains cleanly
            final int drained = scheduler.drainAllMainThreadCommits();
            assertEquals(parallelRes.builtMeshes().size(), drained);
            assertEquals(1L, scheduler.metrics().parallelFramesPrepared());

            System.out.printf(
                "[Benchmark] Multi-Core Frame Prep: sections=%d (visible=%d, meshesBuilt=%d), particles=%d, workersUsed=%d, parallel=%.2fms vs single=%.2fms%n",
                parallelRes.totalSectionsEvaluated(),
                parallelRes.visibleSectionCount(),
                parallelRes.builtMeshes().size(),
                particleCount,
                parallelRes.distinctWorkerThreadsUsed(),
                parallelRes.elapsedNanos() / 1_000_000.0,
                singleRes.elapsedNanos() / 1_000_000.0
            );
        }
    }

    private static ParallelFramePrepPipeline.ParticleBatch createParticles(final int count, final long seed) {
        final Random rng = new Random(seed);
        final var batch = new ParallelFramePrepPipeline.ParticleBatch(count);
        for (int i = 0; i < count; i++) {
            batch.x[i] = (rng.nextFloat() - 0.5f) * 64f;
            batch.y[i] = 64f + rng.nextFloat() * 16f;
            batch.z[i] = (rng.nextFloat() - 0.5f) * 64f;
            batch.vx[i] = (rng.nextFloat() - 0.5f) * 4f;
            batch.vy[i] = rng.nextFloat() * 5f;
            batch.vz[i] = (rng.nextFloat() - 0.5f) * 4f;
            batch.age[i] = rng.nextFloat() * 2.0f;
            batch.maxAge[i] = 1.5f + rng.nextFloat() * 2.0f;
            batch.alive[i] = true;
        }
        return batch;
    }
}
