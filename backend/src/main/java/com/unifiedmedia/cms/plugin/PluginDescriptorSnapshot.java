package com.unifiedmedia.cms.plugin;

import org.pf4j.PluginState;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 插件描述不可变快照（PLUGIN-01A）— 插件元数据的唯一强类型契约。
 * <p>
 * 由 {@link Pf4jPluginManager} 在插件加载/启动后构建。
 * 构造时完成全部校验，构造后不可变。
 * <p>
 * 校验规则：
 * <ul>
 *   <li>pluginId：小写字母开头，仅小写字母/数字/连字符，长度 2–64；</li>
 *   <li>version：非空白、不含控制字符；</li>
 *   <li>name/provider：非空白、不含控制字符；</li>
 *   <li>description：非 null、不含控制字符（允许空白内容）；</li>
 *   <li>nodeTypeIds/searchProviderIds：防御性复制后不可变，元素经同样校验，不得含 null。</li>
 * </ul>
 * 错误消息只指出字段与来源插件 ID，不回显未经信任的原始值。
 */
public final class PluginDescriptorSnapshot {

    /** 插件 ID 规则：小写字母开头，仅小写字母/数字/连字符，总长 2–64。 */
    private static final Pattern PLUGIN_ID_PATTERN = Pattern.compile("[a-z][a-z0-9-]{1,63}");
    /** 控制字符（含换行、回车、TAB、NUL、DEL）。 */
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1f\\x7f]");

    public static final int MIN_ID_LENGTH = 2;
    public static final int MAX_ID_LENGTH = 64;

    private final String pluginId;
    private final String version;
    private final String provider;
    private final String name;
    private final String description;
    private final PluginState state;
    private final List<String> nodeTypeIds;
    private final List<String> searchProviderIds;

    public PluginDescriptorSnapshot(String pluginId, String version, String provider,
                                    String name, String description, PluginState state,
                                    List<String> nodeTypeIds, List<String> searchProviderIds) {
        this.pluginId = validateId(pluginId, "pluginId");
        Objects.requireNonNull(state, "state 不能为 null");
        this.version = validateFreeText(version, "version", this.pluginId);
        this.provider = validateNonBlank(provider, "provider", this.pluginId);
        this.name = validateNonBlank(name, "name", this.pluginId);
        this.description = validateNoControl(description, "description", this.pluginId);
        this.state = state;
        this.nodeTypeIds = List.copyOf(requireNoNull(nodeTypeIds, "nodeTypeIds", this.pluginId));
        this.searchProviderIds = List.copyOf(requireNoNull(searchProviderIds, "searchProviderIds", this.pluginId));
    }

    public String getPluginId() { return pluginId; }
    public String getVersion() { return version; }
    public String getProvider() { return provider; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public PluginState getState() { return state; }
    /** 不可变：调用方无法修改内部集合。 */
    public List<String> getNodeTypeIds() { return nodeTypeIds; }
    /** 不可变：调用方无法修改内部集合。 */
    public List<String> getSearchProviderIds() { return searchProviderIds; }

    // ==================== 校验 ====================

    private static String validateId(String id, String field) {
        if (id == null || !PLUGIN_ID_PATTERN.matcher(id).matches()
                || id.length() < MIN_ID_LENGTH || id.length() > MAX_ID_LENGTH) {
            throw new IllegalArgumentException(field + " 非法：必须以小写字母开头，仅含小写字母/数字/连字符，长度 "
                    + MIN_ID_LENGTH + "-" + MAX_ID_LENGTH);
        }
        return id;
    }

    private static String validateNonBlank(String value, String field, String pluginId) {
        if (value == null || value.isBlank() || CONTROL_CHARS.matcher(value).find()) {
            throw new IllegalArgumentException("插件 " + pluginId + " 的 " + field + " 不能为空白或含控制字符");
        }
        return value;
    }

    private static String validateNoControl(String value, String field, String pluginId) {
        if (value == null || CONTROL_CHARS.matcher(value).find()) {
            throw new IllegalArgumentException("插件 " + pluginId + " 的 " + field + " 不能为 null 或含控制字符");
        }
        return value;
    }

    private static String validateFreeText(String value, String field, String pluginId) {
        if (value == null || value.isBlank() || CONTROL_CHARS.matcher(value).find()) {
            throw new IllegalArgumentException("插件 " + pluginId + " 的 " + field + " 不能为空白或含控制字符");
        }
        return value;
    }

    private static List<String> requireNoNull(List<String> values, String field, String pluginId) {
        if (values == null) return List.of();
        for (String v : values) {
            if (v == null || v.isBlank() || CONTROL_CHARS.matcher(v).find()) {
                throw new IllegalArgumentException("插件 " + pluginId + " 的 " + field + " 含空/空白/控制字符条目");
            }
        }
        return values;
    }

    @Override
    public String toString() {
        // 安全：只输出非敏感元数据，不含任何配置值
        return "PluginDescriptorSnapshot{pluginId=" + pluginId + ", version=" + version
                + ", provider=" + provider + ", name=" + name + ", state=" + state
                + ", nodeTypeIds=" + nodeTypeIds.size() + ", searchProviderIds=" + searchProviderIds.size() + "}";
    }
}
