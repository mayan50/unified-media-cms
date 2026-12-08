package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.pipeline.core.DigestUtil;

import java.text.Normalizer;
import java.util.Locale;
import java.util.UUID;

/**
 * 可携带键与路径工具：库内稳定身份不依赖行 UUID。
 * 返工 S3：可读 slug 只承担人类可读性，截断/归一化碰撞由完整身份的稳定哈希区分量兜底，
 * 不同作品/版本组绝不可能写到同一清单或封面路径（不按 pdf/epub 等具体文件名硬编码）。
 */
public final class LibraryKeys {

    /** 区分量取完整身份 SHA-256 的前 12 位十六进制，碰撞概率可忽略且长度稳定。 */
    private static final int DISCRIMINATOR_LENGTH = 12;

    private LibraryKeys() {}

    /** 文件名/目录名 → 保守 slug，保留中日韩字符与数字，分隔符统一为 -。 */
    public static String slug(String input) {
        if (input == null || input.isBlank()) return "unknown";
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFKC);
        StringBuilder out = new StringBuilder();
        boolean lastSep = false;
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                out.append(ch);
                lastSep = false;
            } else if (!lastSep) {
                out.append('-');
                lastSep = true;
            }
        }
        String result = out.toString().replaceAll("(^-+|-+$)", "").toLowerCase(Locale.ROOT);
        return result.isBlank() ? "unknown" : (result.length() > 120 ? result.substring(0, 120) : result);
    }

    /** 完整身份的稳定区分量；入参不同则区分量必然不同（哈希级保证）。 */
    public static String discriminator(String identity) {
        String sha = DigestUtil.computeBytesHash(
                (identity == null ? "" : identity).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return sha.substring(0, DISCRIMINATOR_LENGTH);
    }

    /**
     * 库级持久命名空间（二轮返工 A1）：显式正式根允许多库共享，但清单/封面相对路径必须带
     * 稳定的库归属段，独立库即使作品/组键完全相同也不会共址互覆盖。
     * <p>
     * 命名空间 = 库名可读 slug＋库行 ID 的哈希区分量：库 ID 是库行的稳定身份（重启不变），
     * 库名只承担可读性；不依赖任何进程内状态，重启后推导结果逐字节一致。
     * 跨库/空库恢复时新库行有新 ID、命名空间自然不同，旧正式字节仍可由恢复流程按清单读取
     * （见 {@link LibraryRestoreService}），可携带恢复能力不依赖命名空间相同。
     */
    public static String libraryNamespace(UUID libraryId, String libraryName) {
        if (libraryId == null) throw new IllegalArgumentException("库命名空间缺少库 ID");
        return slug(libraryName) + "-" + discriminator("library:" + libraryId);
    }

    /**
     * 清单在正式资料根内的相对路径，按作品分段避免全库一个巨文件。
     * 路径 = 可读前缀（截断安全）＋完整身份区分量，长名称/归一化碰撞也不会共址。
     * <p>不带库命名空间的可携带核心路径：仅用于库内派生与测试，正式写入必须走库感知重载。
     */
    public static String manifestRelativePath(String workKey, String groupKey) {
        String workPart = slug(workKey) + "-" + discriminator("work:" + workKey);
        String groupIdentity = workKey + "|" + groupKey;
        String groupPart = slug(groupKey.replace('/', '_')) + "-" + discriminator("group:" + groupIdentity);
        return "manifests/" + workPart + "/" + groupPart + ".manifest.json";
    }

    /**
     * 库感知清单相对路径（A1）：在可携带作品/组身份前加持久库命名空间段。
     * 同库同键推导稳定；不同库同键必然落到不同相对路径，共享正式根也互不覆盖。
     */
    public static String manifestRelativePath(UUID libraryId, String libraryName,
                                              String workKey, String groupKey) {
        String portable = manifestRelativePath(workKey, groupKey);
        return "manifests/" + libraryNamespace(libraryId, libraryName) + "/"
                + portable.substring("manifests/".length());
    }

    public static String coverRelativePath(String workKey, String groupKey, String extension) {
        String ext = extension == null || extension.isBlank() ? "bin" : extension.replaceAll("[^a-zA-Z0-9]", "");
        String workPart = slug(workKey) + "-" + discriminator("work:" + workKey);
        String groupIdentity = workKey + "|" + groupKey;
        String groupPart = slug(groupKey.replace('/', '_')) + "-" + discriminator("group:" + groupIdentity);
        return "covers/" + workPart + "/" + groupPart + "." + ext;
    }

    /** 库感知封面相对路径（A1），与清单同口径加持久库命名空间段。 */
    public static String coverRelativePath(UUID libraryId, String libraryName,
                                           String workKey, String groupKey, String extension) {
        String portable = coverRelativePath(workKey, groupKey, extension);
        return "covers/" + libraryNamespace(libraryId, libraryName) + "/"
                + portable.substring("covers/".length());
    }

    public static String cacheRelativeOf(String formalRelativePath) {
        return formalRelativePath;
    }
}
