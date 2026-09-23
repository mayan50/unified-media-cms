package com.unifiedmedia.cms.pipeline.core;

import lombok.Getter;

/**
 * 刮削状态 — 标识刮削节点的数据产出结果。
 * <p>
 * 与 PipelineTaskStatus（执行状态）并行存储，描述数据层面的语义：
 * <ul>
 *   <li>PENDING — 尚未开始刮削</li>
 *   <li>RUNNING — 刮削进行中</li>
 *   <li>NO_DATA — 无匹配结果</li>
 *   <li>SINGLE_RESULT — 唯一结果，自动应用</li>
 *   <li>MULTI_RESULT — 多个候选，需人工裁决</li>
 *   <li>ARBITRATION_RESOLVED — 人工裁决完成</li>
 *   <li>FAILED — 刮削异常中断</li>
 * </ul>
 */
@Getter
public enum ScrapeStatus {
    /** 尚未开始刮削 */
    PENDING("待刮削", false, false),
    /** 刮削进行中 */
    RUNNING("刮削中", false, false),
    /** 无匹配结果 */
    NO_DATA("无数据", true, false),
    /** 唯一结果，自动应用 */
    SINGLE_RESULT("已匹配", true, false),
    /** 多个候选，需人工裁决 */
    MULTI_RESULT("多个候选", true, false),
    /** 人工裁决完成 */
    ARBITRATION_RESOLVED("已裁决", true, false),
    /** 刮削异常中断 */
    FAILED("刮削失败", true, true);

    private final String label;
    /** 是否为终态 */
    private final boolean isTerminal;
    /** 是否为错误状态 */
    private final boolean isError;

    ScrapeStatus(String label, boolean isTerminal, boolean isError) {
        this.label = label;
        this.isTerminal = isTerminal;
        this.isError = isError;
    }
}
