package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import com.unifiedmedia.cms.security.FileSecretMasterKeyProvider;
import com.unifiedmedia.cms.security.MasterKeyConfigurationException;
import com.unifiedmedia.cms.security.resolve.DefaultSecretReferenceResolver;
import com.unifiedmedia.cms.security.resolve.EnvironmentSecretLookup;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.resolve.SecretReferenceResolver;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 安全加密配置接线（SEC-01B.1A）— 把 {@code cms.security.secrets.master-key}
 * （环境变量 {@code CMS_SECRET_MASTER_KEY}）接入 {@link SecretMasterKeyProvider}
 * 与 {@link SecretCipher}。
 * <p>
 * 语义：
 * <ul>
 *   <li>空配置：两个 Bean 正常创建，{@code isAvailable()==false}；
 *       真正调用加密/解密时才安全失败（应用可启动，加密能力 disabled）；</li>
 *   <li>默认从持久文件读取；空凭据库由启动初始化器生成一次。</li>
 *   <li>密钥缺失或配置非法仅暂停凭据能力，不终止应用，不自动换钥。</li>
 *   <li>不把原始 Base64 保存进任何配置对象字段；不使用会自动生成 toString 的 DTO 保存主密钥；
 *       不记录主密钥或原始配置日志；不使用静态全局 Service Locator。</li>
 * </ul>
 */
@Slf4j
@Configuration
public class SecretSecurityConfiguration {

    /**
     * 主密钥 Provider。配置值只在此处用于构造 Provider，构造完成后不保留原始 Base64。
     */
    @Bean
    public SecretMasterKeyProvider secretMasterKeyProvider(
            @Value("${cms.security.secrets.master-key:}") String configuredMasterKey,
            @Value("${cms.security.secrets.key-file:}") String keyFile) {
        SecretMasterKeyProvider provider;
        if(configuredMasterKey!=null && !configuredMasterKey.isBlank()) {
            try { provider=SecretMasterKeyProvider.fromBase64(configuredMasterKey); }
            catch(MasterKeyConfigurationException invalid) {
                log.warn("[SecretSecurity] 主密钥配置无效，凭据功能暂停；其他功能仍可使用");
                provider=SecretMasterKeyProvider.fromBase64("");
            }
        } else if(keyFile!=null && !keyFile.isBlank()) {
            try { provider=new FileSecretMasterKeyProvider(java.nio.file.Path.of(keyFile)); }
            catch(java.nio.file.InvalidPathException invalid) { provider=SecretMasterKeyProvider.fromBase64(""); }
        } else provider=SecretMasterKeyProvider.fromBase64("");
        log.info("[SecretSecurity] SecretMasterKeyProvider initialized (available={})", provider.isAvailable());
        return provider;
    }

    @Bean
    public SecretCipher secretCipher(SecretMasterKeyProvider secretMasterKeyProvider) {
        return new SecretCipher(secretMasterKeyProvider);
    }

    // ---- SEC-01B.3：运行时引用解析链 ----

    /**
     * 环境变量密钥查找：生产实现只读 OS 环境变量（不读 system property / yml / 文件）。
     */
    @Bean
    public EnvironmentSecretLookup environmentSecretLookup() {
        return EnvironmentSecretLookup.systemEnvironment();
    }

    /**
     * 引用解析器：env → EnvironmentSecretLookup；managed → ManagedSecretStore（依赖接口，
     * 不感知数据库实现）。空主密钥时 env 引用仍可解析，managed 引用在调用时失败。
     */
    @Bean
    public SecretReferenceResolver secretReferenceResolver(EnvironmentSecretLookup envLookup,
                                                           ManagedSecretStore managedSecretStore) {
        return new DefaultSecretReferenceResolver(envLookup, managedSecretStore);
    }

    /**
     * 单值敏感配置解析器：只处理已由 schema 判定 sensitive 的配置值，不缓存、不写库。
     */
    @Bean
    public SecretConfigValueResolver secretConfigValueResolver(SecretReferenceResolver resolver) {
        return new SecretConfigValueResolver(resolver);
    }
}
