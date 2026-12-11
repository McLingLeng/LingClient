package org.lengper.client.sync;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lengper.client.gameplay.ClientHudManager;
import org.lengper.client.gameplay.ClientKeybindManager;
import org.lengper.client.gameplay.ClientPredictionEngine;
import org.lengper.client.gameplay.ClientVisualFxQueue;
import org.lengper.client.multicore.LengPerClientScheduler;
import org.lengper.client.multicore.ParallelAssetBakery;
import org.lengper.mio.api.MioKey;
import org.lengper.mio.api.MioVersionGuard;
import org.lengper.mio.api.client.MioAssetManifest;
import org.lengper.mio.api.client.MioClientProtocol;
import org.lengper.mio.api.client.MioClientSyncBundle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * LengPer 26.2 客户端进服热流同步状态机：
 * <pre>
 * IDLE -> HANDSHAKING -> SYNCING_MANIFEST -> STREAMING_CHUNKS -> BAKING_PARALLEL -> READY
 * </pre>
 * 负责自动应答服务端握手、比对本地 CAS 缓存、接收 24 KiB 二进制增量切片并触发多核资产烘焙，
 * 切服/断线时自动重置所有状态与虚拟资源包（换服零重启）。
 */
public final class ClientSyncSession {

    private static final Logger LOGGER = LoggerFactory.getLogger("LengPer-ClientSync");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    public static final String CLIENT_VERSION = "1.0.0-26.2";

    public enum State {
        IDLE,
        HANDSHAKING,
        SYNCING_MANIFEST,
        STREAMING_CHUNKS,
        BAKING_PARALLEL,
        READY,
        FAILED
    }

    private static final class ChunkAccumulator {
        final String sha256;
        final int totalChunks;
        final byte[][] chunks;
        int receivedCount;

        ChunkAccumulator(final String sha256, final int totalChunks) {
            this.sha256 = sha256;
            this.totalChunks = totalChunks;
            this.chunks = new byte[totalChunks][];
        }

        synchronized boolean accept(final int index, final byte[] payload) {
            if (index < 0 || index >= this.totalChunks) {
                return false;
            }
            if (this.chunks[index] == null) {
                this.chunks[index] = payload;
                this.receivedCount++;
            }
            return this.receivedCount == this.totalChunks;
        }

        synchronized byte[] assemble() {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (final byte[] part : this.chunks) {
                if (part != null) {
                    out.writeBytes(part);
                }
            }
            return out.toByteArray();
        }
    }

    private final LengPerClientScheduler scheduler;
    private final ContentAddressedAssetCache cache;
    private final ParallelAssetBakery bakery;
    private final ClientHudManager hudManager;
    private final ClientKeybindManager keybindManager;
    private final ClientPredictionEngine predictionEngine;
    private final ClientVisualFxQueue fxQueue;

    private volatile State state = State.IDLE;
    private volatile String activeSessionToken = "";
    private volatile MioClientSyncBundle currentBundle;
    private volatile ParallelAssetBakery.VirtualClientResourcePack mountedVirtualPack;
    private volatile CompletableFuture<ParallelAssetBakery.VirtualClientResourcePack> activeBakeFuture;
    private volatile int lastCacheHitCount;
    private volatile int lastStreamedBundleCount;
    private volatile long lastDownloadedBytes;

    private final Map<String, ChunkAccumulator> inFlightChunks = new ConcurrentHashMap<>();
    private final Map<String, byte[]> resolvedBundleBytesByHash = new ConcurrentHashMap<>();

    public ClientSyncSession(
        final LengPerClientScheduler scheduler,
        final ContentAddressedAssetCache cache,
        final ParallelAssetBakery bakery,
        final ClientHudManager hudManager,
        final ClientKeybindManager keybindManager,
        final ClientPredictionEngine predictionEngine,
        final ClientVisualFxQueue fxQueue
    ) {
        this.scheduler = Objects.requireNonNull(scheduler);
        this.cache = Objects.requireNonNull(cache);
        this.bakery = Objects.requireNonNull(bakery);
        this.hudManager = Objects.requireNonNull(hudManager);
        this.keybindManager = Objects.requireNonNull(keybindManager);
        this.predictionEngine = Objects.requireNonNull(predictionEngine);
        this.fxQueue = Objects.requireNonNull(fxQueue);
    }

