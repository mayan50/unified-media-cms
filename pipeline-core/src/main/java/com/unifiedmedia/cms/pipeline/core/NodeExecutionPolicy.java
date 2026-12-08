package com.unifiedmedia.cms.pipeline.core;

import java.util.Map;
import java.util.Objects;

/**
 * 节点执行策略（PLUGIN-03A）— 不可变的节点实例级执行契约，随模板/Job 图保存
 * 并进入 Run 快照。引擎层唯一权威模型：不复制进插件 configSchema，不污染业务
 * 配置 Map，插件不自行解析。
 *
 * @param failureMode 失败策略，默认 {@link NodeFailureMode#REQUIRED}
 * @param maxAttempts 包含首次执行在内的总尝试次数，为正整数；不固定业务重试上限。
 *                    缺省时由引擎推导：retrySafe=true → 2，否则 1。
 */
public record NodeExecutionPolicy(NodeFailureMode failureMode, int maxAttempts) {

    /** maxAttempts 合法范围（含首次执行）。 */
    public static final int MIN_MAX_ATTEMPTS = 1;
    public static final int MAX_MAX_ATTEMPTS = Integer.MAX_VALUE;

    /** 默认策略：REQUIRED + maxAttempts=1（显式声明的缺省值，与推导默认一致）。 */
    public static final NodeExecutionPolicy DEFAULT =
            new NodeExecutionPolicy(NodeFailureMode.REQUIRED, 1);

    public NodeExecutionPolicy {
        Objects.requireNonNull(failureMode, "failureMode 不能为 null");
        if (maxAttempts < MIN_MAX_ATTEMPTS || maxAttempts > MAX_MAX_ATTEMPTS) {
            throw new IllegalArgumentException("maxAttempts 必须在 "
                    + MIN_MAX_ATTEMPTS + "–" + MAX_MAX_ATTEMPTS + " 范围内（含首次执行），实际: "
                    + maxAttempts);
        }
    }

    /** retrySafe 节点的默认策略：REQUIRED + maxAttempts=2。 */
    public static NodeExecutionPolicy forRetrySafeNode(boolean retrySafe) {
        return retrySafe ? new NodeExecutionPolicy(NodeFailureMode.REQUIRED, 2) : DEFAULT;
    }

    /**
     * PLUGIN-03A.1 五：effective policy —— 后端解析/校验/运行与前端展示共用同一规则。
     * 缺 maxAttempts 时 retrySafe=true → 2，否则 → 1；显式 1 必须保持 1；
     * 显式 >1 且 retrySafe=false 由调用方 fail fast（不在本方法判定 retrySafe）。
     * 不依赖对象身份比较：通过字段判断"是否缺省"。
     */
    public static NodeExecutionPolicy effective(NodeFailureMode mode, Integer explicitMaxAttempts,
                                                boolean retrySafe) {
        int resolved = explicitMaxAttempts != null
                ? explicitMaxAttempts
                : (retrySafe ? 2 : 1);
        return new NodeExecutionPolicy(mode != null ? mode : NodeFailureMode.REQUIRED, resolved);
    }

    /**
     * 从图节点实例 Map 的顶层 executionPolicy 键解析（缺失/非 Map → {@link #DEFAULT}）。
     * 只读取 failureMode / maxAttempts 两个键；其余键忽略。
     * policy 是引擎层标准字段，绝不进入业务配置 Map。
     *
     * @deprecated GRAPH-01B：Graph V2 节点不再有顶层 executionPolicy 字段；
     *             执行策略改由保留 config 键 {@code executionPolicy} 携带，
     *             运行时经 {@link #fromConfigValue(Object)} 解析。
     */
    @Deprecated
    public static NodeExecutionPolicy fromGraphNode(Map<String, Object> nodeDef) {
        if (nodeDef == null || !(nodeDef.get("executionPolicy") instanceof Map<?, ?> raw)) {
            return DEFAULT;
        }
        NodeFailureMode mode = NodeFailureMode.parse(
                raw.get("failureMode") instanceof String s ? s : null);
        // PLUGIN-03A.1 五：maxAttempts 只接受整数 Number（或精确整数字符串）；
        // 1.5 / NaN / Infinity / 非整数字符串一律 fail closed，禁止 intValue 静默截断。
        Integer max = parseMaxAttempts(raw.get("maxAttempts"));
        // 缺 maxAttempts 时由调用方（Orchestrator/前端契约）按 retrySafe 推导 2/1；
        // 此处返回 mode + 显式 maxAttempts（或 null 语义的 DEFAULT）。
        return max == null ? new NodeExecutionPolicy(mode, DEFAULT.maxAttempts())
                : new NodeExecutionPolicy(mode, max);
    }

