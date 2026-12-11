package org.lengper.client.gameplay;

import org.lengper.mio.api.MioKey;
import org.lengper.mio.api.client.MioScreenDefinition;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 客户端自由排版 Screen UI 管理器：管理由服务端下发的 {@link MioScreenDefinition}（科技树、ME 终端、多方块控制器等）。
 */
public final class ClientScreenManager {

    private final Map<MioKey, MioScreenDefinition> screens = new ConcurrentHashMap<>();
    private volatile MioKey activeScreenId;

    public void loadDefinitions(final Collection<MioScreenDefinition> definitions) {
        this.screens.clear();
        if (definitions != null) {
            for (final MioScreenDefinition def : definitions) {
                this.screens.put(def.screenId(), def);
            }
        }
    }

    public void openScreen(final MioKey screenId) {
        if (this.screens.containsKey(screenId)) {
            this.activeScreenId = screenId;
        }
    }

    public void closeScreen() {
        this.activeScreenId = null;
    }

    public Optional<MioScreenDefinition> activeScreen() {
        final MioKey id = this.activeScreenId;
        return id == null ? Optional.empty() : Optional.ofNullable(this.screens.get(id));
    }

    public void clear() {
        this.activeScreenId = null;
        this.screens.clear();
    }
}
