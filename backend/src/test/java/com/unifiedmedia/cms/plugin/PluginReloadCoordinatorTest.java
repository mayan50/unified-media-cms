package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.repository.PipelineRunRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class PluginReloadCoordinatorTest {

    @Test void reportsWaitingDecisionWithoutClaimingAWorkerIsRunning() {
        var manager=mock(Pf4jPluginManager.class);
        var runs=mock(PipelineRunRepository.class);
        when(runs.findIdsByStatusIn(anyList())).thenReturn(List.of(UUID.randomUUID()),List.of());
        assertThatThrownBy(()->new PluginReloadCoordinator(manager,runs, new com.unifiedmedia.cms.plugin.PluginRuntimeGate()).reloadAllPlugins())
            .isInstanceOfSatisfying(PluginOperationException.class,e->{
                assertThat(e.getStatus().value()).isEqualTo(409);
                assertThat(e.getMessage()).contains("历史任务等待人工确认").doesNotContain("正在执行");
            });
        verify(manager,never()).reloadAllPlugins();
    }

    @Test
    void blocksReloadWhileProtectedRunExists() {
        Pf4jPluginManager manager = mock(Pf4jPluginManager.class);
        PipelineRunRepository runs = mock(PipelineRunRepository.class);
        when(runs.findIdsByStatusIn(anyList())).thenReturn(List.of(UUID.randomUUID()));

        PluginReloadCoordinator coordinator = new PluginReloadCoordinator(manager, runs, new com.unifiedmedia.cms.plugin.PluginRuntimeGate());

        assertThatThrownBy(coordinator::reloadAllPlugins)
                .isInstanceOfSatisfying(PluginOperationException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("PLUGIN_RELOAD_ACTIVE_RUN");
                    assertThat(e.getStatus().value()).isEqualTo(409);
                });
        verify(manager, never()).reloadAllPlugins();
    }

    @Test
    void delegatesWhenNoProtectedRunExists() {
        Pf4jPluginManager manager = mock(Pf4jPluginManager.class);
        PipelineRunRepository runs = mock(PipelineRunRepository.class);
        when(runs.findIdsByStatusIn(anyList())).thenReturn(List.of());
        when(manager.reloadAllPlugins()).thenReturn(10);

        PluginReloadCoordinator coordinator = new PluginReloadCoordinator(manager, runs, new com.unifiedmedia.cms.plugin.PluginRuntimeGate());

        assertThat(coordinator.reloadAllPlugins()).isEqualTo(10);
        verify(manager).reloadAllPlugins();
    }
}
