package com.unifiedmedia.cms.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SEC-01B.1 B 组：AES-256-GCM 原语 + EncryptedSecret 模型。
 * 全部使用明显虚构值（递增/全零字节、fake-adr 等），不使用任何真实凭证。
 */
class SecretCipherTest {

    private SecretCipher cipher;
    private byte[] aad;

    @BeforeEach
    void setUp() {
        byte[] keyBytes = new byte[32];
        for (int i = 0; i < 32; i++) keyBytes[i] = (byte) i; // 虚构递增 key
        String keyB64 = Base64.getEncoder().encodeToString(keyBytes);
        cipher = new SecretCipher(SecretMasterKeyProvider.fromBase64(keyB64));
        aad = "managed-secret:00000000-0000-0000-0000-000000000000:v1".getBytes();
    }

    private static byte[] plaintext(int len) {
        byte[] b = new byte[len];
        Arrays.fill(b, (byte) 'x');
        return b;
    }

    // ---- 往返与随机性 ----

    @Test
    @DisplayName("合法明文可往返")
    void roundTrip() {
        byte[] pt = plaintext(64);
        EncryptedSecret enc = cipher.encrypt(pt, aad);
        byte[] out = cipher.decrypt(enc, aad);
        assertArrayEquals(pt, out);
        // 调用方负责清零（演示 Javadoc 契约）
        Arrays.fill(out, (byte) 0);
    }

    @Test
    @DisplayName("同一明文、同一 AAD 连续加密两次，nonce/ciphertext 不同")
    void nonceRandomness() {
        byte[] pt = plaintext(32);
        EncryptedSecret e1 = cipher.encrypt(pt, aad);
        EncryptedSecret e2 = cipher.encrypt(pt, aad);
        assertFalse(Arrays.equals(e1.getNonce(), e2.getNonce()));
        assertFalse(Arrays.equals(e1.getCiphertext(), e2.getCiphertext()));
    }

    @Test
    @DisplayName("AAD 绑定：错误 AAD 无法解密")
    void wrongAadFails() {
        EncryptedSecret enc = cipher.encrypt(plaintext(16), aad);
        assertThrows(SecretDecryptionException.class,
                () -> cipher.decrypt(enc, "other-aad".getBytes()));
    }

    @Test
    @DisplayName("错误 key 无法解密")
    void wrongKeyFails() {
        EncryptedSecret enc = cipher.encrypt(plaintext(16), aad);
        byte[] otherKey = new byte[32];
        Arrays.fill(otherKey, (byte) 7);
        SecretCipher other = new SecretCipher(
                SecretMasterKeyProvider.fromBase64(Base64.getEncoder().encodeToString(otherKey)));
        assertThrows(SecretDecryptionException.class, () -> other.decrypt(enc, aad));
    }

    @Test
    @DisplayName("篡改 ciphertext 无法解密")
    void tamperedCiphertextFails() {
        EncryptedSecret enc = cipher.encrypt(plaintext(16), aad);
        byte[] bad = enc.getCiphertext();
        bad[0] ^= 0x01;
        EncryptedSecret tampered = new EncryptedSecret(
                enc.getAlgorithm(), enc.getKeyVersion(), enc.getNonce(), bad);
        assertThrows(SecretDecryptionException.class, () -> cipher.decrypt(tampered, aad));
    }

    @Test
    @DisplayName("篡改 nonce 无法解密")
    void tamperedNonceFails() {
        EncryptedSecret enc = cipher.encrypt(plaintext(16), aad);
        byte[] bad = enc.getNonce();
        bad[0] ^= 0x01;
        EncryptedSecret tampered = new EncryptedSecret(
                enc.getAlgorithm(), enc.getKeyVersion(), bad, enc.getCiphertext());
        assertThrows(SecretDecryptionException.class, () -> cipher.decrypt(tampered, aad));
    }

    // ---- 输入校验 ----

    @Test
    @DisplayName("空明文拒绝")
    void emptyPlaintextRejected() {
        assertThrows(SecretEncryptionException.class, () -> cipher.encrypt(new byte[0], aad));
        assertThrows(SecretEncryptionException.class, () -> cipher.encrypt(null, aad));
    }

    @Test
    @DisplayName("超限明文拒绝")
    void oversizedPlaintextRejected() {
        byte[] tooBig = new byte[SecretCipher.MAX_PLAINTEXT_BYTES + 1];
        assertThrows(SecretEncryptionException.class, () -> cipher.encrypt(tooBig, aad));
    }

