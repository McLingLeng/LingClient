package org.lengper.client.gameplay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lengper.mio.api.MioKey;
import org.lengper.mio.api.client.MioHudDefinition;
import org.lengper.mio.api.client.MioHudElement;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LengPer 客户端声明式 HUD 管理器：
 * 接收服务端下发的 {@link MioHudDefinition} 布局与轻量 {@code lengper:hud_delta} 实时数值增量，
 * 每帧以零分配快速计算屏幕像素矩形交由客户端 {@code Gui#render} 钩子绘制。
 */
public final class ClientHudManager {

    public record ComputedHudDrawCall(
        String hudId,
        String elementId,
        MioHudElement.ElementType type,
        int screenX,
        int screenY,
        int width,
        int height,
        String resolvedText,
        float fillRatio,
        int argbColor,
        int backgroundArgb,
        String iconItemId
    ) {
    }

    private final Map<MioKey, MioHudDefinition> definitions = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Object>> liveValuesByHud = new ConcurrentHashMap<>();

    public void loadDefinitions(final Collection<MioHudDefinition> huds) {
        this.definitions.clear();
        this.liveValuesByHud.clear();
        if (huds == null) {
            return;
        }
        for (final MioHudDefinition hud : huds) {
            this.definitions.put(hud.id(), hud);
            this.liveValuesByHud.put(hud.id().asString(), new ConcurrentHashMap<>());
        }
    }

    public void applyDeltaPacket(final byte[] payload) {
        if (payload == null || payload.length == 0) {
            return;
        }
        final JsonObject obj = JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
        if (!obj.has("hudId") || !obj.has("values")) {
            return;
        }
        final String hudId = obj.get("hudId").getAsString();
        final JsonObject values = obj.getAsJsonObject("values");
        final Map<String, Object> target = this.liveValuesByHud.computeIfAbsent(hudId, ignored -> new ConcurrentHashMap<>());
        for (final Map.Entry<String, JsonElement> e : values.entrySet()) {
            final JsonElement v = e.getValue();
            if (v.isJsonPrimitive()) {
                final var prim = v.getAsJsonPrimitive();
                if (prim.isNumber()) {
                    target.put(e.getKey(), prim.getAsDouble());
                } else if (prim.isBoolean()) {
                    target.put(e.getKey(), prim.getAsBoolean());
                } else {
                    target.put(e.getKey(), prim.getAsString());
                }
            }
        }
    }

    public Map<String, Object> getLiveValues(final MioKey hudId) {
        final Map<String, Object> m = this.liveValuesByHud.get(hudId.asString());
        return m == null ? Map.of() : Map.copyOf(m);
    }

    public Collection<MioHudDefinition> getDefinitions() {
        return List.copyOf(this.definitions.values());
    }

    /**
     * 根据当前屏幕分辨率计算所有声明式 HUD 元素的绝对屏幕绘制坐标与当前进度比例。
     */
    public List<ComputedHudDrawCall> computeDrawCalls(final int screenWidth, final int screenHeight) {
        final List<ComputedHudDrawCall> calls = new ArrayList<>();
        for (final MioHudDefinition hud : this.definitions.values()) {
            if (!hud.visibleByDefault()) {
                continue;
            }
            final Map<String, Object> vals = this.liveValuesByHud.getOrDefault(hud.id().asString(), Map.of());
            for (final MioHudElement el : hud.elements()) {
                final int baseX = switch (el.anchor()) {
                    case TOP_LEFT, BOTTOM_LEFT -> 0;
                    case TOP_RIGHT, BOTTOM_RIGHT -> screenWidth;
                    case BOTTOM_CENTER, CENTER -> screenWidth / 2;
                };
                final int baseY = switch (el.anchor()) {
                    case TOP_LEFT, TOP_RIGHT -> 0;
                    case BOTTOM_LEFT, BOTTOM_RIGHT, BOTTOM_CENTER -> screenHeight;
                    case CENTER -> screenHeight / 2;
                };

                final Object valObj = el.valueKey().isEmpty() ? null : vals.get(el.valueKey());
                final Object maxObj = el.maxKey().isEmpty() ? null : vals.get(el.maxKey());
                float ratio = 1.0f;
                if (valObj instanceof Number vn && maxObj instanceof Number mn && mn.doubleValue() > 0.0) {
                    ratio = (float) Math.max(0.0, Math.min(1.0, vn.doubleValue() / mn.doubleValue()));
                }
                final String text = el.valueKey().isEmpty()
                    ? el.label()
                    : (el.label().isEmpty() ? String.valueOf(valObj == null ? "" : valObj)
                        : el.label() + ": " + formatNumberOrText(valObj)
                            + (maxObj != null ? " / " + formatNumberOrText(maxObj) : ""));

                calls.add(new ComputedHudDrawCall(
                    hud.id().asString(),
                    el.elementId(),
                    el.type(),
                    baseX + el.offsetX(),
                    baseY + el.offsetY(),
                    el.width(),
                    el.height(),
                    text,
                    ratio,
                    el.argbColor(),
                    el.backgroundArgb(),
                    el.iconItemId()
                ));
            }
        }
        return calls;
    }

    public void clear() {
        this.definitions.clear();
        this.liveValuesByHud.clear();
    }

    private static String formatNumberOrText(final Object obj) {
        if (obj == null) {
            return "0";
        }
        if (obj instanceof Double d && d == Math.rint(d)) {
            return Long.toString(d.longValue());
        }
        return obj.toString();
    }
}
