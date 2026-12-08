package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SEC-01B.3 E 组：SecretConfigValueResolver 单值解析。
 * F 组（B.2 收口）持久化失败语义在 ManagedSecretStoreTest 补充。
 */
class SecretConfigValueResolverTest {

    private static final String FIXTURE_PLAINTEXT = "fixture-cookie-not-a-real-secret";

    private SecretConfigValueResolver resolver;
    private RecordingReferenceResolver referenceResolver;

    /** 记录 resolve 调用次数（验证不缓存）。 */
    static final class RecordingReferenceResolver implements SecretReferenceResolver {
        int calls;
        final SecretReferenceResolver delegate;

        RecordingReferenceResolver(SecretReferenceResolver delegate) {
            this.delegate = delegate;
        }

        @Override
        public ResolvedSecret resolve(com.unifiedmedia.cms.pipeline.core.SecretRef ref) {
            calls++;
            return delegate.resolve(ref);
        }
    }

    @BeforeEach
    void setUp() {
        referenceResolver = new RecordingReferenceResolver(new SecretReferenceResolver() {
            @Override
            public ResolvedSecret resolve(SecretRef ref) {
                // 不做真实解析，返回固定 fixture（调用契约测试）
                return ResolvedSecret.of("resolved-by-delegate".getBytes(), ResolvedSecret.Source.ENV);
            }
        });
        resolver = new SecretConfigValueResolver(referenceResolver);
    }

    // ---- A/B. null / 空白 ----

    @Test
    @DisplayName("null → empty")
    void nullGivesEmpty() {
        assertFalse(resolver.resolveSensitiveValue(null).isPresent());
    }

    @Test
    @DisplayName("空白 String → empty，不创建 managed secret，不调用 resolver")
    void blankStringGivesEmpty() {
        assertFalse(resolver.resolveSensitiveValue("").isPresent());
        assertFalse(resolver.resolveSensitiveValue("   ").isPresent());
        assertEquals(0, referenceResolver.calls);
    }

    // ---- C. 持久化明文拒绝 ----

    @Test
    @DisplayName("非空 String 明文 fail closed，不调用 resolver")
    void plaintextStringRejected() {
        SecretResolutionException ex = assertThrows(SecretResolutionException.class,
                () -> resolver.resolveSensitiveValue("fixture-cookie-not-a-real-secret"));
        assertFalse(ex.getMessage().contains("fixture-cookie"));
        assertEquals(0, referenceResolver.calls);
    }

    @Test
    @DisplayName("超长 String 同样按明文违规 fail closed")
    void oversizedPlaintextStringRejected() {
        String oversized = "界".repeat(128);
        SecretResolutionException ex = assertThrows(SecretResolutionException.class,
                () -> resolver.resolveSensitiveValue(oversized));
        assertFalse(ex.getMessage().contains("界"));
        assertEquals(0, referenceResolver.calls);
    }

    // ---- D. 引用 Map ----

    @Test
    @DisplayName("合法 env Map → 调用 Resolver")
    void legalEnvMapDelegates() {
        Map<String, Object> refMap = Map.of("$secretRef", "env:FIXTURE_SECRET_NAME");
        Optional<ResolvedSecret> out = resolver.resolveSensitiveValue(refMap);
        assertTrue(out.isPresent());
        assertEquals(1, referenceResolver.calls);
        out.get().close();
    }

    @Test
    @DisplayName("合法 managed Map → 调用 Resolver")
    void legalManagedMapDelegates() {
        Map<String, Object> refMap = Map.of("$secretRef",
                "managed:550e8400-e29b-41d4-a716-446655440000");
        Optional<ResolvedSecret> out = resolver.resolveSensitiveValue(refMap);
        assertTrue(out.isPresent());
        assertEquals(1, referenceResolver.calls);
        out.get().close();
    }

    @Test
    @DisplayName("畸形 $secretRef Map → fail closed")
    void malformedRefFailsClosed() {
        Map<String, Object> bad = Map.of("$secretRef", "no-colon");
        assertThrows(SecretResolutionException.class, () -> resolver.resolveSensitiveValue(bad));
        assertEquals(0, referenceResolver.calls);
    }

    @Test
    @DisplayName("带额外字段的伪引用 → fail closed")
    void extraFieldPseudoRefFails() {
        Map<String, Object> pseudo = new LinkedHashMap<>();
        pseudo.put("$secretRef", "env:X");
        pseudo.put("extra", "value");
        assertThrows(SecretResolutionException.class, () -> resolver.resolveSensitiveValue(pseudo));
    }

    // ---- F. 普通 Map / E. 其他类型 ----

    @Test
    @DisplayName("普通 Map（无 $secretRef）→ 拒绝，不递归搜索")
    void plainMapRejected() {
        Map<String, Object> plain = Map.of("cookie", "value", "nested", Map.of("$secretRef", "env:X"));
        assertThrows(SecretResolutionException.class, () -> resolver.resolveSensitiveValue(plain));
        assertEquals(0, referenceResolver.calls);
    }

    @Test
    @DisplayName("数字/数组 → 拒绝")
    void otherTypesRejected() {
        assertThrows(SecretResolutionException.class, () -> resolver.resolveSensitiveValue(42));
        assertThrows(SecretResolutionException.class, () -> resolver.resolveSensitiveValue(List.of("a")));
        assertThrows(SecretResolutionException.class, () -> resolver.resolveSensitiveValue(new Object()));
        assertThrows(SecretResolutionException.class, () -> resolver.resolveSensitiveValue(true));
    }

    // ---- 不修改原值 / 不缓存 ----

    @Test
    @DisplayName("不修改原 Map/String")
    void doesNotMutateInputs() {
        String plaintext = FIXTURE_PLAINTEXT;
        assertThrows(SecretResolutionException.class, () -> resolver.resolveSensitiveValue(plaintext));
        assertEquals(FIXTURE_PLAINTEXT, plaintext);

        Map<String, Object> refMap = new LinkedHashMap<>();
        refMap.put("$secretRef", "env:FIXTURE_SECRET_NAME");
        resolver.resolveSensitiveValue(refMap);
        assertEquals(1, refMap.size());
        assertEquals("env:FIXTURE_SECRET_NAME", refMap.get("$secretRef"));
    }

    @Test
    @DisplayName("不缓存解析结果（每次调用都走 resolver）")
    void noCaching() {
        Map<String, Object> refMap = Map.of("$secretRef", "env:FIXTURE_SECRET_NAME");
        resolver.resolveSensitiveValue(refMap);
        resolver.resolveSensitiveValue(refMap);
        resolver.resolveSensitiveValue(refMap);
        assertEquals(3, referenceResolver.calls);
    }

}
