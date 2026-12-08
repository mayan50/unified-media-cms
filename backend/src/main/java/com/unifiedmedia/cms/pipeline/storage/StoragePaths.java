package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import java.nio.file.Path;

/** Resource addresses are independent of browsing defaults and node configuration. */
public final class StoragePaths {
    private StoragePaths() {}

    public static String resource(StorageConnection node, String value) {
        require(value);
        return switch (node.getProviderType()) {
            case "LOCAL" -> local(value).toString();
            case "WEBDAV" -> "/" + remote(value);
            case "S3", "MINIO" -> remote(value);
            // External adapters expose stable logical addresses; their HTTP/ID translation stays inside the driver.
            default -> value.startsWith("/") ? "/" + remote(value) : remote(value);
        };
    }

    public static String directory(StorageConnection node, String value) {
        String address = resource(node, value);
        return address.isEmpty() ? "/" : address;
    }

    public static Path local(String value) {
        require(value);
        Path path = Path.of(value);
        if (!path.isAbsolute()) throw new IllegalArgumentException("本地文件必须使用绝对路径，请选择实际目录");
        return path.normalize();
    }

    public static String remote(String value) {
        require(value);
        if (value.startsWith("//")) throw new IllegalArgumentException("存储路径含空路径段");
        // Exactly one UI-leading slash denotes the service/bucket root, not a second prefix.
        String result = value.startsWith("/") ? value.substring(1) : value;
        if (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        if (result.contains("//")) throw new IllegalArgumentException("存储路径含空路径段");
        return result;
    }

    public static String join(StorageConnection node, String directory, String relative) {
        require(directory);
        require(relative);
        if (relative.startsWith("/")) throw new IllegalArgumentException("发布条目必须是相对路径");
        return resource(node, directory + (directory.endsWith("/") ? "" : "/") + relative);
    }

    public static void requireFile(StorageConnection node, String path) {
        String address = resource(node, path);
        if (address.isEmpty() || address.equals("/") || (node.getProviderType().equals("LOCAL") && local(path).getParent() == null))
            throw new IllegalArgumentException("不能将存储根位置作为文件操作对象");
    }

    private static void require(String value) {
        if (value == null || value.isBlank() || value.indexOf('\\') >= 0 || value.contains("://")
                || value.chars().anyMatch(c -> c < 32 || c == 127))
            throw new IllegalArgumentException("存储路径不合法");
        for (String part : value.split("/", -1)) {
            if (part.equals("..") || part.equals(".")) throw new IllegalArgumentException("存储路径不能包含跳转段");
        }
    }
}
