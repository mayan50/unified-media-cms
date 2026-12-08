package com.unifiedmedia.cms.plugin;

import org.junit.jupiter.api.Test;
import org.pf4j.PluginState;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class PluginServiceTest {
    final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
    final PluginReloadCoordinator reload=mock(PluginReloadCoordinator.class);
    final PluginService service=new PluginService(reload,plugins);
    void catalog(PluginState state,BookPluginCatalog.Capability... capabilities) {
        when(plugins.captureBookPluginCatalog()).thenReturn(List.of(new BookPluginCatalog.Entry(
                new PluginDescriptorSnapshot("fixture","2.1.0","Fixture","业务插件","业务能力",state,List.of(),List.of()),
                List.of(capabilities))));
    }
    @Test void directCapabilitiesDoNotPretendToBeNodes() {
        catalog(PluginState.STARTED,new BookPluginCatalog.Capability("identity","基础提取","extraction",true,null),
                new BookPluginCatalog.Capability("source","资料来源","metadata",true,null));
        var dto=service.listPlugins().get(0);
        assertThat(dto.getCapabilities()).extracting(BookPluginCatalog.Capability::category).containsExactly("extraction","metadata");
        assertThat(dto.getCapabilities()).extracting(BookPluginCatalog.Capability::configurationId).containsExactly("identity","source");
        assertThat(dto.isWebSearch()).isFalse();
    }
    @Test void projectsDescriptorStateWithoutReadingAnExecutableRegistry() {
        catalog(PluginState.RESOLVED,new BookPluginCatalog.Capability(null,"转换","conversion",false,null));
        var dto=service.listPlugins().get(0);
        assertThat(dto.isRunning()).isFalse();
        assertThat(dto.getState()).isEqualTo("RESOLVED");
        assertThat(dto.getName()).isEqualTo("业务插件");
        assertThat(dto.getVersion()).isEqualTo("2.1.0");
        assertThat(dto.getProvider()).isEqualTo("Fixture");
        verify(plugins).captureBookPluginCatalog();verifyNoMoreInteractions(plugins);
    }
    @Test void reloadReportsBusinessCapabilities() {
        catalog(PluginState.STARTED,new BookPluginCatalog.Capability(null,"搜索","webSearch",false,null));
        when(reload.reloadAllPlugins()).thenReturn(1);
        var result=service.reload();
        assertThat(result.getPluginCount()).isEqualTo(1);
        assertThat(result.getCapabilityCount()).isEqualTo(1);
        assertThat(service.listPlugins().get(0).isWebSearch()).isTrue();
    }
}