    public State state() { return this.state; }
    public Optional<MioClientSyncBundle> currentBundle() { return Optional.ofNullable(this.currentBundle); }
    public Optional<ParallelAssetBakery.VirtualClientResourcePack> mountedVirtualPack() { return Optional.ofNullable(this.mountedVirtualPack); }
    public Optional<CompletableFuture<ParallelAssetBakery.VirtualClientResourcePack>> activeBakeFuture() { return Optional.ofNullable(this.activeBakeFuture); }
    public int lastCacheHitCount() { return this.lastCacheHitCount; }
    public int lastStreamedBundleCount() { return this.lastStreamedBundleCount; }
    public long lastDownloadedBytes() { return this.lastDownloadedBytes; }

    /**
     * 切服或断开连接时清空上一服务器的声明式玩法与虚拟资产状态（换服无需重启客户端）。
     */
    public synchronized void resetForServerSwitch() {
        this.state = State.IDLE;
        this.activeSessionToken = "";
        this.currentBundle = null;
        this.mountedVirtualPack = null;
        this.activeBakeFuture = null;
        this.inFlightChunks.clear();
        this.resolvedBundleBytesByHash.clear();
        this.lastCacheHitCount = 0;
        this.lastStreamedBundleCount = 0;
        this.lastDownloadedBytes = 0;
        this.hudManager.clear();
        this.keybindManager.clear();
        this.predictionEngine.clear();
        this.fxQueue.clear();
    }

    /**
     * 处理来自 LengPer 26.2 服务端的任意 {@code lengper:*} 下行自定义负载帧。
     *
     * @return 若通道归属 LengPer 协议且已处理则返回 {@code true}
     */
    public boolean handleServerPayload(
        final MioKey channelId,
        final byte[] payload,
        final BiConsumer<MioKey, byte[]> packetSender
    ) {
        if (channelId.equals(MioClientProtocol.CHANNEL_HANDSHAKE)) {
            onHandshakeChallenge(payload, packetSender);
            return true;
        }
        if (channelId.equals(MioClientProtocol.CHANNEL_ASSET_MANIFEST)) {
            onSyncBundleManifest(payload, packetSender);
            return true;
        }
        if (channelId.equals(MioClientProtocol.CHANNEL_ASSET_CHUNK)) {
            onAssetChunkFrame(payload);
            return true;
        }
        if (channelId.equals(MioClientProtocol.CHANNEL_HUD_DELTA)) {
            this.hudManager.applyDeltaPacket(payload);
            return true;
        }
        if (channelId.equals(MioClientProtocol.CHANNEL_FX_EMIT)) {
            this.fxQueue.enqueueFromPacket(payload);
            return true;
        }
        return false;
    }

    private void onHandshakeChallenge(final byte[] payload, final BiConsumer<MioKey, byte[]> packetSender) {
        resetForServerSwitch();
        this.state = State.HANDSHAKING;
        final JsonObject obj = JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
        final String token = obj.has("sessionToken") ? obj.get("sessionToken").getAsString() : "";
        this.activeSessionToken = token;

        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("type", "reply");
        reply.put("protocolVersion", MioClientProtocol.PROTOCOL_VERSION);
        reply.put("mcVersion", MioVersionGuard.PINNED_MC_VERSION);
        reply.put("clientVersion", CLIENT_VERSION);
        reply.put("sessionToken", token);
        reply.put("cpuCores", this.scheduler.cpuCores());
        reply.put("workerThreads", this.scheduler.computeWorkers());
        reply.put("multiCoreEnabled", true);

        this.state = State.SYNCING_MANIFEST;
        packetSender.accept(MioClientProtocol.CHANNEL_HANDSHAKE, GSON.toJson(reply).getBytes(StandardCharsets.UTF_8));
    }

    private void onSyncBundleManifest(final byte[] payload, final BiConsumer<MioKey, byte[]> packetSender) {
        final MioClientSyncBundle bundle = GSON.fromJson(
            new String(payload, StandardCharsets.UTF_8),
            MioClientSyncBundle.class
        );
        this.currentBundle = bundle;

        // Immediately load declarative gameplay features (HUD, Keybinds, Predictions)
        this.hudManager.loadDefinitions(bundle.huds());
        this.keybindManager.loadKeybinds(bundle.keybinds());
        this.predictionEngine.loadPredictions(bundle.predictions());

        // Check local SHA-256 CAS cache for every required asset bundle
        final Set<String> localHashes = this.cache.listCachedHashes();
        final Set<String> verifiedHits = new java.util.LinkedHashSet<>();
        int hits = 0;
        if (bundle.assetManifest() != null) {
            for (final MioAssetManifest.BundleEntry entry : bundle.assetManifest().bundles()) {
                if (localHashes.contains(entry.sha256())) {
                    final Optional<byte[]> cachedBytes = this.cache.readVerified(entry.sha256());
                    if (cachedBytes.isPresent()) {
                        this.resolvedBundleBytesByHash.put(entry.sha256(), cachedBytes.get());
                        verifiedHits.add(entry.sha256());
                        hits++;
                    }
                }
            }
        }
        this.lastCacheHitCount = hits;
        this.state = State.STREAMING_CHUNKS;

        // Report verified local cache hashes to server so it only streams missing bundles!
        final byte[] report = GSON.toJson(Map.of("haveHashes", verifiedHits)).getBytes(StandardCharsets.UTF_8);
        packetSender.accept(MioClientProtocol.CHANNEL_ASSET_CHUNK, report);
    }

