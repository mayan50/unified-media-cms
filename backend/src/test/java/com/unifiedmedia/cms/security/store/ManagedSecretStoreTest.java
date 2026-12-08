package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.EncryptedSecret;
import com.unifiedmedia.cms.security.MasterKeyConfigurationException;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * SEC-01B.2：ManagedSecretStore 逻辑单测（mock Repository）。
 * 全部使用虚构 fixture，不使用真实凭证。
 */
class ManagedSecretStoreTest {

    private static final String KEY_B64 = Base64.getEncoder().encodeToString(new byte[32]);
    private static final byte[] PLAINTEXT = "fixture-cookie-not-a-real-secret".getBytes();

    private ManagedSecretRepository repository;
    private SecretCipher cipher;
    private DbManagedSecretStore store;

    @BeforeEach
    void setUp() {
        repository = mock(ManagedSecretRepository.class);
        cipher = new SecretCipher(SecretMasterKeyProvider.fromBase64(KEY_B64));
        store = new DbManagedSecretStore(repository, cipher);
        when(repository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    @DisplayName("create 返回合法 managed: SecretRef")
    void createReturnsManagedRef() {
        SecretRef ref = store.create(PLAINTEXT);
        assertThat(ref.getScheme()).isEqualTo("managed");
        assertThat(ManagedSecretAad.refValue(UUID.fromString(ref.getReference())))
                .isEqualTo("managed:" + ref.getReference());
        assertThat(SecretRef.parse("managed:" + ref.getReference())).isEqualTo(ref);
    }

    @Test
    @DisplayName("create 后可 resolve 往返")
    void createResolveRoundTrip() {
        SecretRef ref = store.create(PLAINTEXT);
        UUID id = UUID.fromString(ref.getReference());
        when(repository.findById(id)).thenAnswer(inv ->
                Optional.of(savedEntityFor(id, PLAINTEXT)));
        byte[] out = store.resolve(id);
        assertThat(out).isEqualTo(PLAINTEXT);
        Arrays.fill(out, (byte) 0);
    }

    @Test
    @DisplayName("create 不修改调用方明文数组")
    void createDoesNotMutateCallerPlaintext() {
        byte[] pt = Arrays.copyOf(PLAINTEXT, PLAINTEXT.length);
        store.create(pt);
        assertThat(pt).isEqualTo(PLAINTEXT);
    }

    @Test
    @DisplayName("create 空/超限明文拒绝")
    void createRejectsBadPlaintext() {
        assertThatThrownBy(() -> store.create(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.create(new byte[0])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.create(new byte[SecretCipher.MAX_PLAINTEXT_BYTES + 1]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("resolve 不存在 ID → ManagedSecretNotFoundException")
    void resolveMissingIdFails() {
        UUID missing = UUID.randomUUID();
        when(repository.findById(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> store.resolve(missing))
                .isInstanceOf(ManagedSecretNotFoundException.class);
    }

    @Test
    @DisplayName("resolve null ID 安全失败")
    void resolveNullIdFails() {
        assertThatThrownBy(() -> store.resolve(null))
                .isInstanceOf(ManagedSecretStoreException.class);
    }

    @Test
    @DisplayName("resolve 返回新分配数组，不与内部状态共享")
    void resolveReturnsFreshArray() {
        SecretRef ref = store.create(PLAINTEXT);
        UUID id = UUID.fromString(ref.getReference());
        when(repository.findById(id)).thenAnswer(inv ->
                Optional.of(savedEntityFor(id, PLAINTEXT)));
        byte[] a = store.resolve(id);
        byte[] b = store.resolve(id);
        assertThat(a).isEqualTo(b);
        a[0] ^= 0x7f;
        assertThat(b[0]).isNotEqualTo(a[0]);
        Arrays.fill(a, (byte) 0);
        Arrays.fill(b, (byte) 0);
    }

    @Test
    @DisplayName("resolve 异常消息不包含 UUID/密文/nonce/AAD")
    void resolveMessagesDoNotLeak() {
        UUID missing = UUID.randomUUID();
        when(repository.findById(missing)).thenReturn(Optional.empty());
        Exception ex = new Exception();
        try {
            store.resolve(missing);
            throw new AssertionError("期望抛出 ManagedSecretNotFoundException");
        } catch (ManagedSecretNotFoundException e) {
            ex = e;
        }
        assertThat(String.valueOf(ex.getMessage())).doesNotContain(missing.toString());

        // 篡改场景
        SecretRef ref = store.create(PLAINTEXT);
        UUID id = UUID.fromString(ref.getReference());
        ManagedSecret entity = savedEntityFor(id, PLAINTEXT);
        byte[] bad = entity.getCiphertext();
        bad[0] ^= 0x01;
        ManagedSecret tampered = rebuildWithCiphertext(entity, bad);
        when(repository.findById(id)).thenReturn(Optional.of(tampered));
        Exception ex2 = new Exception();
        try {
            store.resolve(id);
            throw new AssertionError("期望抛出 ManagedSecretStoreException");
        } catch (ManagedSecretStoreException e) {
            ex2 = e;
        }
        String msg = String.valueOf(ex2.getMessage());
        assertThat(msg).doesNotContain(id.toString());
        assertThat(msg).doesNotContain("fixture-cookie");
        assertThat(msg).doesNotContain(Base64.getEncoder().encodeToString(bad));
    }

    @Test
    @DisplayName("replace 保持 UUID、新 nonce，旧引用解析新值")
    void replaceKeepsIdentityAndRotates() {
        SecretRef ref = store.create(PLAINTEXT);
        UUID id = UUID.fromString(ref.getReference());
        ManagedSecret original = savedEntityFor(id, PLAINTEXT);
        byte[] originalNonce = original.getNonce();

        when(repository.findByIdForUpdate(id)).thenReturn(Optional.of(original));
        when(repository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        byte[] newPlaintext = "replacement-value-not-real".getBytes();
        store.replace(id, newPlaintext);

        assertThat(original.getId()).isEqualTo(id);
        assertThat(original.getNonce()).isNotEqualTo(originalNonce);
        // 新值可解（rowVersion 由 JPA @Version 在真实持久化层递增，集成测试覆盖）
        byte[] resolved = decryptViaEntity(original, id);
        assertThat(resolved).isEqualTo(newPlaintext);
        Arrays.fill(resolved, (byte) 0);
    }

    @Test
    @DisplayName("replace 不存在 ID → ManagedSecretNotFoundException")
    void replaceMissingIdFails() {
        UUID missing = UUID.randomUUID();
        when(repository.findByIdForUpdate(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> store.replace(missing, PLAINTEXT))
                .isInstanceOf(ManagedSecretNotFoundException.class);
    }

    @Test
    @DisplayName("exists 不解密（不存在/存在）")
    void existsChecksOnly() {
        UUID id = UUID.randomUUID();
        when(repository.existsById(id)).thenReturn(true);
        assertThat(store.exists(id)).isTrue();
        assertThat(store.exists(UUID.randomUUID())).isFalse();
        assertThat(store.exists(null)).isFalse();
    }

    // ---- SEC-01B.3 F 组：持久化失败不误报成功 ----

    @Test
    @DisplayName("create 保存失败（DataAccessException）不返回引用")
    void createSaveFailureDoesNotReturnRef() {
        when(repository.saveAndFlush(any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));
        assertThatThrownBy(() -> store.create(PLAINTEXT))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessageNotContaining("db down");
        // 无任何 SecretRef 返回（异常即无返回值；再验证异常消息固定）
    }

    @Test
    @DisplayName("replace 保存/flush 失败抛 Store 异常，不误报成功")
    void replaceFlushFailureThrowsStoreException() {
        SecretRef ref = store.create(PLAINTEXT);
        UUID id = UUID.fromString(ref.getReference());
        ManagedSecret original = savedEntityFor(id, PLAINTEXT);
        when(repository.findByIdForUpdate(id)).thenReturn(Optional.of(original));
        when(repository.saveAndFlush(any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        assertThatThrownBy(() -> store.replace(id, "new-value".getBytes()))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessageNotContaining("db down");
    }

    @Test
    @DisplayName("create 失败消息不包含底层异常原文/SQL")
    void persistenceFailureMessagesSafe() {
        when(repository.saveAndFlush(any()))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException(
                        "ERROR: duplicate key ... detail SQL ..."));
        Exception ex = new Exception();
        try {
            store.create(PLAINTEXT);
            throw new AssertionError("期望失败");
        } catch (ManagedSecretStoreException e) {
            ex = e;
        }
        assertThat(String.valueOf(ex.getMessage()))
                .doesNotContain("duplicate")
                .doesNotContain("SQL")
                .doesNotContain("DataIntegrity");
    }

    @Test
    @DisplayName("resolve/replace/exists 的数据库读取失败统一转换为安全领域异常")
    void repositoryReadFailuresAreConvertedSafely() {
        UUID id = UUID.randomUUID();
        String internalDetail = "private-db-detail";
        when(repository.findById(id)).thenThrow(new DataAccessResourceFailureException(internalDetail));
        when(repository.findByIdForUpdate(id)).thenThrow(new DataAccessResourceFailureException(internalDetail));
        when(repository.existsById(id)).thenThrow(new DataAccessResourceFailureException(internalDetail));

        assertThatThrownBy(() -> store.resolve(id))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessageNotContaining(internalDetail);
        assertThatThrownBy(() -> store.replace(id, PLAINTEXT))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessageNotContaining(internalDetail);
        assertThatThrownBy(() -> store.exists(id))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessageNotContaining(internalDetail);
    }

    @Test
    @DisplayName("损坏行的 null keyVersion 收敛为固定领域异常")
    void corruptNullKeyVersionFailsClosed() throws Exception {
        UUID id = UUID.randomUUID();
        ManagedSecret corrupt = savedEntityFor(id, PLAINTEXT);
        Field keyVersion = ManagedSecret.class.getDeclaredField("keyVersion");
        keyVersion.setAccessible(true);
        keyVersion.set(corrupt, null);
        when(repository.findById(id)).thenReturn(Optional.of(corrupt));

        assertThatThrownBy(() -> store.resolve(id))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessage("托管密钥数据结构非法");
    }

    // ---- helpers ----

    /** 真实加密生成持久化实体（不复制生产加密逻辑——直接用 SecretCipher）。 */
    private ManagedSecret savedEntityFor(UUID id, byte[] plaintext) {
        byte[] aad = ManagedSecretAad.forRecord(id, EncryptedSecret.CURRENT_KEY_VERSION);
        EncryptedSecret enc = cipher.encrypt(plaintext, aad);
        Arrays.fill(aad, (byte) 0);
        return new ManagedSecret(id, enc);
    }

    private ManagedSecret rebuildWithCiphertext(ManagedSecret original, byte[] tamperedCiphertext) {
        EncryptedSecret tampered = new EncryptedSecret(
                original.getAlgorithm(), original.getKeyVersion(),
                original.getNonce(), tamperedCiphertext);
        return new ManagedSecret(original.getId(), tampered);
    }

    private byte[] decryptViaEntity(ManagedSecret entity, UUID id) {
        byte[] aad = ManagedSecretAad.forRecord(id, entity.getKeyVersion());
        try {
            return cipher.decrypt(entity.toEncryptedSecret(), aad);
        } finally {
            Arrays.fill(aad, (byte) 0);
        }
    }
}
