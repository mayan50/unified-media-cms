package com.unifiedmedia.cms.pipeline.core;

import lombok.Builder;
import lombok.Data;

import java.util.UUID;

/**
 * 虚拟文件系统数据传输对象 — 流水线中统一使用的文件模型。
 * <p>
 * {@link #remotePath} — 存储介质上的路径（本地=绝对路径，远端=云端路径）
 * {@link #localPath} — 节点处理时使用的本地路径。本地存储 = remotePath，远端 = 适配器拉取的临时副本
 */
@Data
@Builder
public class VfsFile {

    private UUID storageNodeId;
    private String providerType;

    /** 存储介质路径（本地绝对路径，远端云端路径） */
    private String remotePath;
    /** 节点处理用的本地路径。本地=remotePath，远端=适配器拉取的临时副本 */
    private String localPath;
    private String fileName;

    private String mimeType;
    private MediaFormat format;

    private Long size;
    private boolean isDirectory;
    private Long creationTime;
    private Long lastModifiedTime;

    /** 内容指纹（MD5），由引擎在文件下载后计算并挂载 */
    private String contentHash;
}
