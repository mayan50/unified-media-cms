package com.unifiedmedia.cms.pipeline.core;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 类型化人工锁定组（PLUGIN-01C.1）— 数据库已决议裁决进入 Assembler 的唯一契约。
 * <p>
 * 取代裸 {@code Map<String,String>} 强转：
 * <ul>
 *   <li>{@code dismissed=true} 是明确决议（"不采用"），不是空字符串伪装；</li>
 *   <li>MANY 槽位携带完整候选 ID 列表（不只首个）；</li>
 *   <li>ONE 槽位列表必须恰好一个；</li>
 *   <li>候选消失由决策引擎处理：锁定候选不在合法集合中 → 锁定失效走正常判定
 *       （绝不自动换另一个候选冒充 —— 单值槽位回落阈值/margin，多值按缺项报告）。</li>
 * </ul>
 */
public final class ManualLocks {

    private ManualLocks() {
    }

    /** pipelineData 传递用的 dismiss 标记（仅作引擎单值契约桥接；类型化入口用 ManualLock）。 */
    public static final String DISMISS_MARKER = "__DISMISS__";

    /** 类型化锁定（slotKey → 锁定内容）。 */
    public sealed interface Lock permits CandidateLock, DismissLock {
        String slotKey();
    }

    /** 选择锁定：候选 ID 列表（ONE 恰好 1 个；MANY 可多个）。 */
    public record CandidateLock(String slotKey, List<String> candidateIds) implements Lock {
        public CandidateLock {
            Objects.requireNonNull(slotKey, "slotKey 不能为 null");
            candidateIds = candidateIds == null ? List.of() : List.copyOf(candidateIds);
            if (candidateIds.isEmpty()) {
                throw new IllegalArgumentException("选择锁定必须含至少一个候选 ID");
            }
        }
    }

    /** 明确"不采用"决议（仅可选槽位合法）。 */
    public record DismissLock(String slotKey) implements Lock {
        public DismissLock {
            Objects.requireNonNull(slotKey, "slotKey 不能为 null");
        }
    }

    /**
     * 从数据库类型化锁定构建引擎 AssemblyInput 使用的 Map 契约。
     * DismissLock → {@link #DISMISS_MARKER}；CandidateLock.ONE → 唯一 ID；
     * CandidateLock.MANY → 全列表（引擎多值锁定按序优先）。
     */
    public static Map<String, String> toEngineContract(Map<String, Lock> locks) {
        Objects.requireNonNull(locks, "locks 不能为 null");
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Lock> e : locks.entrySet()) {
            if (e.getValue() instanceof DismissLock d) {
                out.put(e.getKey(), DISMISS_MARKER);
            } else if (e.getValue() instanceof CandidateLock c) {
                out.put(e.getKey(), String.join(",", c.candidateIds()));
            }
        }
        return Map.copyOf(out);
    }
}
