package com.unifiedmedia.cms.resources;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonParser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

/** 单实例本地持久化登记。只解析自身 UUID JSON 索引，不扫描并认领未知数据文件。 */
final class ResourceFileLedger {
    enum Kind { WORKSPACE, STAGING, CACHE }
    enum State { ACTIVE, FILLING, READY }
    record Entry(int schemaVersion, UUID id, Kind kind, UUID owner, String fileName,
                 String cacheKey, String displayName, State state, long createdAt, long lastUsedAt,
                 long byteSize, String contentHash, boolean invalidated) {
        Entry {
            if (schemaVersion != 1 || id == null || kind == null || state == null
                    || createdAt < 0 || lastUsedAt < 0 || byteSize < 0)
                throw new IllegalArgumentException("Invalid resource index");
            validateName(displayName);
            if (displayName.length() > 255) throw new IllegalArgumentException("Invalid resource name");
            if (kind == Kind.WORKSPACE) {
                if (owner == null || cacheKey != null || contentHash != null || state != State.ACTIVE || invalidated)
                    throw new IllegalArgumentException("Invalid workspace index");
                validateName(fileName);
            } else {
                if (owner != null || !Objects.equals(fileName, "resource-" + id + ".tmp"))
                    throw new IllegalArgumentException("Invalid staging index");
                if (kind == Kind.CACHE) {
                    if (cacheKey == null || !cacheKey.matches("[0-9a-f]{64}") || state == State.ACTIVE
                            || (state == State.READY && (contentHash == null || !contentHash.matches("[0-9a-f]{64}"))))
                        throw new IllegalArgumentException("Invalid cache index");
                } else if (cacheKey != null || contentHash != null || state != State.ACTIVE || invalidated)
                    throw new IllegalArgumentException("Invalid temporary index");
            }
        }
        Entry changed(State next, long usedAt, long size, String hash, boolean discard) {
            return new Entry(1, id, kind, owner, fileName, cacheKey, displayName, next, createdAt, usedAt, size, hash, discard);
        }
        Path resolve(Path root) {
            return kind == Kind.WORKSPACE
                    ? root.resolve("workspaces").resolve(owner.toString()).resolve(id.toString()).resolve(fileName)
                    : root.resolve("staging").resolve(fileName);
        }
    }

    private final Path root;
    private final Path index;
    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    ResourceFileLedger(Path root) throws IOException {
        this.root = root; index = root.resolve(".index"); checkedDirectory(index);
    }
    Path root() { return root; }
    List<Entry> load() throws IOException {
        List<Entry> entries = new ArrayList<>();
        try (var records = Files.newDirectoryStream(index, "*.json")) {
            for (Path record : records) {
                if (Files.isSymbolicLink(record) || !Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(record) > 16384) throw new IOException("Invalid resource index");
                Entry entry;
                try (var input = Files.newInputStream(record)) {
                    byte[] bytes = input.readNBytes(16385);
                    if (bytes.length > 16384) throw new IOException("Invalid resource index");
                    entry = mapper.readValue(bytes, Entry.class);
                }
                catch (RuntimeException e) { throw new IOException("Invalid resource index"); }
                if (!record.getFileName().toString().equals(entry.id() + ".json"))
                    throw new IOException("Invalid resource index");
                entries.add(entry);
            }
        }
        return List.copyOf(entries);
    }
    void save(Entry entry) throws IOException {
        checkedDirectory(index);
        Path pending = Files.createTempFile(index, ".pending-", ".tmp");
        try {
            byte[] bytes = mapper.writeValueAsBytes(entry);
            try (FileChannel channel = FileChannel.open(pending, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(pending, index.resolve(entry.id() + ".json"), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(pending); }
    }
    void remove(Entry entry) throws IOException {
        checkedDirectory(index); Files.deleteIfExists(index.resolve(entry.id() + ".json"));
    }
    void checkedDirectory(Path directory) throws IOException {
        if (!directory.normalize().startsWith(root)) throw new IOException("Invalid resource directory");
        Path current = root;
        for (Path segment : root.relativize(directory)) {
            current = current.resolve(segment);
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                try { Files.createDirectory(current); } catch (FileAlreadyExistsException ignored) { /* 下方重新校验 */ }
            }
            if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)
                    || !current.toRealPath().startsWith(root)) throw new IOException("Invalid resource directory");
        }
    }
    static void validateName(String name) {
        if (name == null || name.isBlank() || name.length() > 255 || name.equals(".") || name.equals("..")
                || name.contains("/") || name.contains("\\") || name.chars().anyMatch(c -> c < 32 || c == 127))
            throw new IllegalArgumentException("临时文件名必须是有效的单段名称");
    }
}
