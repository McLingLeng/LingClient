package org.lengper.client.agent;

import org.lengper.client.bridge.MinecraftReflectBridge;
import org.lengper.client.gameplay.ClientHudManager;
import org.lengper.mio.api.MioKey;

import java.util.List;

/**
 * 由 {@link LengPerClientBytecodeTransformer} 织入至原版 Minecraft 26.2 客户端类的静态零分配钩子入口。
 * 所有方法均为 {@code public static}，可直接被 ASM {@code INVOKESTATIC} 高速调用。
 */
public final class LengPerClientHooks {

    private LengPerClientHooks() {
    }

    /**
     * 织入至 {@code LevelRenderer#renderLevel} 入口：在每帧渲染开始时按帧预算消化来自多核计算池的 GPU 上传与状态提交，
     * 并排空待渲染的声明式粒子特效队列。
     */
    public static void onPreRenderFrame() {
        final LengPerClientRuntime rt = LengPerClientRuntime.getOrCreate();
        rt.recordRenderFrame();
        MinecraftReflectBridge.drainParticlesToEngine(rt.visualFxQueue());
    }

    /**
     * 织入至 {@code SectionRenderDispatcher#<init>} 末尾：绑定 LengPer 多核区块网格并发拓扑。
     */
    public static void onSectionDispatcherInit(final Object dispatcherInstance) {
        final LengPerClientRuntime rt = LengPerClientRuntime.getOrCreate();
        rt.recordSectionDispatcherBoot();
        final boolean replacedPool = MinecraftReflectBridge.attachSectionDispatcherPool(dispatcherInstance, rt.scheduler());
        System.out.println("[LengPer-Client] Multi-Core SectionRenderDispatcher hook active (workers="
            + rt.scheduler().computeWorkers() + ", cpuCores=" + rt.scheduler().cpuCores()
            + ", poolAttached=" + replacedPool + ")");
    }

    /**
     * 织入至 {@code Gui#render(GuiGraphics, DeltaTracker)} 末尾：读取真实屏幕尺寸、计算并绘制声明式 HUD 覆盖层。
     */
    public static List<ClientHudManager.ComputedHudDrawCall> onRenderHud(final Object guiGraphics) {
        final int[] size = MinecraftReflectBridge.resolveScreenSize(guiGraphics);
        final List<ClientHudManager.ComputedHudDrawCall> calls = onRenderHud(size[0], size[1]);
        MinecraftReflectBridge.drawHudElements(guiGraphics, calls);
        return calls;
    }

    /**
     * 计算当前帧声明式 HUD 布局绘制列表（无头测试及显式尺寸调用入口）。
     */
    public static List<ClientHudManager.ComputedHudDrawCall> onRenderHud(final int screenWidth, final int screenHeight) {
        final LengPerClientRuntime rt = LengPerClientRuntime.getOrCreate();
        rt.recordHudRender();
        return rt.hudManager().computeDrawCalls(screenWidth, screenHeight);
    }

    /**
     * 织入至 {@code ClientPacketListener#<init>} 末尾：绑定上行自定义载荷发送通道。
     */
    public static void onPacketListenerInit(final Object packetListener) {
        final LengPerClientRuntime rt = LengPerClientRuntime.getOrCreate();
        MinecraftReflectBridge.bindPacketSender(packetListener, rt.activePacketSender());
    }

    /**
     * 织入至 {@code MultiPlayerGameMode} 挖掘进度计算：应用服务端下发的声明式挖掘速度预测。
     */
    public static float onMiningProgress(final String blockId, final float baseTicks) {
        if (blockId == null) {
            return baseTicks;
        }
        return LengPerClientRuntime.getOrCreate().predictionEngine().computePredictedMiningTicks(MioKey.parse(blockId), baseTicks);
    }

    /**
     * 织入至 {@code KeyboardHandler#keyPress} 入口：处理声明式自定义按键触发。
     */
    public static void onKeyPress(final int glfwKey, final int action) {
        final LengPerClientRuntime rt = LengPerClientRuntime.getOrCreate();
        rt.keybindManager().onKeyPress(glfwKey, action, rt.activePacketSender());
    }

    /**
     * 织入至 {@code ClientPacketListener} 自定义载荷接收入口：路由 {@code lengper:*} 下行协议帧。
     */
    public static boolean onCustomPayload(final String channelString, final byte[] payload) {
        if (channelString == null || !channelString.startsWith("lengper:")) {
            return false;
        }
        return LengPerClientRuntime.getOrCreate().dispatchIncomingServerPayload(MioKey.parse(channelString), payload);
    }

    /**
     * 织入至 {@code ClientPacketListener} 断线/切服入口：清理上一服务器的虚拟资产包与声明式玩法状态。
     */
    public static void onDisconnect() {
        LengPerClientRuntime.getOrCreate().syncSession().resetForServerSwitch();
    }
}
