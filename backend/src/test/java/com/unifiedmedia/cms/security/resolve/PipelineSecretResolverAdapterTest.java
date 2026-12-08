package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PipelineSecretResolverAdapterTest {

    private SecretConfigValueResolver resolver;
    private PipelineSecretResolverAdapter adapter;

    @BeforeEach
    void setUp() {
        resolver = mock(SecretConfigValueResolver.class);
        adapter = new PipelineSecretResolverAdapter(resolver);
    }

    @Test
    @DisplayName("未配置值保持 empty")
    void absentValueStaysEmpty() {
        when(resolver.resolveSensitiveValue(null)).thenReturn(Optional.empty());
        assertThat(adapter.resolveSensitiveValue(null)).isEmpty();
    }

    @Test
    @DisplayName("适配器委托生命周期、防御性复制且不在 toString 暴露内容")
    void delegatesLifecycleSafely() {
        String marker = "fixture-adapter-secret-not-real";
        ResolvedSecret backendSecret = ResolvedSecret.of(
                marker.getBytes(StandardCharsets.UTF_8), ResolvedSecret.Source.MANAGED);
        Object configured = java.util.Map.of("$secretRef", "managed:00000000-0000-0000-0000-000000000001");
        when(resolver.resolveSensitiveValue(configured)).thenReturn(Optional.of(backendSecret));

        PipelineResolvedSecret value = adapter.resolveSensitiveValue(configured).orElseThrow();
        byte[] first = value.copyBytes();
        byte[] second = value.copyBytes();
        first[0] ^= 0x01;
        assertThat(first).isNotEqualTo(second);
        assertThat(value.toString()).doesNotContain(marker).doesNotContain("00000000");
        Arrays.fill(first, (byte) 0);
        Arrays.fill(second, (byte) 0);

        value.close();
        value.close();
        assertThat(value.isClosed()).isTrue();
        assertThat(backendSecret.isClosed()).isTrue();
        assertThatThrownBy(value::copyBytes).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("后端解析失败在插件边界转换为无 cause 的固定异常")
    void resolutionFailureDoesNotLeakCauseChain() {
        String marker = "private-env-name-or-reference";
        Object configured = java.util.Map.of("$secretRef", "env:" + marker);
        when(resolver.resolveSensitiveValue(configured))
                .thenThrow(new SecretResolutionException("backend detail: " + marker));

        assertThatThrownBy(() -> adapter.resolveSensitiveValue(configured))
                .isInstanceOf(PipelineSecretResolutionException.class)
                .hasMessage("流水线敏感配置解析失败")
                .hasNoCause()
                .hasMessageNotContaining(marker);
    }
}
