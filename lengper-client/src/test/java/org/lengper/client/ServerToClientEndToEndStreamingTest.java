package org.lengper.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lengper.client.agent.LengPerClientRuntime;
import org.lengper.client.sync.ClientSyncSession;
import org.lengper.mio.api.MioContentContext;
import org.lengper.mio.api.MioKey;
import org.lengper.mio.api.MioPlugin;
import org.lengper.mio.api.MioPluginContext;
import org.lengper.mio.api.client.MioClientPredictionSpec;
import org.lengper.mio.api.client.MioClientProtocol;
import org.lengper.mio.api.client.MioHudDefinition;
import org.lengper.mio.api.client.MioHudElement;
import org.lengper.mio.api.client.MioKeybindDefinition;
import org.lengper.mio.api.client.MioVisualFxSpec;
import org.lengper.mio.api.meta.MioManifest;
import org.lengper.mio.api.meta.SemVer;
import org.lengper.mio.api.registry.MioBlockDefinition;
import org.lengper.mio.api.registry.MioItemDefinition;
import org.lengper.mio.api.registry.MioPlayerRef;
import org.lengper.mio.runtime.LengPerMioEngine;
import org.lengper.mio.runtime.MioRuntimeConfig;
import org.lengper.mio.runtime.MioServerHost;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

final class ServerToClientEndToEndStreamingTest {