    private void onAssetChunkFrame(final byte[] frame) {
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(frame))) {
            final int frameType = dis.readUnsignedByte();
            if (frameType == 1) {
                final int hashLen = dis.readUnsignedShort();
                final byte[] hashBytes = dis.readNBytes(hashLen);
                final String sha256 = new String(hashBytes, StandardCharsets.UTF_8);
                final int chunkIndex = dis.readInt();
                final int totalChunks = dis.readInt();
                final int dataLen = dis.readInt();
                final byte[] chunkData = dis.readNBytes(dataLen);

                this.lastDownloadedBytes += chunkData.length;
                final ChunkAccumulator acc = this.inFlightChunks.computeIfAbsent(
                    sha256, h -> new ChunkAccumulator(h, totalChunks)
                );
                if (acc.accept(chunkIndex, chunkData)) {
                    final byte[] fullCompressed = acc.assemble();
                    this.cache.putVerified(sha256, fullCompressed);
                    this.resolvedBundleBytesByHash.put(sha256, fullCompressed);
                    this.inFlightChunks.remove(sha256);
                    this.lastStreamedBundleCount++;
                }
            } else if (frameType == 2) {
                // STREAM_COMPLETE -> kick off multi-core parallel asset baking!
                final int bundlesSent = dis.readInt();
                LOGGER.info("LengPer Client asset stream complete (sent={}, cacheHits={}, downloaded={} bytes). Starting parallel multi-core baking...",
                    bundlesSent, this.lastCacheHitCount, this.lastDownloadedBytes);
                triggerParallelBaking();
            }
        } catch (IOException e) {
            this.state = State.FAILED;
            LOGGER.error("Failed to decode LengPer asset chunk frame", e);
        }
    }

    private void triggerParallelBaking() {
        final MioClientSyncBundle bundle = this.currentBundle;
        if (bundle == null || bundle.assetManifest() == null || bundle.assetManifest().bundles().isEmpty()) {
            this.state = State.READY;
            return;
        }
        this.state = State.BAKING_PARALLEL;
        final Map<String, byte[]> bytesByPlugin = new LinkedHashMap<>();
        final Map<String, String> hashByPlugin = new LinkedHashMap<>();
        for (final MioAssetManifest.BundleEntry entry : bundle.assetManifest().bundles()) {
            final byte[] gz = this.resolvedBundleBytesByHash.get(entry.sha256());
            if (gz != null) {
                bytesByPlugin.put(entry.pluginId(), gz);
                hashByPlugin.put(entry.pluginId(), entry.sha256());
            }
        }
        final String packKey = this.activeSessionToken.isBlank() ? "session" : this.activeSessionToken.substring(0, Math.min(8, this.activeSessionToken.length()));
        final var future = this.bakery.bakeVirtualResourcePackAsync(
            bytesByPlugin,
            hashByPlugin,
            this.cache.activeVirtualPackPath(packKey)
        ).whenComplete((pack, err) -> {
            if (err != null) {
                this.state = State.FAILED;
                LOGGER.error("Parallel client asset baking failed", err);
            } else {
                this.mountedVirtualPack = pack;
                this.state = State.READY;
                this.scheduler.enqueueMainThreadCommit(() ->
                    LOGGER.info("Mounted LengPer virtual client ResourcePack '{}' ({} assets, {} JSON, {} PNG, baked in {}ms)",
                        pack.packZipPath().getFileName(), pack.totalAssetFiles(),
                        pack.parsedJsonCount(), pack.validatedTextureCount(), pack.bakeDurationMs())
                );
            }
        });
        this.activeBakeFuture = future;
    }
}
