package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;

/**
 * 前置物理搬运策略 — 将来源文件安全移动至 VFS 目标节点。
 * <p>
 * 实现类由 Spring 自动收集，VfsSaveExecutor 通过 {@link #supports(String)} 路由。
 * <p>
 * <b>职责边界：</b>路由引擎算目标，策略只管搬运。
 */
public interface VfsTransferStrategy {

    /**
     * 判断本策略是否支持处理给定的 source。
     * <p>
     * 根据字符串前缀判断：
     * <ul>
     *   <li>{@code local://} → VFS URI</li>
     *   <li>{@code http://} / {@code https://} → 网络地址</li>
     *   <li>{@code /} 开头 → 沙盒绝对路径</li>
     * </ul>
     *
     * @param source VfsSaveCommand 的 source 字段
     * @return true 表示本策略可以处理
     */
    boolean supports(String source);

    /**
     * 执行物理搬运，将来源文件落盘到目标节点的指定相对路径。
     *
     * @param cmd          落盘指令
     * @param targetNode   路由引擎算出的目标存储节点
     * @param relativePath 路由引擎渲染出的相对路径
     * @return 物理落盘后的文件信息（包含真实 fileSize、mimeType 等）
     */
    VfsFile transfer(VfsSaveCommand cmd, StorageConnection targetNode, String relativePath);
}
