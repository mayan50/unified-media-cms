package com.unifiedmedia.cms.pipeline.core;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 结构化密钥引用值（SEC-01A）— 持久化到节点 {@code secret} 字段时，值可以是：
 * <ul>
 *   <li>原始字符串（明文，本阶段仍兼容；DB 迁移见 SEC-01B/C）；或</li>
 *   <li>{@code {"$secretRef": "env:JJWXC_COOKIE"}} — 引用，本身不是密钥值。</li>
 * </ul>
 *
 * <p><b>精确结构（唯一合法形态）：</b>对象<b>恰好</b>一个键 {@code $secretRef}，其值为
 * {@code scheme:reference} 字符串。scheme 语法为 {@code [a-zA-Z][a-zA-Z0-9_-]*}
 * （{@code env}、{@code managed} 是当前约定示例；SEC-01B 的 resolver 再做 provider allowlist），
 * reference 非空且整体不超过 {@link #MAX_REF_LENGTH}，且不含控制字符/换行/NUL。
 * 缺 scheme、空 reference、超长、非法 scheme、任何额外字段均为非法引用。</p>
 *
 * <p>本类型只定义 <b>引用契约</b>（创建、识别、解析、校验、转 Map）。不实现：
 * <ul>
 *   <li>{@code managed:} 密钥数据库；</li>
 *   <li>加密；</li>
 *   <li>环境变量读取 / 运行时 secret resolver；</li>
 *   <li>密钥 CRUD API。</li>
 * </ul>
 * 这些属于 SEC-01B/C。绝不读取环境变量、绝不解析引用指向的密钥。</p>
 *
 * <p>不依赖 Spring / JPA / Controller / 具体插件。{@link #toString()} 只输出脱敏标记
 * （{@code SecretRef{scheme=..., reference=***}}），绝不输出完整 reference 或任何密钥值。
 * 校验异常消息也不包含原始输入（避免调用方记录异常时泄漏）。</p>
 */
public final class SecretRef implements Serializable {

    /** JSON 键名：结构化引用的唯一标记字段。 */
    public static final String REF_KEY = "$secretRef";

    /** 单条引用 JSON 字符串最大长度（含 "$secretRef" 外壳、scheme 与引用标识）。 */
    public static final int MAX_REF_LENGTH = 2048;

    /** 合法 scheme 语法（本层只做语法校验，允许扩展；provider allowlist 在 SEC-01B）。 */
    private static final Pattern SCHEME_PATTERN = Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]*");

    /** 禁止的控制字符：\u0000-\u001f（含换行 \n、\r）、\u007f。 */
    private static final Pattern CONTROL_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");

    private static final long serialVersionUID = 1L;

    private final String scheme;
    private final String reference;

    private SecretRef(String scheme, String reference) {
        this.scheme = scheme;
        this.reference = reference;
    }

    // ==================== 创建与解析 ====================

    /**
     * 从 {@code scheme:reference} 原始字符串解析并构造引用。
     * <p>校验：scheme 语法合法、reference 非空、整体长度不超 {@link #MAX_REF_LENGTH}、
     * 不含控制字符/换行/NUL。异常消息不包含原始输入。</p>
     *
     * @throws IllegalArgumentException 校验失败
     */
    public static SecretRef parse(String raw) throws IllegalArgumentException {
        failIf(raw == null, "secretRef 引用不能为 null");
        failIf(raw.length() > MAX_REF_LENGTH, "secretRef 引用超过最大长度");
        int colon = raw.indexOf(':');
        failIf(colon <= 0, "secretRef 缺少合法的 scheme:reference 分隔");
        String scheme = raw.substring(0, colon);
        String reference = raw.substring(colon + 1);
        failIf(!SCHEME_PATTERN.matcher(scheme).matches(), "secretRef scheme 语法非法");
        failIf(reference.isEmpty(), "secretRef 引用标识为空");
        failIf(CONTROL_PATTERN.matcher(reference).find(), "secretRef 引用含控制字符");
        return new SecretRef(scheme, reference);
    }

    /**
     * 从 JSON 兼容 {@code Map} 中读取并解析引用值。
     * <p><b>精确结构：</b>对象<b>恰好</b>一个字段 {@code $secretRef}，其值为
     * {@code scheme:reference} 字符串。任何额外字段、非字符串值、畸形引用均视为非法，抛异常
     * 且异常消息不含原始输入。</p>
     *
     * @throws IllegalArgumentException 结构不合法
     */
    public static SecretRef fromMap(Map<?, ?> map) throws IllegalArgumentException {
        failIf(map == null, "secretRef 对象不能为 null");
        // 精确结构：只允许恰好一个 $secretRef 字段
        if (map.size() != 1 || !map.containsKey(REF_KEY)) {
            throw new IllegalArgumentException("secretRef 对象结构不合法（只允许单个 " + REF_KEY + " 字段）");
        }
        Object raw = map.get(REF_KEY);
        if (!(raw instanceof String)) {
            throw new IllegalArgumentException("secretRef 引用值必须是字符串");
        }
        String s = (String) raw;
        failIf(s.isEmpty(), "secretRef 引用标识为空");
        return parse(s);
    }

    /**
     * 判定给定值是否为合法结构化 secretRef。
     * <p>只有 {@link #fromMap(Map)} 能<b>完整解析成功</b>时才返回 true，与 fromMap 判断完全一致：
     * 缺 scheme、空 reference、超长、非法 scheme、额外字段、非字符串值均返回 false。</p>
     */
    public static boolean isSecretRef(Object value) {
        if (!(value instanceof Map<?, ?> m)) return false;
        try {
            fromMap(m);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // ==================== 访问器 ====================

    /** scheme，如 "env" / "managed"。给后续 resolver 使用。 */
    public String getScheme() {
        return scheme;
    }

    /** 引用标识，如 "JJWXC_COOKIE" 或托管密钥 uuid。给后续 resolver 使用。 */
    public String getReference() {
        return reference;
    }

    /**
     * 转回 Map/JSON 兼容结构 {@code {"$secretRef": "scheme:ref"}}。
     * 含完整引用标识（resolver 需要它），但不包含任何密钥值。
     */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(REF_KEY, scheme + ":" + reference);
        return m;
    }

    /**
     * 默认字符串表示：只暴露 scheme 与脱敏标记，<b>不</b>输出完整 reference。
     * 日志/异常等场景不会因此泄漏引用标识或密钥。
     */
    @Override
    public String toString() {
        return "SecretRef{scheme=" + scheme + ", reference=***}";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SecretRef that)) return false;
        return scheme.equals(that.scheme) && reference.equals(that.reference);
    }

    @Override
    public int hashCode() {
        return Objects.hash(scheme, reference);
    }

    private static void failIf(boolean condition, String message) {
        if (condition) {
            throw new IllegalArgumentException(message);
        }
    }
}