package org.lengper.client.sync;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * LengPer 客户端本地内容寻址资产缓存（Content-Addressed Storage, SHA-256 CAS）。
 * <p>
 * 默认落盘于 {@code ~/.lengper/cache/sha256/<前两位哈希>/<完整sha256>.gzzip}：
 * 玩家第二次进入同一服务器（或切换共享插件的群组子服）时 100% 命中本地缓存，实现 0 字节秒进！
 */
public final class ContentAddressedAssetCache {

    private final Path rootDir;

    public ContentAddressedAssetCache(final Path rootDir) {
        this.rootDir = rootDir;
    }

    public static Path defaultCacheDirectory() {
        final String override = System.getProperty("lengper.client.cacheDir");
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim());
        }
        return Path.of(System.getProperty("user.home"), ".lengper", "cache");
    }

    public Path rootDir() {
        return this.rootDir;
    }

    public boolean containsValid(final String sha256) {
        final Path p = pathForHash(sha256);
        if (!Files.isRegularFile(p)) {
            return false;
        }
        try {
            final byte[] data = Files.readAllBytes(p);
            return sha256.equalsIgnoreCase(sha256Hex(data));
        } catch (IOException ignored) {
            return false;
        }
    }

    public Optional<byte[]> readVerified(final String sha256) {
        final Path p = pathForHash(sha256);
        if (!Files.isRegularFile(p)) {
            return Optional.empty();
        }
        try {
            final byte[] data = Files.readAllBytes(p);
            if (!sha256.equalsIgnoreCase(sha256Hex(data))) {
                Files.deleteIfExists(p);
                return Optional.empty();
            }
            return Optional.of(data);
        } catch (IOException ignored) {
            return Optional.empty();
        }
    }

    /**
     * 校验 SHA-256 后原子落盘（先写临时文件再原子重命名，防掉电损坏缓存）。
     */
    public void putVerified(final String expectedSha256, final byte[] compressedBytes) throws IOException {
        final String actual = sha256Hex(compressedBytes);
        if (!expectedSha256.equalsIgnoreCase(actual)) {
            throw new IllegalArgumentException(
                "Asset bundle SHA-256 mismatch: expected=" + expectedSha256 + ", actual=" + actual
            );
        }
        final Path target = pathForHash(expectedSha256);
        Files.createDirectories(target.getParent());
        final Path tmp = target.resolveSibling(target.getFileName() + ".tmp." + Thread.currentThread().threadId());
        Files.write(tmp, compressedBytes);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * 列出本地已缓存的全部合法 SHA-256 哈希集合（进服上报给服务端做增量差分）。
     */
    public Set<String> listCachedHashes() {
        final Path shaRoot = this.rootDir.resolve("sha256");
        if (!Files.isDirectory(shaRoot)) {
            return Set.of();
        }
        final Set<String> hashes = new LinkedHashSet<>();
        try (Stream<Path> walk = Files.walk(shaRoot, 2)) {
            walk.filter(Files::isRegularFile).forEach(file -> {
                final String name = file.getFileName().toString();
                if (name.endsWith(".gzzip")) {
                    final String hash = name.substring(0, name.length() - ".gzzip".length());
                    if (hash.length() == 64) {
                        hashes.add(hash);
                    }
                }
            });
        } catch (IOException ignored) {
            // ignore corrupted walk
        }
        return hashes;
    }

    public Path activeVirtualPackPath(final String sessionId) {
        return this.rootDir.resolve("active-packs").resolve("lengper-" + sessionId + ".zip");
    }

    private Path pathForHash(final String sha256) {
        final String lower = sha256.toLowerCase();
        final String bucket = lower.length() >= 2 ? lower.substring(0, 2) : "00";
        return this.rootDir.resolve("sha256").resolve(bucket).resolve(lower + ".gzzip");
    }

    public static String sha256Hex(final byte[] data) {
        try {
            final MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
