package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.security.EncryptedSecret;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * SEC-01B.2：启动完整性校验分支单测（mock Repository / 轻量对象）。
 * 全部使用虚构 fixture，不使用真实凭证。
 */
class ManagedSecretStartupValidatorTest {

    private static final String KEY_B64 = Base64.getEncoder().encodeToString(new byte[32]);
    private static final byte[] FIXTURE_PLAINTEXT = "fixture-cookie-not-a-real-secret".getBytes();

    private ManagedSecretRepository repository;
    private SecretCipher cipher;

    @BeforeEach
    void setUp() {
        repository = mock(ManagedSecretRepository.class);
        when(repository.count()).thenReturn(0L);
        cipher = new SecretCipher(SecretMasterKeyProvider.fromBase64(KEY_B64));
    }

    private ManagedSecretStartupValidator validator(boolean withKey) {
        SecretMasterKeyProvider provider =
                SecretMasterKeyProvider.fromBase64(withKey ? KEY_B64 : "");
        DbManagedSecretStore store = new DbManagedSecretStore(repository, cipher);
        return new ManagedSecretStartupValidator(repository, provider, store);
    }

    private ManagedSecret persistedEntity(UUID id) {
        byte[] aad = ManagedSecretAad.forRecord(id, EncryptedSecret.CURRENT_KEY_VERSION);
        EncryptedSecret enc = cipher.encrypt(FIXTURE_PLAINTEXT, aad);
        Arrays.fill(aad, (byte) 0);
        return new ManagedSecret(id, enc);
    }

    private void mockSingleRecord(UUID id) {
        when(repository.count()).thenReturn(1L);
        when(repository.findAllForValidation(any()))
                .thenReturn(List.of(persistedEntity(id)));
        // DbManagedSecretStore.resolve 内部走 findById：同样返回该实体
        when(repository.findById(id)).thenAnswer(inv ->
                java.util.Optional.of(persistedEntity(id)));
    }

    // ---- 1/2. 空库 ----

