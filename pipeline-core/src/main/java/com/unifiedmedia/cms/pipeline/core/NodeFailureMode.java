package com.unifiedmedia.cms.pipeline.core;

/**
 * 节点失败策略（PLUGIN-03A）— DAG 节点实例级配置，随模板/Job 图保存并进入 Run 快照。
 *
 * <ul>
 *   <li>{@link #REQUIRED} — 默认。节点最终失败后当前文件对应 Task 失败；
 *       绝不中止同一 Run 后续文件的任务调度。</li>
 *   <li>{@link #BEST_EFFORT} — 节点最终失败可把当前 Task 降为 WARN 并继续，
 *       但只能用于不会破坏下游必需输入的图：每条出边必须连接到可缺省输入端口
 *       （OPTIONAL_ONE / MANY），否则图校验在执行前失败（fail closed）。
 *       失败后不分发任何该节点输出，不得伪造输出或把缺失的必需输入当成功。</li>
 * </ul>
 */
public enum NodeFailureMode {
    REQUIRED("必需"),
    BEST_EFFORT("尽力而为");

    private final String label;

    NodeFailureMode(String label) {
        this.label = label;
    }

    /** 中文展示名。 */
    public String getLabel() {
        return label;
    }

    /** 图 JSON 字符串 → 枚举（null/空白 = 默认 REQUIRED；未知值抛出，不静默降级）。 */
    public static NodeFailureMode parse(String value) {
        if (value == null || value.isBlank()) return REQUIRED;
        return switch (value.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "REQUIRED" -> REQUIRED;
            case "BEST_EFFORT" -> BEST_EFFORT;
            default -> throw new IllegalArgumentException(
                    "未知 failureMode: \"" + value + "\"（合法值: REQUIRED / BEST_EFFORT）");
        };
    }
}
