package com.unifiedmedia.cms.pipeline.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 通用、与媒体类型无关的任务结果发现项（Outcome Finding）。
 *
 * <p>用于统一区分：
 * <ul>
 *   <li>{@link Level#WARN}：影响作品本身质量、完整性或需要用户后续确认的问题（会令任务终态进入 {@code WARN}）；</li>
 *   <li>{@link Level#INFO}：渠道接口风控/超时、可选辅助回退、统计类说明（仅留痕参考，不污染任务终态）。</li>
 * </ul>
 * 图书、有声书及后续新增媒体类型均通过此契约写入 {@code organizationOutcome.findings}，
 * 前端无需针对每种媒体硬编码告警判断逻辑。
 */
public record OutcomeFinding(
        Level level,
        Category category,
        String code,
        String stage,
        String summary
) {
    public enum Level {
        /** 作品本身存在缺失、未匹配外部资料、内容完整性或归档待处理问题。 */
        WARN,
        /** 外部接口风控/超时、可选辅助回退或统计类提示，不影响作品终态。 */
        INFO
    }

    public enum Category {
        /** 元数据未命中、核心字段缺失或身份冲突。 */
        METADATA,
        /** 正文/音视频内容完整性（编码损坏、OCR 低置信度等）。 */
        CONTENT,
        /** 封面/艺术图生成或处理问题。 */
        COVER,
        /** 归档、库同步、旧原件保留或资源补救。 */
        ARCHIVE,
        /** 外部来源接口风控、超时或临时异常（渠道问题，非作品本身问题）。 */
        SOURCE
    }

    public OutcomeFinding {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(category, "category");
        if (code == null || code.isBlank()) throw new IllegalArgumentException("code 不能为空");
        if (stage == null || stage.isBlank()) throw new IllegalArgumentException("stage 不能为空");
        if (summary == null || summary.isBlank()) throw new IllegalArgumentException("summary 不能为空");
    }

    public static OutcomeFinding warn(Category category, String code, String stage, String summary) {
        return new OutcomeFinding(Level.WARN, category, code, stage, summary);
    }

    public static OutcomeFinding info(Category category, String code, String stage, String summary) {
        return new OutcomeFinding(Level.INFO, category, code, stage, summary);
    }

    public static boolean hasWarning(List<OutcomeFinding> findings) {
        return findings != null && findings.stream().anyMatch(f -> f.level() == Level.WARN);
    }

    public static String firstWarningSummary(List<OutcomeFinding> findings) {
        if (findings == null) return null;
        return findings.stream()
                .filter(f -> f.level() == Level.WARN)
                .map(OutcomeFinding::summary)
                .findFirst()
                .orElse(null);
    }

    public Map<String, Object> toMap() {
        var map = new LinkedHashMap<String, Object>();
        map.put("level", level.name());
        map.put("category", category.name());
        map.put("code", code);
        map.put("stage", stage);
        map.put("summary", summary);
        return map;
    }
}
