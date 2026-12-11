package org.lengper.client.gameplay;

import org.lengper.mio.api.MioKey;
import org.lengper.mio.api.client.MioClientPredictionSpec;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LengPer 客户端本地物理与交互预测引擎：
 * 基于服务端下发的 {@link MioClientPredictionSpec}，在客户端本地提供零网络延迟的自定义方块挖掘速度预测、
 * 武器攻击冷却预测与移动属性修正，确保高延迟下仍拥有原生模组级手感。
 */
public final class ClientPredictionEngine {

    private final Map<MioKey, MioClientPredictionSpec> specsByTarget = new ConcurrentHashMap<>();

    public void loadPredictions(final Collection<MioClientPredictionSpec> specs) {
        this.specsByTarget.clear();
        if (specs == null) {
            return;
        }
        for (final MioClientPredictionSpec spec : specs) {
            this.specsByTarget.put(spec.targetId(), spec);
        }
    }

    public Optional<MioClientPredictionSpec> getSpec(final MioKey targetId) {
        return Optional.ofNullable(this.specsByTarget.get(targetId));
    }

    public float computePredictedMiningTicks(final MioKey blockId, final float vanillaBaseTicks) {
        final MioClientPredictionSpec spec = this.specsByTarget.get(blockId);
        if (spec == null || spec.targetKind() != MioClientPredictionSpec.TargetKind.BLOCK) {
            return vanillaBaseTicks;
        }
        return Math.max(1.0f, vanillaBaseTicks / spec.miningSpeedMultiplier());
    }

    public float getPredictedAttackCooldownSeconds(final MioKey itemId, final float fallbackSeconds) {
        final MioClientPredictionSpec spec = this.specsByTarget.get(itemId);
        if (spec == null || spec.targetKind() != MioClientPredictionSpec.TargetKind.ITEM || spec.attackCooldownSeconds() <= 0f) {
            return fallbackSeconds;
        }
        return spec.attackCooldownSeconds();
    }

    public int size() {
        return this.specsByTarget.size();
    }

    public void clear() {
        this.specsByTarget.clear();
    }
}
