package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.pipeline.spi.FileContentCache.ContentIdentity;
import java.nio.file.*;
import java.util.UUID;

/** 浏览器验收的合成输入：走真实缓存接口建副本，不造 JSON 索引，不访问外部来源。 */
public final class FileCacheBrowserSeed {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("需要空的隔离验收目录");
        Path root = Path.of(args[0]).toRealPath();
        try (var children = Files.list(root)) {
            if (children.findAny().isPresent()) throw new IllegalArgumentException("验收目录必须为空");
        }
        var files = new FilesystemTemporaryFileService(root.resolve("resources").toString());
        String[] names = { "青山.txt", "远行.txt", "夜航.txt", "春雨.txt", "孤岛.txt" };
        for (int i = 0; i < names.length; i++) {
            Path borrowed = files.acquire(new ContentIdentity(String.format("%064x", i + 1), names[i]),
                    path -> Files.writeString(path, "synthetic-cache-bytes"));
            files.releaseFile(borrowed);
        }
        files.createWorkspaceFile(UUID.randomUUID(), "待恢复.epub");
        Files.writeString(root.resolve("resources/未登记原文件.txt"), "original-sentinel");
        Files.writeString(root.resolve("正式产物.epub"), "published-sentinel");
    }
}
