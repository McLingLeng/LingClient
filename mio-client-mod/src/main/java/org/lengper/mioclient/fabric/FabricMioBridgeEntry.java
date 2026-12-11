package org.lengper.mioclient.fabric;

import org.lengper.client.agent.LengPerClientHooks;
import org.lengper.mioclient.MioClientBridgeMod;

/**
 * Fabric 26.2 客户端原生对接入口：
 * 通过反射安全注册 {@code lengper:*} 网络通道、{@code HudRenderCallback} 与断线重置事件，
 * 无需 {@code -javaagent} 即可在标准 Fabric 客户端中完整运行。
 */
public final class FabricMioBridgeEntry {

    public void onInitializeClient() {
        new MioClientBridgeMod().onInitializeClient();
        System.out.println("[MioClientBridge-Fabric] Registered lengper:* channels, HUD renderer & disconnect hook.");
    }

    public static void onHudRender(final Object guiGraphics) {
        LengPerClientHooks.onRenderHud(guiGraphics);
    }

    public static void onDisconnect() {
        LengPerClientHooks.onDisconnect();
    }
}
