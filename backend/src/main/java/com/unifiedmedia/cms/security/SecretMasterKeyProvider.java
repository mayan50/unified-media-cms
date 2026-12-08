package com.unifiedmedia.cms.security;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/**
 * 主密钥 Provider（SEC-01B.1）— 窄接口：暴露"是否有可用主密钥"与"取主密钥"两个能力。
 * <p>实现不得保存或暴露原始 Base64 字符串；不得输出 key 内容到 toString/日志/异常；
 * 返回的 SecretKey 的编码内容不可由调用方修改内部数组（防御性复制）。</p>
 * <p>本接口只覆盖 AES-256 主密钥（后续 managed: SecretStore 的底层密钥）。
 * 不实现数据库表、resolver 或迁移。</p>
 */
public interface SecretMasterKeyProvider {

    /** 主密钥是否已配置且通过校验。未配置时应用可正常启动，本方法返回 false。 */
    boolean isAvailable();

    /**
     * 取 AES-256 主密钥。
     *
     * @throws MasterKeyUnavailableException 未配置/不可用时（fail closed，消息固定且不含 key）
     */
    SecretKey requireKey() throws MasterKeyUnavailableException;

    /** 主密钥解码后的标准字节长度（AES-256 → 32 字节）。 */
    int REQUIRED_KEY_BYTES = 32;

    /** 默认实现：Base64 严格校验（32 字节），不保存原始 Base64。 */
    static SecretMasterKeyProvider fromBase64(String configuredBase64) {
        return new Base64SecretMasterKeyProvider(configuredBase64);
    }

    /** 默认实现，包内可见。 */
    final class Base64SecretMasterKeyProvider implements SecretMasterKeyProvider {

        private final SecretKey key;

        private Base64SecretMasterKeyProvider(String configuredBase64) {
            // fail closed 语义：
            // - null/空白 → available=false，构造不失败（应用可启动，加密能力 disabled）
            // - Base64 非法或长度 != 32 → 构造直接失败，错误消息不含原值
            if (configuredBase64 == null || configuredBase64.isBlank()) {
                this.key = null;
                return;
            }
            byte[] decoded;
            try {
                decoded = java.util.Base64.getDecoder().decode(configuredBase64.trim());
            } catch (IllegalArgumentException e) {
                throw new MasterKeyConfigurationException(
                        "CMS_SECRET_MASTER_KEY 不是合法 Base64（要求标准 Base64 编码的 32 字节 AES-256 密钥）");
            }
            if (decoded.length != REQUIRED_KEY_BYTES) {
                throw new MasterKeyConfigurationException(
                        "CMS_SECRET_MASTER_KEY 解码后必须严格为 32 字节（AES-256），当前长度不符");
            }
            this.key = new SecretKeySpec(decoded, "AES");
            // 尽力清零临时明文字节（best effort；Java 内存不能保证绝对擦除）
            java.util.Arrays.fill(decoded, (byte) 0);
        }

        @Override
        public boolean isAvailable() {
            return key != null;
        }

        @Override
        public SecretKey requireKey() throws MasterKeyUnavailableException {
            if (key == null) {
                throw new MasterKeyUnavailableException(
                        "主密钥未配置：设置 CMS_SECRET_MASTER_KEY（标准 Base64 的 32 字节 AES-256 密钥）后启用加密能力");
            }
            return key;
        }

        /** 不暴露 key 内容。 */
        @Override
        public String toString() {
            return "Base64SecretMasterKeyProvider{available=" + (key != null) + "}";
        }
    }
}