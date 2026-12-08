package com.unifiedmedia.cms.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SEC-01B.1 A 组：主密钥 Provider。
 * 全部使用明显虚构值（全零/递增字节），不使用任何真实凭证。
 */
class SecretMasterKeyProviderTest {

    /** 虚构 32 字节密钥的 Base64（递增字节）。 */
    private static final String VALID_KEY_B64 =
            Base64.getEncoder().encodeToString(new byte[]{
                    0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
                    16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31});

    @Test
    @DisplayName("空配置时 unavailable，但不会在构造阶段失败")
    void emptyConfigUnavailable() {
        SecretMasterKeyProvider p = SecretMasterKeyProvider.fromBase64(null);
        assertFalse(p.isAvailable());
        SecretMasterKeyProvider p2 = SecretMasterKeyProvider.fromBase64("");
        assertFalse(p2.isAvailable());
        SecretMasterKeyProvider p3 = SecretMasterKeyProvider.fromBase64("   ");
        assertFalse(p3.isAvailable());
    }

    @Test
    @DisplayName("unavailable 时 requireKey() 明确失败")
    void requireKeyFailsWhenUnavailable() {
        SecretMasterKeyProvider p = SecretMasterKeyProvider.fromBase64("");
        assertThrows(MasterKeyUnavailableException.class, p::requireKey);
    }

    @Test
    @DisplayName("合法 Base64 32 字节 key 可用")
    void validKeyAvailable() {
        SecretMasterKeyProvider p = SecretMasterKeyProvider.fromBase64(VALID_KEY_B64);
        assertTrue(p.isAvailable());
        SecretKey key = p.requireKey();
        assertEquals("AES", key.getAlgorithm());
        assertEquals(32, key.getEncoded().length);
    }

    @Test
    @DisplayName("非法 Base64 fail closed")
    void invalidBase64FailsClosed() {
        assertThrows(MasterKeyConfigurationException.class,
                () -> SecretMasterKeyProvider.fromBase64("not-base64!!!"));
    }

    @Test
    @DisplayName("31 字节拒绝")
    void rejects31Bytes() {
        String b31 = Base64.getEncoder().encodeToString(new byte[31]);
        assertThrows(MasterKeyConfigurationException.class,
                () -> SecretMasterKeyProvider.fromBase64(b31));
    }

    @Test
    @DisplayName("33 字节拒绝")
    void rejects33Bytes() {
        String b33 = Base64.getEncoder().encodeToString(new byte[33]);
        assertThrows(MasterKeyConfigurationException.class,
                () -> SecretMasterKeyProvider.fromBase64(b33));
    }

    @Test
    @DisplayName("错误消息不包含原输入")
    void errorMessagesDoNotLeakInput() {
        String rawInput = "my-raw-bad-input-value";
        var ex = assertThrows(MasterKeyConfigurationException.class,
                () -> SecretMasterKeyProvider.fromBase64(rawInput));
        assertFalse(ex.getMessage().contains(rawInput));

        String b31 = Base64.getEncoder().encodeToString(new byte[31]);
        var ex2 = assertThrows(MasterKeyConfigurationException.class,
                () -> SecretMasterKeyProvider.fromBase64(b31));
        assertFalse(ex2.getMessage().contains(b31));
    }

    @Test
    @DisplayName("Provider/toString 不暴露 key")
    void toStringDoesNotExposeKey() {
        SecretMasterKeyProvider p = SecretMasterKeyProvider.fromBase64(VALID_KEY_B64);
        String s = p.toString();
        assertFalse(s.contains(VALID_KEY_B64));
        assertFalse(s.contains("0,1,2"));
        assertTrue(s.contains("available=true"));
    }
}