package org.lengper.client.gameplay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.lengper.mio.api.MioKey;
import org.lengper.mio.api.client.MioClientProtocol;
import org.lengper.mio.api.client.MioKeybindDefinition;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * LengPer 客户端声明式自定义按键管理器：
 * 进服自动加载服务端声明的按键绑定，支持用户本地改键、冷却防抖与边沿触发上报至服务端 {@code lengper:keybind_trigger}。
 */
public final class ClientKeybindManager {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Map<String, MioKeybindDefinition.WireDescriptor> descriptors = new ConcurrentHashMap<>();
    private final Map<String, Integer> activeGlfwKeyById = new ConcurrentHashMap<>();
    private final Map<String, Long> lastFiredMs = new ConcurrentHashMap<>();

    public void loadKeybinds(final Collection<MioKeybindDefinition.WireDescriptor> keybinds) {
        this.descriptors.clear();
        this.activeGlfwKeyById.clear();
        this.lastFiredMs.clear();
        if (keybinds == null) {
            return;
        }
        for (final MioKeybindDefinition.WireDescriptor desc : keybinds) {
            this.descriptors.put(desc.id(), desc);
            this.activeGlfwKeyById.put(desc.id(), desc.defaultGlfwKey());
        }
    }

    public void rebindKey(final String keybindId, final int newGlfwKey) {
        if (this.descriptors.containsKey(keybindId)) {
            this.activeGlfwKeyById.put(keybindId, newGlfwKey);
        }
    }

    public Collection<MioKeybindDefinition.WireDescriptor> getKeybinds() {
        return List.copyOf(this.descriptors.values());
    }

    /**
     * 当客户端键盘按下某个 GLFW 键（{@code action == 1} 代表按下瞬间）时调用；
     * 若命中服务端声明按键且未处于冷却中，则通过 {@code packetSender} 上报 {@code lengper:keybind_trigger}。
     */
    public int onKeyPress(final int glfwKey, final int action, final BiConsumer<MioKey, byte[]> packetSender) {
        if (action != 1 || packetSender == null) {
            return 0;
        }
        final long now = System.currentTimeMillis();
        int triggered = 0;
        for (final Map.Entry<String, Integer> entry : this.activeGlfwKeyById.entrySet()) {
            if (entry.getValue() != glfwKey) {
                continue;
            }
            final String id = entry.getKey();
            final MioKeybindDefinition.WireDescriptor desc = this.descriptors.get(id);
            if (desc == null) {
                continue;
            }
            final long cooldownMs = desc.cooldownTicks() * 50L;
            final Long last = this.lastFiredMs.get(id);
            if (cooldownMs > 0 && last != null && (now - last) < cooldownMs) {
                continue;
            }
            this.lastFiredMs.put(id, now);
            final byte[] payload = GSON.toJson(Map.of("keybindId", id)).getBytes(StandardCharsets.UTF_8);
            packetSender.accept(MioClientProtocol.CHANNEL_KEYBIND_TRIGGER, payload);
            triggered++;
        }
        return triggered;
    }

    public void clear() {
        this.descriptors.clear();
        this.activeGlfwKeyById.clear();
        this.lastFiredMs.clear();
    }
}
