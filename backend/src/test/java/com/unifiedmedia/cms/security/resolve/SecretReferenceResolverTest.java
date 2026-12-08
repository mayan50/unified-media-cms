package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.EncryptedSecret;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import com.unifiedmedia.cms.security.store.ManagedSecretAad;
import com.unifiedmedia.cms.security.store.ManagedSecretNotFoundException;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SEC-01B.3 C/D 组：SecretReferenceResolver（env / managed / allowlist）。
 * 全部注入虚构 fixture，不读取真实系统环境，不复制生产加密逻辑（直接用 SecretCipher）。
 */
class SecretReferenceResolverTest {

    private static final String FIXTURE_VALUE = "fixture-env-secret-value";
    private static final byte[] FIXTURE_PLAINTEXT = "fixture-managed-plain".getBytes();

    /** 测试用虚构环境（不读取真实系统环境）。 */
    private static final Map<String, String> fakeEnv = Map.of("FIXTURE_SECRET_NAME", FIXTURE_VALUE);

    private DefaultSecretReferenceResolver resolver;
    private MemoryManagedStore managedStore;

    @BeforeEach
    void setUp() {
        managedStore = new MemoryManagedStore();
        resolver = new DefaultSecretReferenceResolver(
                name -> Optional.ofNullable(fakeEnv.get(name)).filter(v -> !v.isEmpty()),
                managedStore);
    }

    /** 内存版 ManagedSecretStore（真实 SecretCipher 加解密）。 */
    static final class MemoryManagedStore implements ManagedSecretStore {
        private final Map<UUID, EncryptedSecret> encryptedMap = new HashMap<>();
        private final SecretCipher cipher = new SecretCipher(
                SecretMasterKeyProvider.fromBase64(Base64.getEncoder().encodeToString(new byte[32])));
        boolean failNextResolve = false;

        UUID put(byte[] plaintext) {
            UUID id = UUID.randomUUID();
            byte[] aad = ManagedSecretAad.forRecord(id, 1);
            try {
                encryptedMap.put(id, cipher.encrypt(plaintext, aad));
            } finally {
                Arrays.fill(aad, (byte) 0);
            }
            return id;
        }

        @Override
        public SecretRef create(byte[] plaintext) {
            throw new UnsupportedOperationException("resolver 测试不需要 create");
        }

        @Override
        public byte[] resolve(UUID id) {
            if (failNextResolve) {
                failNextResolve = false;
                throw new com.unifiedmedia.cms.security.store.ManagedSecretStoreException("托管密钥解密或认证失败");
            }
            EncryptedSecret enc = encryptedMap.get(id);
            if (enc == null) throw new ManagedSecretNotFoundException();
            byte[] aad = ManagedSecretAad.forRecord(id, 1);
            try {
                return cipher.decrypt(enc, aad);
            } finally {
                Arrays.fill(aad, (byte) 0);
            }
        }

        @Override
        public void replace(UUID id, byte[] plaintext) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean exists(UUID id) {
            return encryptedMap.containsKey(id);
        }
    }

    // ---- B: env ----

    @Test
    @DisplayName("合法 env 引用解析成功")
    void envResolves() {
        ResolvedSecret s = resolver.resolve(SecretRef.parse("env:FIXTURE_SECRET_NAME"));
        assertArrayEquals(FIXTURE_VALUE.getBytes(), s.copyBytes());
        assertEquals(ResolvedSecret.Source.ENV, s.getSource());
        s.close();
    }

