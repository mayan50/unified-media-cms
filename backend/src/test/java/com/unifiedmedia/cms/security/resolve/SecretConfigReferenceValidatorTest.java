package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SEC-01C.4A.1：共享引用验证器（写入 + 只读审计共用的唯一判定来源）。
 * 全部使用虚构 fixture。
 */
class SecretConfigReferenceValidatorTest {

    private ManagedSecretStore store;
    private SecretConfigReferenceValidator validator;

    @BeforeEach
    void setUp() {
        store = mock(ManagedSecretStore.class);
        validator = new SecretConfigReferenceValidator(store);
    }

    @Test
    @DisplayName("合法 env 引用通过（不调用 store）")
    void validEnvRef() {
        var out = validator.validate(Map.of("$secretRef", "env:FIXTURE_VAR"));
        assertEquals("env", out.getScheme());
        verify(store, never()).exists(any());
    }

    @Test
    @DisplayName("合法且存在的 managed 引用通过（恰好一次 exists）")
    void validManagedRef() {
        UUID id = UUID.randomUUID();
        when(store.exists(id)).thenReturn(true);
        var out = validator.validate(Map.of("$secretRef", "managed:" + id));
        assertEquals("managed", out.getScheme());
        verify(store, times(1)).exists(id);
        verify(store, never()).resolve(any());
        verify(store, never()).create(any());
        verify(store, never()).replace(any(), any());
    }

    @Test
    @DisplayName("未支持 scheme（语法层合法）→ INVALID_SECRET_REFERENCE")
    void unsupportedScheme() {
        var ex = assertThrows(SecretConfigWriteException.class,
                () -> validator.validate(Map.of("$secretRef", "custom-scheme:value")));
        assertEquals(SecretConfigErrorCode.INVALID_SECRET_REFERENCE, ex.getErrorCode());
    }

    @Test
    @DisplayName("大写 ENV/MANAGED → INVALID_SECRET_REFERENCE")
    void uppercaseScheme() {
        assertEquals(SecretConfigErrorCode.INVALID_SECRET_REFERENCE,
                assertThrows(SecretConfigWriteException.class,
                        () -> validator.validate(Map.of("$secretRef", "ENV:COOKIE"))).getErrorCode());
        assertEquals(SecretConfigErrorCode.INVALID_SECRET_REFERENCE,
                assertThrows(SecretConfigWriteException.class,
                        () -> validator.validate(Map.of("$secretRef",
                                "MANAGED:" + UUID.randomUUID()))).getErrorCode());
    }

    @Test
    @DisplayName("非法 env 名称 → INVALID_SECRET_REFERENCE")
    void invalidEnvName() {
        for (String bad : new String[]{"INVALID-NAME", "HAS.SPACE", "A.B", "1ABC"}) {
            assertEquals(SecretConfigErrorCode.INVALID_SECRET_REFERENCE,
                    assertThrows(SecretConfigWriteException.class,
                            () -> validator.validate(Map.of("$secretRef", "env:" + bad))).getErrorCode(),
                    "env:" + bad);
        }
    }

    @Test
    @DisplayName("非规范 UUID（大写/缩写/额外内容）→ INVALID_SECRET_REFERENCE")
    void nonCanonicalUuid() {
        UUID valid = UUID.randomUUID();
        for (String bad : new String[]{
                valid.toString().toUpperCase(),
                valid.toString().substring(0, 8),
                valid + ":extra",
                " " + valid,
                "not-a-uuid"}) {
            assertEquals(SecretConfigErrorCode.INVALID_SECRET_REFERENCE,
                    assertThrows(SecretConfigWriteException.class,
                            () -> validator.validate(Map.of("$secretRef", "managed:" + bad))).getErrorCode(),
                    "managed:" + bad);
        }
    }

    @Test
    @DisplayName("畸形结构/额外字段 → INVALID_SECRET_REFERENCE")
    void malformedStructure() {
        assertEquals(SecretConfigErrorCode.INVALID_SECRET_REFERENCE,
                assertThrows(SecretConfigWriteException.class,
                        () -> validator.validate(Map.of("$secretRef", "no-colon"))).getErrorCode());
        assertEquals(SecretConfigErrorCode.INVALID_SECRET_REFERENCE,
                assertThrows(SecretConfigWriteException.class,
                        () -> validator.validate(Map.of("$secretRef", "env:OK", "extra", "v"))).getErrorCode());
        assertEquals(SecretConfigErrorCode.INVALID_SECRET_REFERENCE,
                assertThrows(SecretConfigWriteException.class,
                        () -> validator.validate(Map.of("$secretRef", ""))).getErrorCode());
    }

    @Test
    @DisplayName("managed 不存在 → MISSING_MANAGED_SECRET（精确分类）")
    void missingManagedSecret() {
        UUID id = UUID.randomUUID();
        when(store.exists(id)).thenReturn(false);
        var ex = assertThrows(SecretConfigWriteException.class,
                () -> validator.validate(Map.of("$secretRef", "managed:" + id)));
        assertEquals(SecretConfigErrorCode.MISSING_MANAGED_SECRET, ex.getErrorCode());
        // 异常消息不含 UUID
        assertTrue(!String.valueOf(ex.getMessage()).contains(id.toString()));
    }
}