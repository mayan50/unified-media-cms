package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolutionException;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolver;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** 将后端密钥解析实现适配到不依赖 Spring/JPA 的 pipeline-core SPI。 */
@Component
public class PipelineSecretResolverAdapter implements PipelineSecretResolver {

    private final SecretConfigValueResolver resolver;

    public PipelineSecretResolverAdapter(SecretConfigValueResolver resolver) {
        this.resolver = resolver;
    }

    @Override
    public Optional<PipelineResolvedSecret> resolveSensitiveValue(Object configuredValue) {
        final Optional<ResolvedSecret> resolved;
        try {
            resolved = resolver.resolveSensitiveValue(configuredValue);
        } catch (SecretResolutionException e) {
            // 不保留 cause：底层链可能包含数据库或第三方驱动信息，插件边界只暴露固定消息。
            throw new PipelineSecretResolutionException("流水线敏感配置解析失败");
        }
        return resolved.map(ResolvedSecretBridge::new);
    }

    /** 生命周期完全委托给后端 ResolvedSecret；不复制、不缓存、不转 String。 */
    private static final class ResolvedSecretBridge implements PipelineResolvedSecret {
        private final ResolvedSecret delegate;

        private ResolvedSecretBridge(ResolvedSecret delegate) {
            this.delegate = delegate;
        }

        @Override
        public byte[] copyBytes() {
            return delegate.copyBytes();
        }

        @Override
        public boolean isClosed() {
            return delegate.isClosed();
        }

        @Override
        public void close() {
            delegate.close();
        }

        @Override
        public String toString() {
            return "PipelineResolvedSecret{closed=" + delegate.isClosed() + "}";
        }
    }
}
