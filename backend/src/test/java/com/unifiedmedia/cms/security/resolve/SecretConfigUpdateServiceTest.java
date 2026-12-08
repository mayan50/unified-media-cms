package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.security.SensitiveConfigSanitizer;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SecretConfigUpdateServiceTest {

    private ManagedSecretStore store;
    private SecretConfigWriteService service;

    @BeforeEach
    void setUp() {
        store = mock(ManagedSecretStore.class);
        service = new SecretConfigWriteService(store, new SecretConfigReferenceValidator(store));
    }

    @Test
    void keepPreservesAndValidatesExistingReferenceWithoutDecryptOrMutation() {
        UUID id = UUID.randomUUID();
        Map<String, Object> existing = Map.of("$secretRef", "managed:" + id);
        when(store.exists(id)).thenReturn(true);

        assertThat(service.protectForUpdate(existing, SecretFieldUpdate.keep()))
                .isEqualTo(existing)
                .isNotSameAs(existing);
        verify(store).exists(id);
        verify(store, never()).create(any());
        verify(store, never()).replace(any(), any());
        verify(store, never()).resolve(any());
    }

    @Test
    void clearRemovesReferenceWithoutDeletingManagedSecret() {
        Map<String, Object> existing = Map.of("$secretRef", "managed:" + UUID.randomUUID());

        assertThat(service.protectForUpdate(existing,
                new SecretFieldUpdate(SecretUpdateAction.CLEAR, null))).isNull();
        verifyNoInteractions(store);
    }

    @Test
    void managedReplaceReusesUuidAndClearsTemporaryBytes() {
        UUID id = UUID.randomUUID();
        AtomicReference<byte[]> observed = new AtomicReference<>();
        doAnswer(inv -> {
            observed.set(inv.getArgument(1));
            return null;
        }).when(store).replace(eq(id), any(byte[].class));

        Map<String, Object> existing = Map.of("$secretRef", "managed:" + id);
        Map<String, Object> result = service.protectForUpdate(existing,
                new SecretFieldUpdate(SecretUpdateAction.REPLACE, "fixture-secret-not-real"));

        assertThat(result).isEqualTo(existing);
        verify(store).replace(eq(id), any(byte[].class));
        verify(store, never()).create(any());
        assertThat(observed.get()).containsOnly((byte) 0);
    }

    @Test
    void envReplaceCreatesManagedReference() {
        UUID id = UUID.randomUUID();
        when(store.create(any(byte[].class))).thenReturn(SecretRef.parse("managed:" + id));

        Map<String, Object> result = service.protectForUpdate(
                Map.of("$secretRef", "env:EXAMPLE_API_KEY"),
                new SecretFieldUpdate(SecretUpdateAction.REPLACE, "fixture-secret-not-real"));

        assertThat(result).isEqualTo(Map.of("$secretRef", "managed:" + id));
        verify(store).create(any(byte[].class));
        verify(store, never()).replace(any(), any());
    }

    @Test
    void replaceWithoutExistingCreatesManagedReference() {
        UUID id = UUID.randomUUID();
        when(store.create(any(byte[].class))).thenReturn(SecretRef.parse("managed:" + id));

        assertThat(service.protectForUpdate(null,
                new SecretFieldUpdate(SecretUpdateAction.REPLACE, "fixture-secret-not-real")))
                .isEqualTo(Map.of("$secretRef", "managed:" + id));
    }

    @Test
    void invalidActionValueCombinationsAreRejected() {
        assertThatThrownBy(() -> service.protectForUpdate(null,
                new SecretFieldUpdate(SecretUpdateAction.KEEP, "value")))
                .isInstanceOf(SecretConfigWriteException.class);
        assertThatThrownBy(() -> service.protectForUpdate(null,
                new SecretFieldUpdate(SecretUpdateAction.CLEAR, "value")))
                .isInstanceOf(SecretConfigWriteException.class);
        assertThatThrownBy(() -> service.protectForUpdate(null,
                new SecretFieldUpdate(SecretUpdateAction.REPLACE, "")))
                .isInstanceOf(SecretConfigWriteException.class);
        assertThatThrownBy(() -> service.protectForUpdate(null,
                new SecretFieldUpdate(SecretUpdateAction.REPLACE, SensitiveConfigSanitizer.MASK)))
                .isInstanceOf(SecretConfigWriteException.class);
    }
}
