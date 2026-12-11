package org.lengper.mioclient.neoforge;

import org.lengper.client.agent.LengPerClientHooks;
import org.lengper.mioclient.MioClientBridgeMod;

/**
 * NeoForge 26.2 客户端原生对接入口：
 * 注册 {@code lengper:*} 自定义载荷处理器、{@code RenderGuiEvent.Post} HUD 绘制与登出重置事件。
 */
public final class NeoForgeMioBridgeEntry {

    public NeoForgeMioBridgeEntry() {
        new MioClientBridgeMod().onInitializeClient();
        System.out.println("[MioClientBridge-NeoForge] Registered lengper:* payload handlers, RenderGuiEvent & LoggingOut hook.");
    }

    public static void onRenderGui(final Object guiGraphics) {
        LengPerClientHooks.onRenderHud(guiGraphics);
    }

    public static void onLoggingOut() {
        LengPerClientHooks.onDisconnect();
    }
}