    /**
     * PLUGIN-03A.1 五：严格整数解析。接受 Number 且数值为数学整数（含非浮点类型），
     * 或可解析为整数的字符串；其余（浮点小数、NaN、Infinity、非数字字符串）fail closed。
     * 缺失返回 null（由 effective 推导）。
     */
    public static Integer parseMaxAttempts(Object raw) {
        if (raw == null) return null;
        long value = extractExactLong(raw);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            // 不回显不受控原始内容：只报类型/越界事实
            throw new IllegalArgumentException(
                    "maxAttempts 超出正整数存储范围");
        }
        int intValue = (int) value;
        if (intValue < MIN_MAX_ATTEMPTS || intValue > MAX_MAX_ATTEMPTS) {
            throw new IllegalArgumentException(
                    "maxAttempts 必须在 " + MIN_MAX_ATTEMPTS + "–" + MAX_MAX_ATTEMPTS
                            + " 范围内（含首次执行）");
        }
        return intValue;
    }

    /** 提取精确 long 值：浮点必须是数学整数；Long/BigInteger 精确转换，禁止 intValue 回绕。 */
    private static long extractExactLong(Object raw) {
        if (raw instanceof Integer i) return i;
        if (raw instanceof Long l) return l; // 精确，不经 double
        if (raw instanceof java.math.BigInteger bi) {
            try {
                return bi.longValueExact(); // 超出 long 范围 → ArithmeticException（fail closed）
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("maxAttempts 是非法的超大整数（超出 long 范围）");
            }
        }
        if (raw instanceof java.math.BigDecimal bd) {
            try {
                return bd.longValueExact(); // 带小数（如 1.5）→ ArithmeticException
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("maxAttempts 必须是正整数");
            }
        }
        if (raw instanceof Number n) {
            double d = n.doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d) || d != Math.rint(d)) {
                throw new IllegalArgumentException("maxAttempts 必须是正整数");
            }
            return (long) d;
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("maxAttempts 必须是正整数");
            }
        }
        throw new IllegalArgumentException(
                "maxAttempts 必须是正整数，实际类型: " + raw.getClass().getSimpleName());
    }

    public boolean isBestEffort() {
        return failureMode == NodeFailureMode.BEST_EFFORT;
    }

    /**
     * GRAPH-01B：从 Graph V2 节点 config 中的保留键 {@code executionPolicy} 值解析
     * （值必须是对象 {failureMode?, maxAttempts?}；缺失/非 Map → {@link #DEFAULT}）。
     * 该键属于引擎层保留键，绝不属于业务 configSchema（编译器未知 key 检查对其豁免）。
     */
    public static NodeExecutionPolicy fromConfigValue(Object policyValue) {
        if (!(policyValue instanceof Map<?, ?> raw)) {
            return DEFAULT;
        }
        NodeFailureMode mode = NodeFailureMode.parse(
                raw.get("failureMode") instanceof String s ? s : null);
        Integer max = parseMaxAttempts(raw.get("maxAttempts"));
        return max == null ? new NodeExecutionPolicy(mode, DEFAULT.maxAttempts())
                : new NodeExecutionPolicy(mode, max);
    }
}
