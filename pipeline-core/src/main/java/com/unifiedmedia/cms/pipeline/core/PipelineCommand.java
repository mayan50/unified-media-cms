package com.unifiedmedia.cms.pipeline.core;

/**
 * 流水线指令接口 — 扩展性基石。
 * <p>
 * Node 产出指令，Executor 消费指令。未来第三方插件可实现此接口
 * 新增 PushToEmbyCommand、SendEmailCommand 等，无需改动核心代码。
 */
public interface PipelineCommand {

    /**
     * 指令类型标识，用于序列化/反序列化与日志追踪。
     */
    String getCommandType();
}
