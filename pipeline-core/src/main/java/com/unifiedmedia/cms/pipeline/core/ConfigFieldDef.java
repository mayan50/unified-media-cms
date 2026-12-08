package com.unifiedmedia.cms.pipeline.core;

import lombok.Builder;

import java.util.List;

/**
 * 节点配置字段定义 — 由节点自描述，前端据此动态渲染表单。
 *
 * <h2>字段类型（type）</h2>
 * <ul>
 *   <li>{@code text} / {@code number} / {@code textarea} / {@code storage_path} /
 *       {@code select} / {@code toggle} — 普通配置字段，{@code sensitive=false}。</li>
 *   <li>{@code secret}（SEC-01A）— 敏感密钥字段，{@code sensitive=true}，
 *       {@code defaultValue} 必须为 {@code null}（禁止在默认值中放密钥）。</li>
 * </ul>
 *
 * <h2>不变量（canonical constructor 强制，fail-closed）</h2>
 * <ul>
 *   <li>{@code type="secret"} ⟺ {@code sensitive=true}；</li>
 *   <li>敏感字段 {@code defaultValue} 必须严格为 {@code null}（空字符串也不允许）；</li>
 *   <li>secret 字段的 {@code key}、{@code label} 非空白。</li>
 * </ul>
 * canonical constructor、旧六参构造器、Lombok builder 三条路径都无法绕过上述校验。
 *
 * <h2>敏感字段语义（SEC-01A）</h2>
 * <p>{@code sensitive=true} 表示该字段的值属于密钥，系统据此：
 * <ul>
 *   <li>Node Registry 对外返回该字段 {@code sensitive=true}（且不返回任意非空 defaultValue）；</li>
 *   <li>服务端 Run 快照脱敏（SensitiveConfigSanitizer）在 schema-aware 阶段将该节点
 *       {@code config} 中对应字段替换为占位符；</li>
 *   <li>前端表单对 {@code type=secret} 使用密码输入框，默认不显示明文。</li>
 * </ul>。
 *
 * <h2>secretRef 持久化值</h2>
 * <p>{@code secret} 字段的持久化值可以是原始字符串（本阶段为兼容；DB 仍有明文），也可以是
 * 结构化 {@code {"$secretRef": "env:..."}}。引用本身不是密钥值，见 {@link SecretRef}。</p>
 *
 * <p><b>SEC-01A 范围声明：</b>本类只扩展 schema 契约 {@code sensitive} + {@code secret} 工厂，
 * 并强制上述不变量。不实现加密存储、不迁移已有明文。数据库中的明文将在 SEC-01B/C 处理。</p>
 */
@Builder
public record ConfigFieldDef(
        String key,
        String label,
        String type,           // text | number | textarea | storage_path | select | toggle | secret
        String defaultValue,
        String selectableType,  // file | directory | both (仅 storage_path 类型使用)
        List<String> options,   // select 类型的可选项列表
        boolean sensitive        // SEC-01A：true 表示密钥字段
) {
    /** Complete cached model catalog; value is a stable service/model reference, never a key. */
    public static ConfigFieldDef aiModel(String key,String label){return new ConfigFieldDef(key,label,"ai_model","",null,null,false);}
    public static ConfigFieldDef url(String key,String label,String defaultValue){return new ConfigFieldDef(key,label,"url",defaultValue,null,null,false);}
    public static ConfigFieldDef multiSelect(String key,String label,String defaults,List<String> options){return new ConfigFieldDef(key,label,"multi_select",defaults,null,options,false);}
    /** PLUGIN-03C：来源优先级配置键（节点实例级；record体内静态常量）。 */
    public static final String SOURCE_PRIORITY_KEY = "sourcePriority";

    /**
     * Canonical constructor — fail-closed 强制不变量（record 所有构造路径皆经过此处）。
     * <ul>
     *   <li>{@code "secret"} ⟺ {@code sensitive}：type=secret 必须 sensitive=true；
     *       sensitive=true 必须 type=secret；</li>
     *   <li>敏感字段 defaultValue 必须严格为 null（空串也不允许）；</li>
     *   <li>secret 的 key/label 非空白。</li>
     * </ul>
     * 校验失败抛出 {@link IllegalArgumentException}，消息不包含任何密钥值。
     */
    public ConfigFieldDef {
        options = options == null ? null : List.copyOf(options);
        boolean isSecret = "secret".equals(type);
        if (isSecret && !sensitive) {
            throw new IllegalArgumentException("secret 字段必须 sensitive=true（type=secret 前置条件）");
        }
        if (sensitive && !isSecret) {
            throw new IllegalArgumentException("sensitive=true 只允许用于 type=secret 字段");
        }
        if (sensitive) {
            if (defaultValue != null) {
                throw new IllegalArgumentException("secret 字段禁止设置非 null 默认值");
            }
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("secret 字段 key 必须非空白");
            }
            if (label == null || label.isBlank()) {
                throw new IllegalArgumentException("secret 字段 label 必须非空白");
            }
        }
    }

    // 保留旧六组件栽构造入口（源码/二进制兼容）。仅能构造普通（sensitive=false）字段；
    // 若试图以旧签名构造 type=secret（不可能携带 sensitive=true），直接失败，
    // 避免产生 sensitive=false 的伪 secret。
    public ConfigFieldDef(String key, String label, String type, String defaultValue,
                          String selectableType, List<String> options) {
        this(key, label, type, defaultValue, selectableType, options, false);
    }

    public static ConfigFieldDef text(String key, String label, String defaultValue) {
        return new ConfigFieldDef(key, label, "text", defaultValue, null, null, false);
    }

    public static ConfigFieldDef number(String key, String label, String defaultValue) {
        return new ConfigFieldDef(key, label, "number", String.valueOf(defaultValue), null, null, false);
    }

    public static ConfigFieldDef textarea(String key, String label, String defaultValue) {
        return new ConfigFieldDef(key, label, "textarea", defaultValue, null, null, false);
    }

    public static ConfigFieldDef storagePath(String key, String label, String defaultValue, String selectableType) {
        return new ConfigFieldDef(key, label, "storage_path", defaultValue, selectableType, null, false);
    }

    public static ConfigFieldDef select(String key, String label, String defaultValue, List<String> options) {
        return new ConfigFieldDef(key, label, "select", defaultValue, null, options, false);
    }

    /** PLUGIN-03C 二.1：来源优先级通用配置（-1000..1000，默认 0；越大越优先）。 */
    public static ConfigFieldDef sourcePriority() {
        return number(SOURCE_PRIORITY_KEY, "来源优先级", "0");
    }

    public static ConfigFieldDef toggle(String key, String label, boolean defaultValue) {
        return new ConfigFieldDef(key, label, "toggle", String.valueOf(defaultValue), null, null, false);
    }

    /**
     * SEC-01A：密钥字段工厂。
     * <ul>
     *   <li>{@code type = "secret"}、{@code sensitive = true}、{@code defaultValue = null}；</li>
     *   <li>{@code key}、{@code label} 非空白（由 canonical constructor 强制）；</li>
     *   <li>不允许为 secret 字段设置默认密钥。</li>
     * </ul>
     */
    public static ConfigFieldDef secret(String key, String label) {
        return new ConfigFieldDef(key, label, "secret", null, null, null, true);
    }
}
