package com.unifiedmedia.cms.pipeline.core;

import java.io.InputStream;

/**
 * 读取受管资源的流入口；关闭流时释放下载副本，不删除原始资源。
 */
public interface VfsManager {

    /**
     * 以流的方式读取 VFS 文件。
     * <p>
     * 适用于转换等固定业务阶段读取已确定的资源。
     * 调用方必须负责关闭 InputStream。
     *
     * @param sourceUri VFS URI（如 local://nodeId/COVER/cover.jpg）或 HTTP URL
     * @return 文件输入流
     */
    InputStream getAsStream(String sourceUri);

}
