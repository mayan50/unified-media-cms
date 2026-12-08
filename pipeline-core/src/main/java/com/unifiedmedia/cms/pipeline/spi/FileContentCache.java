package com.unifiedmedia.cms.pipeline.spi;

import java.nio.file.Path;
import java.util.Objects;

/** 版本化远端副本。先验证访问权限/当前版本；只读使用，TemporaryFileService 负责归还。 */
public interface FileContentCache {
    boolean isEnabled();
    Path acquire(ContentIdentity identity, ContentLoader loader);

    /** 来源范围+资源+可靠版本的 SHA-256，不携带原始 URL、路径或凭据。 */
    record ContentIdentity(String opaqueKey, String displayName) {
        public ContentIdentity {
            if (opaqueKey == null || !opaqueKey.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("Invalid file cache identity");
            Objects.requireNonNull(displayName, "File display name is required");
            if (displayName.isBlank() || displayName.equals(".") || displayName.equals("..")
                    || displayName.length() > 255 || displayName.contains("/")
                    || displayName.contains("\\") || displayName.chars().anyMatch(c -> c < 32 || c == 127))
                throw new IllegalArgumentException("Invalid file cache display name");
        }
        @Override public String toString() { return "ContentIdentity{opaqueKey=***}"; }
    }
    @FunctionalInterface
    interface ContentLoader { void writeTo(Path destination) throws Exception; }
}
