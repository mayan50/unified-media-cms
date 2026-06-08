package com.unifiedmedia.cms.pipeline.core;

/**
 * 源文件处理方式 — 创建作业时由用户选择。
 * <p>
 * 决定流水线对原始源文件（如 TXT）的归档策略：
 * <ul>
 *   <li>{@link #NONE} — 不操作，源文件保留在原目录，数据库记录指向原始路径</li>
 *   <li>{@link #COPY} — 复制到目标存储路径，原目录文件保留</li>
 *   <li>{@link #MOVE} — 移动到目标存储路径，原目录文件消失</li>
 *   <li>{@link #HARDLINK} — 在目标路径创建硬链接，原目录文件保留</li>
 *   <li>{@link #SYMLINK} — 在目标路径创建软链接，原目录文件保留</li>
 * </ul>
 */
public enum SourceFileAction {
    /** 不操作 — 源文件保留在原目录 */
    NONE,
    /** 复制 — 保留源文件，目标路径多一份副本 */
    COPY,
    /** 移动 — 源文件移到目标路径，原目录文件消失 */
    MOVE,
    /** 硬链接 — 零额外空间，但仅限同文件系统 */
    HARDLINK,
    /** 软链接 — 零额外空间，跨文件系统可用 */
    SYMLINK
}