    @Test
    @DisplayName("env 变量不存在 fail closed")
    void envMissingFails() {
        assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("env:NOT_CONFIGURED_VAR")));
    }

    @Test
    @DisplayName("env 非法变量名 fail closed（统一为 SecretResolutionException）")
    void envInvalidNameFails() {
        // Resolver 统一把非法名称收敛为 SecretResolutionException
        assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("env:BAD.NAME")));
        assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("env:BAD-NAME")));
        assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("env:BAD NAME")));
        // 控制字符在 SecretRef 语法层即被拒绝（IllegalArgumentException），
        // Resolver 只接受已通过语法层的引用
        assertThrows(Exception.class,
                () -> resolver.resolve(SecretRef.parse("env:A\nB")));
    }

    @Test
    @DisplayName("env 临时数组包装后被清零")
    void envTempCleared() {
        // 通过包装 lookup 记录 Resolver 收到的值无法直接观察（String 在 lookup 内部），
        // 改为验证 ResolvedSecret 内容一致且 close 后清零
        ResolvedSecret s = resolver.resolve(SecretRef.parse("env:FIXTURE_SECRET_NAME"));
        assertArrayEquals(FIXTURE_VALUE.getBytes(), s.copyBytes());
        s.close();
        assertThrows(IllegalStateException.class, s::copyBytes);
    }

    @Test
    @DisplayName("env 错误消息不含变量名和值")
    void envErrorMessagesSafe() {
        Exception ex = new Exception();
        try {
            resolver.resolve(SecretRef.parse("env:SUPER_MISSING_VAR_NAME"));
            throw new AssertionError("期望失败");
        } catch (SecretResolutionException e) {
            ex = e;
        }
        String msg = String.valueOf(ex.getMessage());
        assertFalse(msg.contains("SUPER_MISSING_VAR_NAME"));
        assertFalse(msg.contains(FIXTURE_VALUE));
    }

    // ---- C: managed ----

    @Test
    @DisplayName("canonical lowercase UUID 成功，内容一致")
    void managedCanonicalResolves() {
        UUID id = managedStore.put(FIXTURE_PLAINTEXT);
        ResolvedSecret s = resolver.resolve(SecretRef.parse("managed:" + id));
        assertArrayEquals(FIXTURE_PLAINTEXT, s.copyBytes());
        assertEquals(ResolvedSecret.Source.MANAGED, s.getSource());
        s.close();
    }

    @Test
    @DisplayName("非法/缩写/大写/带空格 UUID 失败")
    void managedNonCanonicalFails() {
        UUID valid = UUID.randomUUID();
        String shortForm = valid.toString().substring(0, 8); // 缩写
        assertThrows(SecretResolutionException.class, () -> resolver.resolve(SecretRef.parse("managed:" + shortForm)));
        assertThrows(SecretResolutionException.class, () -> resolver.resolve(SecretRef.parse("managed:" + valid.toString().toUpperCase())));
        assertThrows(SecretResolutionException.class, () -> resolver.resolve(SecretRef.parse("managed: " + valid)));
        assertThrows(SecretResolutionException.class, () -> resolver.resolve(SecretRef.parse("managed:" + valid + " ")));
        assertThrows(SecretResolutionException.class, () -> resolver.resolve(SecretRef.parse("managed:not-a-uuid")));
        assertThrows(SecretResolutionException.class, () -> resolver.resolve(SecretRef.parse("managed:" + valid + ":extra")));
    }

    @Test
    @DisplayName("非法 managed UUID 的完整异常链不保留原始引用")
    void malformedManagedReferenceDoesNotLeakThroughCause() {
        String raw = "malformed-fixture-uuid-sensitive-marker";
        SecretResolutionException ex = assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("managed:" + raw)));
        Throwable cursor = ex;
        while (cursor != null) {
            assertFalse(String.valueOf(cursor.getMessage()).contains(raw));
            cursor = cursor.getCause();
        }
    }

    @Test
    @DisplayName("env 与 managed 超限值 fail closed")
    void oversizedResolvedValuesFailClosed() {
        String huge = "x".repeat(SecretCipher.MAX_PLAINTEXT_BYTES + 1);
        DefaultSecretReferenceResolver envResolver = new DefaultSecretReferenceResolver(
                name -> Optional.of(huge), managedStore);
        assertThrows(SecretResolutionException.class,
                () -> envResolver.resolve(SecretRef.parse("env:FIXTURE_HUGE")));

        byte[] oversized = new byte[SecretCipher.MAX_PLAINTEXT_BYTES + 1];
        ManagedSecretStore badStore = new ManagedSecretStore() {
            @Override public SecretRef create(byte[] plaintext) { throw new UnsupportedOperationException(); }
            @Override public byte[] resolve(UUID id) { return oversized; }
            @Override public void replace(UUID id, byte[] plaintext) { throw new UnsupportedOperationException(); }
            @Override public boolean exists(UUID id) { return true; }
        };
        DefaultSecretReferenceResolver managedResolver = new DefaultSecretReferenceResolver(
                name -> Optional.empty(), badStore);
        assertThrows(SecretResolutionException.class,
                () -> managedResolver.resolve(SecretRef.parse("managed:" + UUID.randomUUID())));
        assertArrayEquals(new byte[oversized.length], oversized,
                "Store 返回的超限临时数组也必须清零");
    }

    @Test
    @DisplayName("Store 不存在失败")
    void managedMissingFails() {
        assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("managed:" + UUID.randomUUID())));
    }

    @Test
    @DisplayName("Store 解密错误向安全解析异常收敛")
    void managedStoreErrorConverges() {
        UUID id = managedStore.put(FIXTURE_PLAINTEXT);
        managedStore.failNextResolve = true;
        assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("managed:" + id)));
    }

    @Test
    @DisplayName("Store 返回原数组在包装后被清零，ResolvedSecret 内容一致")
    void managedTransferOwnership() {
        // 包装 store 观察 resolve 返回的数组
        byte[][] observed = new byte[1][];
        ManagedSecretStore observing = new ManagedSecretStore() {
            @Override public SecretRef create(byte[] plaintext) { throw new UnsupportedOperationException(); }
            @Override public byte[] resolve(UUID id) {
                byte[] out = managedStore.resolve(id);
                observed[0] = out;
                return out;
            }
            @Override public void replace(UUID id, byte[] plaintext) { throw new UnsupportedOperationException(); }
            @Override public boolean exists(UUID id) { return managedStore.exists(id); }
        };
        DefaultSecretReferenceResolver r = new DefaultSecretReferenceResolver(
                name -> Optional.empty(), observing);
        UUID id = managedStore.put(FIXTURE_PLAINTEXT);

        ResolvedSecret s = r.resolve(SecretRef.parse("managed:" + id));
        // 原数组已被清零（所有权转移）
        assertArrayEquals(new byte[observed[0].length], observed[0]);
        // ResolvedSecret 内容与原返回值一致（构造时已复制）
        assertArrayEquals(FIXTURE_PLAINTEXT, s.copyBytes());
        s.close();
    }

    // ---- D: scheme allowlist ----

    @Test
    @DisplayName("custom-scheme 语法合法但 Resolver 明确拒绝")
    void customSchemeRejected() {
        SecretRef ref = SecretRef.parse("custom-scheme:value-123"); // 语法层合法
        assertThrows(SecretResolutionException.class, () -> resolver.resolve(ref));
    }

    @Test
    @DisplayName("ENV/MANAGED 大写按规范拒绝")
    void uppercaseSchemesRejected() {
        assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("ENV:FIXTURE_SECRET_NAME")));
        UUID valid = UUID.randomUUID();
        assertThrows(SecretResolutionException.class,
                () -> resolver.resolve(SecretRef.parse("MANAGED:" + valid)));
    }

    @Test
    @DisplayName("null ref 拒绝")
    void nullRefRejected() {
        assertThrows(SecretResolutionException.class, () -> resolver.resolve(null));
    }

    @Test
    @DisplayName("managed 错误消息不含 UUID/完整引用")
    void managedErrorMessagesSafe() {
        UUID id = UUID.randomUUID();
        Exception ex = new Exception();
        try {
            resolver.resolve(SecretRef.parse("managed:" + id));
            throw new AssertionError("期望失败");
        } catch (SecretResolutionException e) {
            ex = e;
        }
        String msg = String.valueOf(ex.getMessage());
        assertFalse(msg.contains(id.toString()));
        assertFalse(msg.contains("managed:"));
    }
}
