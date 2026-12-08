package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.SecretCipher;
import com.unifiedmedia.cms.security.SensitiveConfigSanitizer;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import com.unifiedmedia.cms.security.store.ManagedSecretStoreException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SecretConfigWriteServiceTest {

    private ManagedSecretStore store;
    private SecretConfigWriteService service;

    @BeforeEach
    void setUp() {
        store = mock(ManagedSecretStore.class);
        service = new SecretConfigWriteService(store,
                new SecretConfigReferenceValidator(store));
    }

    @Test
    @DisplayName("null 与空白表示未配置且不访问 Store")
    void absentValues() {
        assertNull(service.protectForPersistence(null));
        assertNull(service.protectForPersistence(""));
        assertNull(service.protectForPersistence("   "));
        verifyNoInteractions(store);
    }

    @Test
    @DisplayName("明文创建 managed 引用并清零传给 Store 的临时数组")
    void plaintextCreatesManagedReferenceAndClearsTemporaryBytes() {
        UUID id = UUID.randomUUID();
        AtomicReference<byte[]> observed = new AtomicReference<>();
        when(store.create(any(byte[].class))).thenAnswer(invocation -> {
            observed.set(invocation.getArgument(0));
            return SecretRef.parse("managed:" + id);
        });

        Object result = service.protectForPersistence("fixture-cookie-not-real");

        assertEquals(Map.of("$secretRef", "managed:" + id), result);
        assertNotNull(observed.get());
        assertArrayEquals(new byte[observed.get().length], observed.get());
        verify(store).create(any(byte[].class));
        verify(store, never()).replace(any(), any());
    }

    @Test
    @DisplayName("Store 创建失败不返回引用且仍清零临时数组")
    void createFailureClearsTemporaryBytes() {
        AtomicReference<byte[]> observed = new AtomicReference<>();
        when(store.create(any(byte[].class))).thenAnswer(invocation -> {
            observed.set(invocation.getArgument(0));
            throw new ManagedSecretStoreException("fixed-store-error");
        });
        assertThrows(SecretConfigWriteException.class,
                () -> service.protectForPersistence("fixture-write-failure"));
        assertArrayEquals(new byte[observed.get().length], observed.get());
    }

    @Test
    @DisplayName("展示遮罩不能被保存成真实密钥")
    void maskRejected() {
        assertThrows(SecretConfigWriteException.class,
                () -> service.protectForPersistence(SensitiveConfigSanitizer.MASK));
        verifyNoInteractions(store);
    }

    @Test
    @DisplayName("明文按 UTF-8 字节上限校验")
    void plaintextSizeLimit() {
        String boundary = "x".repeat(SecretCipher.MAX_PLAINTEXT_BYTES);
        when(store.create(any(byte[].class))).thenReturn(
                SecretRef.parse("managed:" + UUID.randomUUID()));
        assertNotNull(service.protectForPersistence(boundary));

        String oversized = "界".repeat(SecretCipher.MAX_PLAINTEXT_BYTES);
        assertThrows(SecretConfigWriteException.class,
                () -> service.protectForPersistence(oversized));
        verify(store, times(1)).create(any(byte[].class));
    }

    @Test
    @DisplayName("合法 env 引用保留副本，不读取环境变量或 Store")
    void validEnvReference() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("$secretRef", "env:JJWXC_COOKIE");
        Object output = service.protectForPersistence(input);
        assertEquals(input, output);
        assertNotSame(input, output);
        verifyNoInteractions(store);
    }

    @Test
    @DisplayName("非法 env 引用与大写 scheme 被拒绝")
    void invalidEnvReferences() {
        for (String ref : List.of("env:BAD-NAME", "env:BAD.NAME", "ENV:JJWXC_COOKIE")) {
            assertThrows(SecretConfigWriteException.class,
                    () -> service.protectForPersistence(Map.of("$secretRef", ref)));
        }
        verifyNoInteractions(store);
    }

    @Test
    @DisplayName("存在的 canonical managed 引用保留，只调用 exists")
    void existingManagedReference() {
        UUID id = UUID.randomUUID();
        when(store.exists(id)).thenReturn(true);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("$secretRef", "managed:" + id);
        Object output = service.protectForPersistence(input);
        assertEquals(input, output);
        assertNotSame(input, output);
        verify(store).exists(id);
        verify(store, never()).resolve(any());
        verify(store, never()).replace(any(), any());
        verify(store, never()).create(any());
    }

    @Test
    @DisplayName("不存在的 managed 引用被拒绝")
    void missingManagedReference() {
        UUID id = UUID.randomUUID();
        when(store.exists(id)).thenReturn(false);
        assertThrows(SecretConfigWriteException.class,
                () -> service.protectForPersistence(Map.of("$secretRef", "managed:" + id)));
    }

    @Test
    @DisplayName("managed 非规范 UUID 被拒绝且完整异常链不泄漏")
    void malformedManagedReferenceDoesNotLeak() {
        String marker = "bad-uuid-private-marker";
        SecretConfigWriteException ex = assertThrows(SecretConfigWriteException.class,
                () -> service.protectForPersistence(Map.of("$secretRef", "managed:" + marker)));
        assertCauseChainDoesNotContain(ex, marker);
        verifyNoInteractions(store);
    }

    @Test
    @DisplayName("不支持 scheme、畸形引用、普通 Map 和其他类型全部 fail closed")
    void invalidShapesRejected() {
        List<Object> invalid = List.of(
                Map.of("$secretRef", "custom-scheme:value"),
                Map.of("$secretRef", "no-colon"),
                Map.of("$secretRef", "env:X", "extra", "value"),
                Map.of("cookie", "value"),
                42,
                true,
                List.of("value"));
        for (Object value : invalid) {
            assertThrows(SecretConfigWriteException.class,
                    () -> service.protectForPersistence(value));
        }
    }

    @Test
    @DisplayName("事务传播为 REQUIRED，不独立提交")
    void transactionPropagationIsRequired() throws Exception {
        Method method = SecretConfigWriteService.class
                .getMethod("protectForPersistence", Object.class);
        assertEquals(Map.class, method.getReturnType());
        Transactional annotation = method.getAnnotation(Transactional.class);
        assertNotNull(annotation);
        assertEquals(Propagation.REQUIRED, annotation.propagation());
    }

    private static void assertCauseChainDoesNotContain(Throwable error, String marker) {
        Throwable cursor = error;
        while (cursor != null) {
            assertFalse(String.valueOf(cursor.getMessage()).contains(marker));
            cursor = cursor.getCause();
        }
    }
}
