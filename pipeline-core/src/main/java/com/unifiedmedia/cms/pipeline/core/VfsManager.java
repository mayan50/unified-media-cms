package com.unifiedmedia.cms.pipeline.core;

import java.io.File;
import java.io.InputStream;

/**
 * VFS 管理器门面 — Node 读取已有 VFS 文件的唯一入口。
 * <p>
 * Node 通过 {@code @Autowired} 注入使用，不通过 TaskContext。
 * VfsUriResolver 降级为内部组件，Node 不直接接触。
 * <p>
 * <b>场景边界：</b>
 * <ul>
 *   <li>Node 场景：调用本接口读取流或下载到沙盒</li>
 *   <li>Executor 场景（零拷贝）：由 VfsTransferStrategy 内部黑盒处理，不经过本接口</li>
 * </ul>
 */
public interface VfsManager {

    /**
     * 以流的方式读取 VFS 文件。
     * <p>
     * 适用于 Node 需要读取文件内容进行处理的场景（如提取文本、转格式）。
     * 调用方必须负责关闭 InputStream。
     *
     * @param sourceUri VFS URI（如 local://nodeId/COVER/cover.jpg）或 HTTP URL
     * @return 文件输入流
     */
    InputStream getAsStream(String sourceUri);

    /**
     * 将 VFS 文件下载到沙盒目录，返回物理 File 对象。
     * <p>
     * 适用于第三方库（如 FFmpeg）非要物理路径的场景。
     * 本地文件直接返回原路径（零拷贝），远端文件下载到沙盒。
     *
     * @param sourceUri VFS URI 或 HTTP URL
     * @param ctx       任务上下文（用于确定沙盒路径）
     * @return 沙盒中的物理文件
     */
    File downloadToSandbox(String sourceUri, TaskContext ctx);
}
