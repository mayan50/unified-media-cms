package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 热重载业务边界：保护仍依赖已编译插件版本的 Run，再委托 PF4J 做预验证/切换。
 */
@Service
@RequiredArgsConstructor
public class PluginReloadCoordinator {

    private final Pf4jPluginManager pluginManager;
    private final PipelineRunRepository runRepository;
    private final PluginRuntimeGate runtime;

    public int reloadAllPlugins() {
        return runtime.reload(this::reloadUnderGate);
    }
    private int reloadUnderGate() {
        List<String> protectedStatuses = new ArrayList<>(PipelineRunStatus.activeStatusNames());
        protectedStatuses.add(PipelineRunStatus.PENDING_ARBITRATION.name());
        if (!runRepository.findIdsByStatusIn(protectedStatuses).isEmpty()) {
            // Keep the original combined guard authoritative. The second read only
            // improves the explanation; it must never turn a blocked reload into an allowed one.
            boolean executing=!runRepository.findIdsByStatusIn(PipelineRunStatus.activeStatusNames()).isEmpty();
            throw new PluginOperationException(
                    "PLUGIN_RELOAD_ACTIVE_RUN",
                    HttpStatus.CONFLICT,
                    executing?"有正在执行或取消的处理任务，完成后才能重新加载插件"
                        :"有历史任务等待人工确认或正在结束；请在处理记录中查看后再重新加载插件");
        }
        return pluginManager.reloadAllPlugins();
    }
}