    @Test
    @DisplayName("空 AAD 拒绝")
    void emptyAadRejected() {
        assertThrows(SecretEncryptionException.class, () -> cipher.encrypt(plaintext(8), new byte[0]));
        assertThrows(SecretEncryptionException.class, () -> cipher.encrypt(plaintext(8), null));
    }

    @Test
    @DisplayName("非法 nonce 长度拒绝（EncryptedSecret 校验）")
    void invalidNonceRejected() {
        assertThrows(IllegalArgumentException.class, () -> new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 1, new byte[11], new byte[32]));
        assertThrows(IllegalArgumentException.class, () -> new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 1, null, new byte[32]));
    }

    @Test
    @DisplayName("非法 algorithm 拒绝")
    void invalidAlgorithmRejected() {
        assertThrows(IllegalArgumentException.class, () -> new EncryptedSecret(
                "AES-256-CBC", 1, new byte[12], new byte[32]));
        assertThrows(IllegalArgumentException.class, () -> new EncryptedSecret(
                null, 1, new byte[12], new byte[32]));
    }

    @Test
    @DisplayName("非法 keyVersion 拒绝")
    void invalidKeyVersionRejected() {
        assertThrows(IllegalArgumentException.class, () -> new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 0, new byte[12], new byte[32]));
        assertThrows(IllegalArgumentException.class, () -> new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, -1, new byte[12], new byte[32]));
    }

    @Test
    @DisplayName("ciphertext 空或短于 GCM tag 拒绝")
    void shortCiphertextRejected() {
        assertThrows(IllegalArgumentException.class, () -> new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 1, new byte[12], new byte[15]));
        assertThrows(IllegalArgumentException.class, () -> new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 1, new byte[12], new byte[0]));
    }

    // ---- 模型防御性复制 ----

    @Test
    @DisplayName("EncryptedSecret 防御性复制有效")
    void defensiveCopy() {
        byte[] nonce = new byte[12];
        byte[] ct = new byte[32];
        EncryptedSecret enc = new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 1, nonce, ct);
        // 外部修改不影响内部
        nonce[0] = 9;
        ct[0] = 9;
        assertFalse(Arrays.equals(nonce, enc.getNonce()));
        // 修改 getNonce() 返回值也不影响内部
        byte[] leaked = enc.getNonce();
        leaked[1] = 77;
        assertFalse(Arrays.equals(leaked, enc.getNonce()));
        assertNotNull(enc);
    }

    @Test
    @DisplayName("EncryptedSecret.toString 不暴露内容")
    void toStringMasksContent() {
        EncryptedSecret enc = cipher.encrypt(plaintext(16), aad);
        String s = enc.toString();
        assertFalse(s.contains(Base64.getEncoder().encodeToString(enc.getCiphertext())));
        assertFalse(s.contains(Arrays.toString(enc.getNonce())));
        assertTrue(s.contains("***"));
        assertEquals(EncryptedSecret.ALGORITHM_AES_256_GCM, enc.getAlgorithm());
        assertEquals(1, enc.getKeyVersion());
    }

    @Test
    @DisplayName("明文数组不被修改")
    void callerPlaintextUntouched() {
        byte[] pt = plaintext(16);
        byte[] copy = Arrays.copyOf(pt, pt.length);
        cipher.encrypt(pt, aad);
        assertArrayEquals(copy, pt);
    }

    @Test
    @DisplayName("异常消息不包含明文/AAD/密文内容")
    void exceptionMessagesDoNotLeak() {
        String secretText = "my-plaintext-secret";
        String aadText = "managed-secret:fake-uuid:v1";
        // 空 AAD
        var e1 = assertThrows(SecretEncryptionException.class,
                () -> cipher.encrypt(plaintext(8), new byte[0]));
        assertFalse(e1.getMessage().contains(aadText));
        // 错误 AAD 解密
        EncryptedSecret enc = cipher.encrypt(secretText.getBytes(), aadText.getBytes());
        var e2 = assertThrows(SecretDecryptionException.class,
                () -> cipher.decrypt(enc, "totally-different-aad".getBytes()));
        assertFalse(e2.getMessage().contains(aadText));
        assertFalse(e2.getMessage().contains(secretText));
        assertFalse(e2.getMessage().contains(Arrays.toString(enc.getNonce())));
        // 主密钥不可用
        SecretCipher noKey = new SecretCipher(SecretMasterKeyProvider.fromBase64(""));
        var e3 = assertThrows(SecretEncryptionException.class,
                () -> noKey.encrypt(plaintext(8), aad));
        assertFalse(e3.getMessage().contains(aadText));
        // 明文超限
        var e4 = assertThrows(SecretEncryptionException.class,
                () -> cipher.encrypt(new byte[SecretCipher.MAX_PLAINTEXT_BYTES + 1], aad));
        assertFalse(e4.getMessage().contains("xxxxx"));
        // AAD 必填（解密路径 → SecretDecryptionException，SEC-01B.1A 修正）
        var e5 = assertThrows(SecretDecryptionException.class,
                () -> cipher.decrypt(enc, null));
        assertTrue(e5.getMessage().contains("AAD"));
    }

    // ---- SEC-01B.1A：错误边界修正 ----

    @Test
    @DisplayName("decrypt 缺主密钥 → SecretDecryptionException")
    void decryptWithoutKeyThrowsDecryptionException() {
        SecretCipher noKey = new SecretCipher(SecretMasterKeyProvider.fromBase64(""));
        EncryptedSecret enc = new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 1, new byte[12], new byte[32]);
        var ex = assertThrows(SecretDecryptionException.class, () -> noKey.decrypt(enc, aad));
        // 语义修正验证：解密路径绝不抛加密异常（两个异常类无继承关系，此断言恒真但表达契约）
        Class<?> exType = ex.getClass();
        assertFalse(SecretEncryptionException.class.isAssignableFrom(exType));
    }

    @Test
    @DisplayName("encrypt 缺主密钥 → SecretEncryptionException")
    void encryptWithoutKeyThrowsEncryptionException() {
        SecretCipher noKey = new SecretCipher(SecretMasterKeyProvider.fromBase64(""));
        assertThrows(SecretEncryptionException.class, () -> noKey.encrypt(plaintext(8), aad));
    }

    @Test
    @DisplayName("decrypt 空 AAD → SecretDecryptionException")
    void decryptEmptyAadThrowsDecryptionException() {
        EncryptedSecret enc = cipher.encrypt(plaintext(8), aad);
        assertThrows(SecretDecryptionException.class, () -> cipher.decrypt(enc, new byte[0]));
        assertThrows(SecretDecryptionException.class, () -> cipher.decrypt(enc, null));
    }

    @Test
    @DisplayName("keyVersion=2 → SecretDecryptionException，未尝试正常解密")
    void unsupportedKeyVersionFailsClosed() {
        EncryptedSecret enc = cipher.encrypt(plaintext(8), aad);
        // 构造 version=2 的结构合法对象（模拟未来密文的输入结构）
        byte[] nonce = enc.getNonce();
        byte[] ct = enc.getCiphertext();
        EncryptedSecret future = new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 2, nonce, ct);
        // 错误的 key 也无法解密 version=2（证明在 JCE 前就被版本检查拦截，
        // 与 key 无关地统一 fail closed）
        byte[] wrongKey = new byte[32];
        Arrays.fill(wrongKey, (byte) 7);
        SecretCipher other = new SecretCipher(
                SecretMasterKeyProvider.fromBase64(Base64.getEncoder().encodeToString(wrongKey)));
        assertThrows(SecretDecryptionException.class, () -> other.decrypt(future, aad));
        // 正确 key 也拒绝 version=2（绝不静默用 version 1 key 解 version 2 密文）
        assertThrows(SecretDecryptionException.class, () -> cipher.decrypt(future, aad));
        // 正确 key、version=1 仍可解密（版本检查没有误伤正常路径）
        assertArrayEquals(plaintext(8), cipher.decrypt(enc, aad));
    }

    @Test
    @DisplayName("不支持版本的异常消息不包含密文/AAD/原始敏感输入")
    void unsupportedVersionMessageDoesNotLeak() {
        EncryptedSecret enc = cipher.encrypt(plaintext(8), aad);
        EncryptedSecret future = new EncryptedSecret(
                EncryptedSecret.ALGORITHM_AES_256_GCM, 2, enc.getNonce(), enc.getCiphertext());
        var ex = assertThrows(SecretDecryptionException.class, () -> cipher.decrypt(future, aad));
        String msg = String.valueOf(ex.getMessage());
        assertFalse(msg.contains("managed-secret"));
        assertFalse(msg.contains(Base64.getEncoder().encodeToString(enc.getCiphertext())));
        assertFalse(msg.contains(Arrays.toString(enc.getNonce())));
        assertTrue(msg.contains("密钥版本"));
    }
}