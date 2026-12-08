package com.unifiedmedia.cms.pipeline.core;

/**
 * 端口汇聚违规（PLUGIN-01C 4.1）— 同一目标端口的多入边违反基数约束时抛出。
 * <p>
 * 典型场景：单值端口（ONE/OPTIONAL_ONE）收到第二条入边 —— 旧实现的
 * {@code Map.put()} 后写覆盖语义已被禁止；调用方必须修复图结构或将目标端口
 * 声明为多值基数。错误消息只包含节点/端口标识，不含数据内容。
 */
public class PortConvergenceException extends RuntimeException {

    public PortConvergenceException(String message) {
        super(message);
    }
}
