package com.unifiedmedia.cms.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ContextConsumer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import com.unifiedmedia.cms.config.SecretSecurityConfiguration;

import java.util.Base64;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SEC-01B.1A：Spring 配置接线测试（ApplicationContextRunner，只加载安全配置类，
 * 不启动数据库/Web）。全部属性显式传入虚构 fixture，不读取开发者机器真实环境变量。
 */
class SecretSecurityConfigurationTest {

    private static final String PROP = "cms.security.secrets.master-key";

    /** 虚构 32 字节递增 key 的 Base64。 */
    private static final String VALID_KEY_B64 =
            Base64.getEncoder().encodeToString(new byte[]{
                    0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
                    16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31});

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SecretSecurityConfiguration.class))
            // ManagedSecretStore 由 @Service 组件扫描提供（DbManagedSecretStore），
            // ApplicationContextRunner 只加载配置类时需补一个轻量 bean 定义
            .withBean("testManagedSecretStore", com.unifiedmedia.cms.security.store.ManagedSecretStore.class,
                    () -> new com.unifiedmedia.cms.security.store.ManagedSecretStore() {
                        @Override
                        public com.unifiedmedia.cms.pipeline.core.SecretRef create(byte[] plaintext) {
                            throw new UnsupportedOperationException("配置测试不需要");
                        }
                        @Override
                        public byte[] resolve(java.util.UUID id) {
                            throw new com.unifiedmedia.cms.security.store.ManagedSecretNotFoundException();
                        }
                        @Override
                        public void replace(java.util.UUID id, byte[] plaintext) {
                            throw new UnsupportedOperationException("配置测试不需要");
                        }
                        @Override
                        public boolean exists(java.util.UUID id) {
                            return false;
                        }
                    });

    // ---- 1. 未配置属性 ----

    @Test
    @DisplayName("未配置属性：上下文启动成功，两 Bean 存在，Provider unavailable，encrypt 安全失败")
    void noPropertyStartsAndIsDisabled() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(SecretMasterKeyProvider.class);
            assertThat(context).hasSingleBean(SecretCipher.class);
            SecretMasterKeyProvider provider = context.getBean(SecretMasterKeyProvider.class);
            assertThat(provider.isAvailable()).isFalse();
            SecretCipher cipher = context.getBean(SecretCipher.class);
            // 调用加密安全失败（SecretEncryptionException）
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> cipher.encrypt("x".getBytes(), "aad".getBytes()))
                    .isInstanceOf(SecretEncryptionException.class);
        });
    }

    @Test
    @DisplayName("空字符串属性等价未配置：启动成功且 unavailable")
    void emptyPropertyStartsAndIsDisabled() {
        runner.withPropertyValues(PROP + "=").run(context -> {
            assertThat(context).hasSingleBean(SecretMasterKeyProvider.class);
            assertThat(context.getBean(SecretMasterKeyProvider.class).isAvailable()).isFalse();
        });
    }

    // ---- 2. 合法配置 ----

    @Test
    @DisplayName("合法 Base64 32 字节：启动成功，两 Bean 均存在，加解密往返成功")
    void validPropertyRoundTrip() {
        runner.withPropertyValues(PROP + "=" + VALID_KEY_B64).run(context -> {
            assertThat(context).hasSingleBean(SecretMasterKeyProvider.class);
            assertThat(context).hasSingleBean(SecretCipher.class);
            assertThat(context.getBean(SecretMasterKeyProvider.class).isAvailable()).isTrue();

            SecretCipher cipher = context.getBean(SecretCipher.class);
            byte[] pt = "round-trip-plaintext".getBytes();
            byte[] aad = "managed-secret:fixture:v1".getBytes();
            EncryptedSecret enc = cipher.encrypt(pt, aad);
            byte[] out = cipher.decrypt(enc, aad);
            org.assertj.core.api.Assertions.assertThat(out).isEqualTo(pt);
        });
    }

    // ---- 3/4/5. 非法配置 fail closed ----

    @ParameterizedTest(name = "{index}: {0}")
    @MethodSource("invalidProperties")
    @DisplayName("非法主密钥配置只禁用凭据，不阻止上下文启动")
    void invalidPropertyFailsContext(String label, String propertyValue) {
        runner.withPropertyValues(PROP + "=" + propertyValue).run(context -> {
            assertThat(context.getStartupFailure()).isNull();
            assertThat(context.getBean(SecretMasterKeyProvider.class).isAvailable()).isFalse();
            org.assertj.core.api.Assertions.assertThatThrownBy(()->context.getBean(SecretCipher.class).encrypt("x".getBytes(),"aad".getBytes()))
                    .isInstanceOf(SecretEncryptionException.class).hasMessageNotContaining(propertyValue);
        });
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> invalidProperties() {
        return Stream.of(
                org.junit.jupiter.params.provider.Arguments.of("非法 Base64", "definitely-not-base64!!!"),
                org.junit.jupiter.params.provider.Arguments.of("31 字节",
                        Base64.getEncoder().encodeToString(new byte[31])),
                org.junit.jupiter.params.provider.Arguments.of("33 字节",
                        Base64.getEncoder().encodeToString(new byte[33])));
    }

    private static boolean hasCauseOfType(Throwable t, Class<? extends Throwable> type) {
        while (t != null) {
            if (type.isInstance(t)) return true;
            t = t.getCause();
        }
        return false;
    }
}