    @Test
    void fullJoinTimeAssetStreamingCasCacheHitHudDeltaKeybindAndForcedClientTimeout(@TempDir final Path tempDir) throws Exception {
        final Path pluginsDir = tempDir.resolve("mio-plugins");
        final Path clientCacheDir = tempDir.resolve("client-cache");
        Files.createDirectories(pluginsDir);

        // 1. Build a real .mio.jar containing assets/ (model JSON + lang JSON + valid 16x16 PNG)
        final Path assetJar = pluginsDir.resolve("demoassets-1.0.0.mio.jar");
        writeAssetOnlyJar(assetJar);

        final LengPerMioEngine serverEngine = new LengPerMioEngine(
            MioRuntimeConfig.defaults(pluginsDir),
            MioServerHost.STANDALONE,
            getClass().getClassLoader()
        );
        // Synchronous chunk streaming makes deterministic assertions crisp & race-free
        serverEngine.getClientSyncCoordinator().setAsyncStreaming(false);

        final AtomicInteger burstTriggered = new AtomicInteger();
        final MioKey hudId = MioKey.of("arcanetech", "mana_hud");
        final MioKey keybindId = MioKey.of("arcanetech", "arcane_burst");
        final MioKey bladeId = MioKey.of("arcanetech", "aether_blade");
        final MioKey reactorId = MioKey.of("arcanetech", "mana_reactor");

        try {
            serverEngine.preBootstrap();
            serverEngine.bootstrap();

            // Register an embedded plugin that mirrors the asset JAR's gameplay definitions
            final var container = serverEngine.registerEmbeddedPlugin(
                new MioManifest(
                    "demoassets", "DemoAssets", SemVer.parse("1.0.0"), "26.2", "1.0.0", "DemoAssets",
                    "", List.of(), "", "MIT", List.of(), Set.of(), Set.of(), Set.of(),
                    Set.of(), List.of(), List.of(), List.of(), Set.of(), true
                ),
                new MioPlugin() {
                    @Override
                    public void onRegisterContent(final MioContentContext ctx) {
                        ctx.registerItem(MioItemDefinition.builder(bladeId).displayName("Aether Blade").customModelData(262001).build());
                        ctx.registerBlock(MioBlockDefinition.builder(reactorId).displayName("Mana Reactor").immovable(true).build());
                        final var cg = ctx.engine().getClientGameplayRegistry();
                        cg.registerHud("demoassets", MioHudDefinition.builder(hudId)
                            .title("Arcane Mana")
                            .addElement(MioHudElement.progressBar(
                                "mana_bar", MioHudElement.Anchor.BOTTOM_CENTER, -91, -54, 182, 6,
                                "奥术魔力", "mana", "maxMana", 0xFF38E8FF
                            ))
                            .build());
                        cg.registerKeybind("demoassets", new MioKeybindDefinition(
                            keybindId, "释放奥术脉冲", "ArcaneTech", 82, 0, player -> {
                                final int count = burstTriggered.incrementAndGet();
                                cg.pushHudDelta(player, hudId, Map.of("mana", count * 25, "maxMana", 500));
                                cg.emitVisualFx(player, new MioVisualFxSpec(
                                    MioKey.of("arcanetech", "pulse"), "minecraft:end_rod", 48, 1.5f, 0.2f, 0x38E8FF,
                                    "minecraft:block.amethyst_block.chime", 1.0f, 1.2f
                                ), 10.0, 64.0, -5.0);
                            }
                        ));
                        cg.registerPrediction("demoassets", MioClientPredictionSpec.customWeapon(bladeId, 0.65f));
                        cg.registerPrediction("demoassets", MioClientPredictionSpec.customBlock(reactorId, 0.75f, 0xC070FF));
                    }

                    @Override
                    public void onEnable(final MioPluginContext ctx) {
                    }
                }
            );
            // Wire server inbound protocol channels (identical to LengPerBootstrap)
            serverEngine.getNetwork().registerChannel("lengper", MioClientProtocol.CHANNEL_HANDSHAKE,
                pkt -> serverEngine.getClientSyncCoordinator().handleHandshakeReply(pkt.player(), pkt.payload()));
            serverEngine.getNetwork().registerChannel("lengper", MioClientProtocol.CHANNEL_ASSET_CHUNK,
                pkt -> serverEngine.getClientSyncCoordinator().handleAssetCacheReport(pkt.player(), pkt.payload()));
            serverEngine.getNetwork().registerChannel("lengper", MioClientProtocol.CHANNEL_KEYBIND_TRIGGER,
                pkt -> serverEngine.getClientSyncCoordinator().handleKeybindTrigger(pkt.player(), pkt.payload()));

            serverEngine.registerContent();
            serverEngine.enableAll();
            serverEngine.serverStarted();

            // Attach real asset JAR path to AssetPacker for live chunked streaming test
            serverEngine.getAssetPacker().rebuildFromContainers(List.of(
                new org.lengper.mio.runtime.DefaultMioPluginContainer(container.manifest(), assetJar, pluginsDir)
            ));
            assertEquals(1, serverEngine.getAssetManifest().bundles().size());

            // 2. First COLD JOIN: empty client CAS cache -> full chunked download + parallel baking!
            final UUID aliceId = UUID.randomUUID();
            try (LengPerClientRuntime client = new LengPerClientRuntime(clientCacheDir, 4)) {
                final MioPlayerRef aliceRef = createLoopbackPlayer(aliceId, "Alice", client);
                client.setActivePacketSender((ch, bytes) -> serverEngine.getNetwork().dispatchInbound(ch, aliceRef, bytes));

                serverEngine.getClientSyncCoordinator().onPlayerJoin(aliceRef, 100L, true);

                // Wait for parallel multi-core asset bakery to finish
                final var pack = client.syncSession().activeBakeFuture().orElseThrow().get(10, TimeUnit.SECONDS);
                assertEquals(ClientSyncSession.State.READY, client.syncSession().state());
                assertEquals(0, client.syncSession().lastCacheHitCount());
                assertEquals(1, client.syncSession().lastStreamedBundleCount());
                assertTrue(client.syncSession().lastDownloadedBytes() > 0);
                assertEquals(3, pack.totalAssetFiles());
                assertEquals(2, pack.parsedJsonCount());
                assertEquals(1, pack.validatedTextureCount());
                assertTrue(Files.isRegularFile(pack.packZipPath()));

                // Verify virtual client ResourcePack ZIP contains pack.mcmeta + assets/
                try (ZipFile zf = new ZipFile(pack.packZipPath().toFile())) {
                    assertNotNull(zf.getEntry("pack.mcmeta"));
                    assertNotNull(zf.getEntry("assets/arcanetech/models/item/aether_blade.json"));
                    assertNotNull(zf.getEntry("assets/arcanetech/textures/item/aether_blade.png"));
                }

                // 3. Test Client Declarative Keybind -> Server Callback -> Live HUD Delta + VisualFX!
                assertEquals(1, client.keybindManager().onKeyPress(82, 1, client.activePacketSender()));
                assertEquals(1, burstTriggered.get());

                final var drawCalls = client.hudManager().computeDrawCalls(1920, 1080);
                assertEquals(1, drawCalls.size());
                assertEquals("奥术魔力: 25 / 500", drawCalls.getFirst().resolvedText());
                assertEquals(0.05f, drawCalls.getFirst().fillRatio(), 0.0001f);

                final var fxBursts = client.visualFxQueue().drainAll();
                assertEquals(1, fxBursts.size());
                assertEquals(48, fxBursts.getFirst().count());

                // 4. Test Client Local Prediction Engine
                assertEquals(0.65f, client.predictionEngine().getPredictedAttackCooldownSeconds(bladeId, 1.0f), 0.001f);
                assertEquals(133.333f, client.predictionEngine().computePredictedMiningTicks(reactorId, 100f), 0.1f);

                // 5. Verify Server sees authenticated Multi-Core LengPer Client telemetry
                final var clientInfo = serverEngine.getClientSyncCoordinator().getClientInfo(aliceId).orElseThrow();
                assertTrue(clientInfo.authenticated());
                assertTrue(clientInfo.multiCoreEnabled());
                assertEquals(4, clientInfo.workerThreads());
                assertEquals(0, clientInfo.cacheHitBundles());
                assertEquals(1, clientInfo.streamedBundles());

                // 6. Second WARM JOIN (same local CAS cache) -> 100% cache hit, 0 bytes downloaded!
                serverEngine.getClientSyncCoordinator().onPlayerQuit(aliceId);
                client.syncSession().resetForServerSwitch();
                serverEngine.getClientSyncCoordinator().onPlayerJoin(aliceRef, 200L, true);

                final var warmPack = client.syncSession().activeBakeFuture().orElseThrow().get(10, TimeUnit.SECONDS);
                assertEquals(ClientSyncSession.State.READY, client.syncSession().state());
                assertEquals(1, client.syncSession().lastCacheHitCount());
                assertEquals(0, client.syncSession().lastStreamedBundleCount());
                assertEquals(0L, client.syncSession().lastDownloadedBytes());
                assertEquals(3, warmPack.totalAssetFiles());
            }

            // 7. Test Forced Exclusive Client Mode timeout kicks unauthenticated vanilla player
            final UUID vanillaId = UUID.randomUUID();
            final MioPlayerRef vanillaPlayer = createSilentPlayer(vanillaId, "VanillaBob");
            serverEngine.getClientSyncCoordinator().onPlayerJoin(vanillaPlayer, 300L, true);
            assertTrue(serverEngine.getClientSyncCoordinator().findHandshakeTimeouts(350L, 100).isEmpty());
            final var expired = serverEngine.getClientSyncCoordinator().findHandshakeTimeouts(405L, 100);
            assertEquals(1, expired.size());
            assertEquals(vanillaId, expired.getFirst().uniqueId());
        } finally {
            serverEngine.shutdown();
        }
    }

