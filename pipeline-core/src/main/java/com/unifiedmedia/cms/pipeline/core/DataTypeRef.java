package com.unifiedmedia.cms.pipeline.core;

import java.io.Serializable;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 类型化数据类型引用（PLUGIN-01B）— 端口数据契约的唯一标识，取代自由字符串
 * （{@code "file"}、{@code "vfs_file"}、{@code "file|vfs_file|url"}、{@code "enrichment_result"}）。
 *
 * <p><b>精确格式：</b>{@code namespace:name@majorVersion}
 * <ul>
 *   <li>namespace：{@code [a-z][a-z0-9-]{0,63}} — 小写字母开头，仅小写字母/数字/连字符；</li>
 *   <li>name：{@code [a-z][a-z0-9-]{0,63}} — 同 namespace 规则；</li>
 *   <li>majorVersion：正整数（{@code > 0}）。</li>
 * </ul>
 * 例如：{@code core:vfs-file@1}、{@code core:metadata-patch@1}。
 *
 * <p><b>兼容性规则（集中于此，禁止散落字符串比较）：</b>
 * 当前阶段仅当 namespace、name、majorVersion 三者全部相等时兼容
 * （{@link #isCompatibleWith}）。次版本/补丁层级未来引入时只允许在此处扩展判断，
 * 不得在端口/引擎/前端另行实现。
 *
 * <p><b>扩展性：</b>标准类型以常量提供（{@code core} namespace），但本类不是 enum ——
 * 插件可声明任意合法自定义 namespace 类型（如 {@code myplugin:custom-payload@1}），
 * 无需修改后端代码。
 *
 * <p>不可变、可校验；{@link #toString()} 输出规范格式，可直接用于展示与序列化。
 * 不含任何敏感信息。校验失败抛 {@link IllegalArgumentException}，消息不含原始输入全文
 * （截断至 64 字符），避免把超长脏数据带进日志。
 */
public final class DataTypeRef implements Serializable {

    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern NAME_PATTERN = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern VERSION_PATTERN = Pattern.compile("[1-9][0-9]*");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");

    /** 单个引用字符串最大长度（namespace 64 + ':' + name 64 + '@' + 版本位数）。 */
    public static final int MAX_LENGTH = 140;

    // ==================== 标准类型常量（core namespace） ====================

    /** 文件产物引用：VFS 存储对象或任务沙盒内暂存文件（运行时载荷 VfsFile / java.io.File）。 */
    public static final DataTypeRef VFS_FILE = parse("core:vfs-file@1");
    /** 规范化书籍文档（PLUGIN-02B：格式专用 Reader → 格式无关 Analyzer 的中间载荷）。 */
    public static final DataTypeRef BOOK_DOCUMENT = parse("core:book-document@1");
    /** 类型化章节目录（PLUGIN-02C：ChapterParser 产出，Analyzer 章节感知分块消费）。 */
    public static final DataTypeRef CHAPTER_CATALOG = parse("core:chapter-catalog@1");
    /** 显式汇聚元数据（PLUGIN-02D：MetadataResolver 唯一决出，Converter/Assembler 消费）。 */
    public static final DataTypeRef RESOLVED_METADATA = parse("core:resolved-metadata@1");
    /** 元数据补丁（EnrichmentResult 等增量合并载荷）。 */
    public static final DataTypeRef METADATA_PATCH = parse("core:metadata-patch@1");
    /** 通用媒体资产候选（单个）。 */
    public static final DataTypeRef MEDIA_ARTIFACT_CANDIDATE = parse("core:media-artifact-candidate@1");
    /** 通用媒体资产候选集合。 */
    public static final DataTypeRef MEDIA_ARTIFACT_CANDIDATE_SET = parse("core:media-artifact-candidate-set@1");
    /** 已归档媒体资产。 */
    public static final DataTypeRef MEDIA_ARTIFACT = parse("core:media-artifact@1");
    /** 最终资产组装清单（AssetAssembler 输出 / PublicationPlanner 输入）。 */
    public static final DataTypeRef ASSET_MANIFEST = parse("core:asset-manifest@1");
    /** 发布计划（PublicationPlanner 输出 / AssetPublisher 输入）。 */
    public static final DataTypeRef PUBLICATION_PLAN = parse("core:publication-plan@1");

    private final String namespace;
    private final String name;
    private final int majorVersion;
    private final String canonical;

    private DataTypeRef(String namespace, String name, int majorVersion) {
        this.namespace = namespace;
        this.name = name;
        this.majorVersion = majorVersion;
        this.canonical = namespace + ":" + name + "@" + majorVersion;
    }

    /** 解析 {@code namespace:name@majorVersion} 格式的引用，非法即抛异常。 */
    public static DataTypeRef parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("数据类型引用不能为 null 或空白");
        }
        if (value.length() > MAX_LENGTH || CONTROL_CHARS.matcher(value).find()) {
            throw new IllegalArgumentException("数据类型引用非法：超长或含控制字符");
        }
        String[] head = value.split(":", -1);
        if (head.length != 2) {
            throw new IllegalArgumentException("数据类型引用非法：必须形如 namespace:name@majorVersion");
        }
        String[] tail = head[1].split("@", -1);
        if (tail.length != 2) {
            throw new IllegalArgumentException("数据类型引用非法：必须恰好一个 '@' 版本分隔符");
        }
        if (!NAMESPACE_PATTERN.matcher(head[0]).matches()) {
            throw new IllegalArgumentException("数据类型引用非法：namespace 必须以小写字母开头，仅含小写字母/数字/连字符");
        }
        if (!NAME_PATTERN.matcher(tail[0]).matches()) {
            throw new IllegalArgumentException("数据类型引用非法：name 必须以小写字母开头，仅含小写字母/数字/连字符");
        }
        if (!VERSION_PATTERN.matcher(tail[1]).matches()) {
            throw new IllegalArgumentException("数据类型引用非法：majorVersion 必须为正整数");
        }
        return new DataTypeRef(head[0], tail[0], Integer.parseInt(tail[1]));
    }

    /** 按字段构造（等价于 parse(ns + ":" + name + "@" + major)，字段单独校验）。 */
    public static DataTypeRef of(String namespace, String name, int majorVersion) {
        return parse(namespace + ":" + name + "@" + majorVersion);
    }

    public String getNamespace() { return namespace; }
    public String getName() { return name; }
    public int getMajorVersion() { return majorVersion; }

    /**
     * 兼容性判断的唯一入口（PLUGIN-01B：仅同 namespace + name + majorVersion 兼容）。
     * 未来次版本兼容策略只允许在此方法内扩展。
     */
    public boolean isCompatibleWith(DataTypeRef other) {
        if (other == null) return false;
        return namespace.equals(other.namespace)
                && name.equals(other.name)
                && majorVersion == other.majorVersion;
    }

    /** 规范格式 {@code namespace:name@majorVersion}。 */
    @Override
    public String toString() {
        return canonical;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DataTypeRef that)) return false;
        return majorVersion == that.majorVersion
                && namespace.equals(that.namespace)
                && name.equals(that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(namespace, name, majorVersion);
    }
}
