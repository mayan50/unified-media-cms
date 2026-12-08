package com.unifiedmedia.cms.pipeline.spi;

/**
 * 插件可消费的临时密钥值，不暴露后端加密存储实现。
 * <p>
 * 调用方必须使用 try-with-resources；{@link #copyBytes()} 返回的副本也必须在使用后清零。
 * Java 内存清理只能是 best effort，不代表能够清除 JVM 或外部系统中的全部历史副本。
 */
public interface PipelineResolvedSecret extends AutoCloseable {

    /** 返回明文的独立字节副本；调用方负责清零。 */
    byte[] copyBytes();

    /** 是否已关闭；不包含任何内容信息。 */
    boolean isClosed();

    /** 关闭并尽力清理内部临时值；实现必须幂等且不得抛出受检异常。 */
    @Override
    void close();
}
