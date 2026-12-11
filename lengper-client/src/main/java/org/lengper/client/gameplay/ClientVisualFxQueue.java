package org.lengper.client.gameplay;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * LengPer 客户端声明式视觉特效队列：
 * 接收服务端 {@code lengper:fx_emit} 指令并无锁排队，由多核粒子引擎在帧前并行生成并模拟运动。
 */
public final class ClientVisualFxQueue {

    public record PendingFxBurst(
        String fxId,
        String particleType,
        int count,
        float spreadRadius,
        float speed,
        int colorRgb,
        String soundEvent,
        float volume,
        float pitch,
        double x,
        double y,
        double z
    ) {
    }

    private final ConcurrentLinkedQueue<PendingFxBurst> queue = new ConcurrentLinkedQueue<>();

    public void enqueueFromPacket(final byte[] payload) {
        if (payload == null || payload.length == 0) {
            return;
        }
        final JsonObject obj = JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
        this.queue.add(new PendingFxBurst(
            optString(obj, "fxId", "lengper:fx"),
            optString(obj, "particleType", "minecraft:end_rod"),
            obj.has("count") ? obj.get("count").getAsInt() : 16,
            obj.has("spreadRadius") ? obj.get("spreadRadius").getAsFloat() : 0.5f,
            obj.has("speed") ? obj.get("speed").getAsFloat() : 0.1f,
            obj.has("colorRgb") ? obj.get("colorRgb").getAsInt() : 0xFFFFFF,
            optString(obj, "soundEvent", ""),
            obj.has("volume") ? obj.get("volume").getAsFloat() : 1.0f,
            obj.has("pitch") ? obj.get("pitch").getAsFloat() : 1.0f,
            obj.has("x") ? obj.get("x").getAsDouble() : 0.0,
            obj.has("y") ? obj.get("y").getAsDouble() : 0.0,
            obj.has("z") ? obj.get("z").getAsDouble() : 0.0
        ));
    }

    public List<PendingFxBurst> drainAll() {
        final List<PendingFxBurst> drained = new ArrayList<>();
        PendingFxBurst burst;
        while ((burst = this.queue.poll()) != null) {
            drained.add(burst);
        }
        return drained;
    }

    public int pendingCount() {
        return this.queue.size();
    }

    public void clear() {
        this.queue.clear();
    }

    private static String optString(final JsonObject obj, final String key, final String fallback) {
        return (obj.has(key) && !obj.get(key).isJsonNull()) ? obj.get(key).getAsString() : fallback;
    }
}
