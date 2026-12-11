package org.lengper.mioclient;

import org.lengper.client.agent.LengPerClientHooks;
import org.lengper.client.agent.LengPerClientRuntime;

/**
 * MioClientBridge — 专用于对接 LengPer 26.2 服务端 MioPlugin 的轻量化客户端 Mod 入口。
 * 支持直接放入标准 Fabric / NeoForge 客户端 {@code mods/} 目录，
 * 复用了 {@link LengPerClientRuntime} 的进服 CAS 资产热流、声明式 HUD、按键与粒子特效协议。
 */
public final class MioClientBridgeMod {

    public static final String MOD_ID = "mio_client_bridge";

    public void onInitializeClient() {
        final LengPerClientRuntime runtime = LengPerClientRuntime.getOrCreate();
        System.out.println("[MioClientBridge] Initialized for LengPer 26.2 (workers="
            + runtime.scheduler().computeWorkers() + ")");
    }

    public static boolean handleServerPayload(final String channel, final byte[] payload) {
        return LengPerClientHooks.onCustomPayload(channel, payload);
    }

    public static void onDisconnect() {
        LengPerClientHooks.onDisconnect();
    }
}
