package org.lengper.client.multicore;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * LengPer 26.2 客户端多核并发资产解压、校验与模型烘焙管线（Parallel Asset Bakery）。
 * <p>
 * 玩家进服接收到所有服务端澪式插件资产包后，在 {@link LengPerClientScheduler} 的多核计算池上并行执行：
 * GZIP 解压 → ZIP 提取 → JSON 模型/方块状态/语言预解析 → PNG 像素头尺寸预校验 → 合成可直接挂载的
 * Minecraft 26.2 虚拟客户端资源包（含 {@code pack.mcmeta}），全程 0ms 阻塞主渲染线程。
 */
public final class ParallelAssetBakery {

    /** Minecraft 26.2 客户端虚拟资源包元信息 */
    private static final String CLIENT_PACK_MCMETA = """
        {
          "pack": {
            "description": "LengPer 26.2 Streamed Server Assets (Virtual Pack)",
            "pack_format": 64,
            "supported_formats": [46, 120]
          }
        }
        """;

    public record TextureMeta(String path, int width, int height) {
    }

    public record BakedBundleResult(
        String pluginId,
        String sha256,
        Map<String, byte[]> files,
        Map<String, JsonElement> parsedJsonAssets,
        List<TextureMeta> validatedTextures,
        String workerThreadName
    ) {
    }

    public record VirtualClientResourcePack(
        Path packZipPath,
        int totalAssetFiles,
        int parsedJsonCount,
        int validatedTextureCount,
        int bundleCount,
        long bakeDurationMs
    ) {
    }

    private final LengPerClientScheduler scheduler;

    public ParallelAssetBakery(final LengPerClientScheduler scheduler) {
        this.scheduler = Objects.requireNonNull(scheduler);
    }

    /**
     * 多核并行解码并烘焙全部服务端资产包，合并输出单个可热挂载的虚拟客户端 ResourcePack ZIP。
     */
    public CompletableFuture<VirtualClientResourcePack> bakeVirtualResourcePackAsync(
        final Map<String, byte[]> compressedBundlesByPluginId,
        final Map<String, String> hashesByPluginId,
        final Path outputPackZip
    ) {
        final long startNs = System.nanoTime();
        final List<CompletableFuture<BakedBundleResult>> futures = new ArrayList<>(compressedBundlesByPluginId.size());

        for (final Map.Entry<String, byte[]> entry : compressedBundlesByPluginId.entrySet()) {
            final String pluginId = entry.getKey();
            final byte[] gzBytes = entry.getValue();
            final String sha256 = hashesByPluginId.getOrDefault(pluginId, "");
            futures.add(this.scheduler.supplyCompute(() -> decodeAndBakeSingle(pluginId, sha256, gzBytes)));
        }

        return CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0]))
            .thenApplyAsync(ignored -> {
                final List<BakedBundleResult> results = futures.stream()
                    .map(CompletableFuture::join)
                    .sorted(Comparator.comparing(BakedBundleResult::pluginId))
                    .toList();
                return assembleMergedZip(results, outputPackZip, startNs);
            }, this.scheduler.computePool());
    }

    private BakedBundleResult decodeAndBakeSingle(final String pluginId, final String sha256, final byte[] gzBytes) {
        final Map<String, byte[]> files = new LinkedHashMap<>();
        final Map<String, JsonElement> parsedJson = new LinkedHashMap<>();
        final List<TextureMeta> textures = new ArrayList<>();

        try (GZIPInputStream gzis = new GZIPInputStream(new ByteArrayInputStream(gzBytes));
             ZipInputStream zis = new ZipInputStream(gzis)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                final String name = entry.getName();
                final byte[] content = zis.readAllBytes();
                files.put(name, content);

                if (name.endsWith(".json")) {
                    final JsonElement parsed = JsonParser.parseString(new String(content, StandardCharsets.UTF_8));
                    parsedJson.put(name, parsed);
                } else if (name.endsWith(".png")) {
                    final TextureMeta png = inspectPngHeader(name, content);
                    if (png != null) {
                        textures.add(png);
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to decode streamed asset bundle for plugin '" + pluginId + "'", e);
        }

        return new BakedBundleResult(
            pluginId, sha256, files, parsedJson, textures, Thread.currentThread().getName()
        );
    }

    private VirtualClientResourcePack assembleMergedZip(
        final List<BakedBundleResult> bundles,
        final Path outputPackZip,
        final long startNs
    ) {
        try {
            if (outputPackZip.getParent() != null) {
                Files.createDirectories(outputPackZip.getParent());
            }
            final Path tempFile = outputPackZip.resolveSibling(outputPackZip.getFileName() + ".tmp");
            final Map<String, byte[]> merged = new LinkedHashMap<>();
            int jsonCount = 0;
            int texCount = 0;

            for (final BakedBundleResult b : bundles) {
                merged.putAll(b.files());
                jsonCount += b.parsedJsonAssets().size();
                texCount += b.validatedTextures().size();
            }

            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tempFile))) {
                zos.putNextEntry(new ZipEntry("pack.mcmeta"));
                zos.write(CLIENT_PACK_MCMETA.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();

                for (final Map.Entry<String, byte[]> e : merged.entrySet()) {
                    zos.putNextEntry(new ZipEntry(e.getKey()));
                    zos.write(e.getValue());
                    zos.closeEntry();
                }
            }
            Files.move(tempFile, outputPackZip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            final long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            return new VirtualClientResourcePack(
                outputPackZip, merged.size(), jsonCount, texCount, bundles.size(), durationMs
            );
        } catch (IOException e) {
            throw new IllegalStateException("Failed to assemble virtual client resource pack at " + outputPackZip, e);
        }
    }

    /**
     * 快速解析标准 PNG IHDR 头（24 字节，无需创建 AWT BufferedImage 即可在无头与多核环境下安全验证贴图宽高）。
     */
    private static TextureMeta inspectPngHeader(final String path, final byte[] bytes) {
        if (bytes.length < 24) {
            return null;
        }
        if ((bytes[0] & 0xFF) != 0x89 || bytes[1] != 0x50 || bytes[2] != 0x4E || bytes[3] != 0x47) {
            return null;
        }
        final ByteBuffer buf = ByteBuffer.wrap(bytes, 16, 8);
        final int width = buf.getInt();
        final int height = buf.getInt();
        return new TextureMeta(path, width, height);
    }
}