    private static MioPlayerRef createLoopbackPlayer(final UUID id, final String name, final LengPerClientRuntime client) {
        return new MioPlayerRef() {
            @Override public UUID uniqueId() { return id; }
            @Override public String name() { return name; }
            @Override public String worldName() { return "world"; }
            @Override public boolean isOnline() { return true; }
            @Override public boolean hasPermission(final String permission) { return true; }
            @Override public void sendMessage(final String message) {}
            @Override public void sendActionBar(final String message) {}
            @Override public void sendCustomPayload(final MioKey channel, final byte[] payload) {
                client.dispatchIncomingServerPayload(channel, payload);
            }
            @Override public boolean giveCustomItem(final MioKey itemId, final int amount) { return false; }
            @Override public <T> Optional<T> unwrap(final Class<T> nativeType) { return Optional.empty(); }
        };
    }

    private static MioPlayerRef createSilentPlayer(final UUID id, final String name) {
        return new MioPlayerRef() {
            @Override public UUID uniqueId() { return id; }
            @Override public String name() { return name; }
            @Override public String worldName() { return "world"; }
            @Override public boolean isOnline() { return true; }
            @Override public boolean hasPermission(final String permission) { return true; }
            @Override public void sendMessage(final String message) {}
            @Override public void sendActionBar(final String message) {}
            @Override public void sendCustomPayload(final MioKey channel, final byte[] payload) {}
            @Override public boolean giveCustomItem(final MioKey itemId, final int amount) { return false; }
            @Override public <T> Optional<T> unwrap(final Class<T> nativeType) { return Optional.empty(); }
        };
    }

    private static void writeAssetOnlyJar(final Path outJar) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(outJar))) {
            zos.putNextEntry(new ZipEntry("assets/arcanetech/models/item/aether_blade.json"));
            zos.write("{\"parent\":\"minecraft:item/handheld\"}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("assets/arcanetech/lang/zh_cn.json"));
            zos.write("{\"item.arcanetech.aether_blade\":\"以太之刃\"}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("assets/arcanetech/textures/item/aether_blade.png"));
            zos.write(createMinimalValidPng(16, 16));
            zos.closeEntry();
        }
    }

    private static byte[] createMinimalValidPng(final int width, final int height) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});

        final ByteBuffer ihdr = ByteBuffer.allocate(13);
        ihdr.putInt(width).putInt(height).put((byte) 8).put((byte) 6).put((byte) 0).put((byte) 0).put((byte) 0);
        writePngChunk(out, "IHDR", ihdr.array());

        final byte[] rawPixels = new byte[height * (1 + width * 4)];
        final Deflater deflater = new Deflater();
        deflater.setInput(rawPixels);
        deflater.finish();
        final byte[] compressed = new byte[1024];
        final int len = deflater.deflate(compressed);
        deflater.end();
        final byte[] idat = new byte[len];
        System.arraycopy(compressed, 0, idat, 0, len);
        writePngChunk(out, "IDAT", idat);
        writePngChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writePngChunk(final ByteArrayOutputStream out, final String type, final byte[] data) throws IOException {
        final byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        final CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        final ByteBuffer header = ByteBuffer.allocate(4);
        header.putInt(data.length);
        out.write(header.array());
        out.write(typeBytes);
        out.write(data);
        final ByteBuffer crcBuf = ByteBuffer.allocate(4);
        crcBuf.putInt((int) crc.getValue());
        out.write(crcBuf.array());
    }
}