    @Test
    @DisplayName("空库 + 无 key → 通过")
    void emptyDbNoKeyPasses() {
        assertThatCode(() -> validator(false).run(new DefaultApplicationArguments()))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("空库 + 有 key → 通过")
    void emptyDbWithKeyPasses() {
        assertThatCode(() -> validator(true).run(new DefaultApplicationArguments()))
                .doesNotThrowAnyException();
    }

    // ---- 3. 有记录 + 无 key ----

    @Test
    @DisplayName("有记录 + 无 key → 凭据不可用但允许启动，状态不含 ID/密文")
    void recordsWithoutKeyBlocksStartup() {
        UUID id = UUID.randomUUID();
        when(repository.count()).thenReturn(1L);
        var validation=validator(false);
        assertThatCode(()->validation.run(new DefaultApplicationArguments())).doesNotThrowAnyException();
        assertThat(validation.status().available()).isFalse();
        assertThat(validation.status().code()).isEqualTo("KEY_UNAVAILABLE");
        assertThat(validation.status().toString()).doesNotContain(id.toString());
    }

    // ---- 4. 有记录 + 正确 key ----

    @Test
    @DisplayName("有记录 + 正确 key → 通过")
    void recordsWithCorrectKeyPasses() {
        mockSingleRecord(UUID.randomUUID());
        assertThatCode(() -> validator(true).run(new DefaultApplicationArguments()))
                .doesNotThrowAnyException();
    }

    // ---- 5. 有记录 + 错误 key ----

    @Test
    @DisplayName("有记录 + 错误 key → 凭据不可用但允许启动，不透露是哪一条")
    void recordsWithWrongKeyBlocksStartup() {
        UUID id = UUID.randomUUID();
        when(repository.count()).thenReturn(1L);
        when(repository.findAllForValidation(any()))
                .thenReturn(List.of(persistedEntity(id)));
        when(repository.findById(id)).thenAnswer(inv ->
                java.util.Optional.of(persistedEntity(id)));
        // 用另一把 key 的 cipher 组装 validator（错误的"当前主密钥"）
        byte[] wrongKey = new byte[32];
        java.util.Arrays.fill(wrongKey, (byte) 9);
        SecretMasterKeyProvider wrongProvider =
                SecretMasterKeyProvider.fromBase64(Base64.getEncoder().encodeToString(wrongKey));
        ManagedSecretStartupValidator v = new ManagedSecretStartupValidator(
                repository, wrongProvider, new DbManagedSecretStore(repository, new SecretCipher(wrongProvider)));

        assertThatCode(()->v.run(new DefaultApplicationArguments())).doesNotThrowAnyException();
        assertThat(v.status().available()).isFalse();
        assertThat(v.status().unreadable()).isEqualTo(1);
        assertThatThrownBy(v::requireHealthyForMaintenance).isInstanceOf(ManagedSecretStoreException.class);
        String msg = v.status().toString();
        assertThat(msg).doesNotContain(id.toString());
        assertThat(msg).doesNotContain("fixture-cookie");
        assertThat(msg).doesNotContain("managed-secret");
    }

    // ---- 6. 损坏记录 ----

    @Test
    @DisplayName("损坏记录（密文篡改）→ 保留记录并暂停凭据，不阻止启动")
    void corruptedRecordBlocksStartup() {
        UUID id = UUID.randomUUID();
        ManagedSecret entity = persistedEntity(id);
        byte[] tampered = entity.getCiphertext();
        tampered[0] ^= 0x01;
        ManagedSecret corrupted = new ManagedSecret(id, new EncryptedSecret(
                entity.getAlgorithm(), entity.getKeyVersion(), entity.getNonce(), tampered));
        when(repository.count()).thenReturn(1L);
        when(repository.findAllForValidation(any())).thenReturn(List.of(corrupted));
        when(repository.findById(id)).thenReturn(java.util.Optional.of(corrupted));

        var validation=validator(true);
        assertThatCode(()->validation.run(new DefaultApplicationArguments())).doesNotThrowAnyException();
        assertThat(validation.status().available()).isFalse();
        assertThat(validation.status().unreadable()).isEqualTo(1);
        org.mockito.Mockito.verify(repository,org.mockito.Mockito.never()).delete(any());
    }

    // ---- 7. 多记录逐条验证并清零 ----

    @Test
    @DisplayName("多记录逐条验证，返回的明文被逐条清零")
    void multiRecordVerificationClearsPlaintext() {
        // 通过包装 store 记录 resolve 返回的数组，验证 finally 清零确实发生
        List<byte[]> resolvedPlaintexts = new ArrayList<>();
        DbManagedSecretStore spyingStore = new DbManagedSecretStore(repository, cipher) {
            @Override
            public byte[] resolve(UUID id) {
                byte[] out = super.resolve(id);
                resolvedPlaintexts.add(out);
                return out;
            }
        };
        List<UUID> ids = IntStream.range(0, 3).mapToObj(i -> UUID.randomUUID()).collect(Collectors.toList());
        when(repository.count()).thenReturn((long) ids.size());
        when(repository.findAllForValidation(any()))
                .thenReturn(ids.stream().map(this::persistedEntity).collect(Collectors.toList()));
        for (UUID mid : ids) {
            when(repository.findById(mid)).thenAnswer(inv ->
                    java.util.Optional.of(persistedEntity(mid)));
        }

        SecretMasterKeyProvider provider = SecretMasterKeyProvider.fromBase64(KEY_B64);
        ManagedSecretStartupValidator v = new ManagedSecretStartupValidator(
                repository, provider, spyingStore);
        assertThatCode(() -> v.run(new DefaultApplicationArguments())).doesNotThrowAnyException();

        assertThat(resolvedPlaintexts).hasSize(ids.size());
        // 全部被清零
        for (byte[] pt : resolvedPlaintexts) {
            assertThat(pt).containsOnly(0);
        }
    }

    // ---- 8. 幂等 ----

    @Test
    @DisplayName("重复执行幂等（只读，不修改记录）")
    void repeatedRunIsIdempotent() {
        UUID id = UUID.randomUUID();
        ManagedSecret entity = persistedEntity(id);
        byte[] nonceBefore = entity.getNonce();
        byte[] ctBefore = entity.getCiphertext();
        when(repository.count()).thenReturn(1L);
        when(repository.findAllForValidation(any())).thenReturn(List.of(entity));
        when(repository.findById(id)).thenReturn(java.util.Optional.of(persistedEntity(id)));

        ManagedSecretStartupValidator v = validator(true);
        assertThatCode(() -> {
            v.run(new DefaultApplicationArguments());
            v.run(new DefaultApplicationArguments());
        }).doesNotThrowAnyException();

        // 实体未被修改
        assertThat(entity.getNonce()).isEqualTo(nonceBefore);
        assertThat(entity.getCiphertext()).isEqualTo(ctBefore);
    }

    // ---- 9. 错误消息不含敏感信息 ----

    @Test
    @DisplayName("校验失败消息不包含 ID/密文/nonce/AAD/fixture 明文")
    void failureMessagesDoNotLeak() {
        UUID id = UUID.randomUUID();
        ManagedSecret entity = persistedEntity(id);
        byte[] tampered = entity.getNonce();
        tampered[0] ^= 0x01;
        ManagedSecret corrupted = new ManagedSecret(id, new EncryptedSecret(
                entity.getAlgorithm(), entity.getKeyVersion(), tampered, entity.getCiphertext()));
        when(repository.count()).thenReturn(1L);
        when(repository.findAllForValidation(any())).thenReturn(List.of(corrupted));
        when(repository.findById(id)).thenReturn(java.util.Optional.of(corrupted));

        var validation=validator(true);
        assertThatCode(()->validation.run(new DefaultApplicationArguments())).doesNotThrowAnyException();
        String msg = validation.status().toString();
        assertThat(msg).doesNotContain(id.toString());
        assertThat(msg).doesNotContain("fixture-cookie");
        assertThat(msg).doesNotContain("managed-secret");
        assertThat(msg).doesNotContain(Base64.getEncoder().encodeToString(entity.getCiphertext()));
    }

    @Test
    @DisplayName("启动检查的数据库读取失败以安全消息阻止启动")
    void repositoryFailureBlocksStartupSafely() {
        String internalDetail = "private-db-url";
        when(repository.count()).thenThrow(new DataAccessResourceFailureException(internalDetail));

        assertThatThrownBy(() -> validator(true).run(new DefaultApplicationArguments()))
                .isInstanceOf(ManagedSecretStoreException.class)
                .hasMessage("托管密钥库启动检查无法读取数据库")
                .hasMessageNotContaining(internalDetail);
    }
}
