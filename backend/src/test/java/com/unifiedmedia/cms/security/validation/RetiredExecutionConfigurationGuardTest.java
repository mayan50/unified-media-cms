package com.unifiedmedia.cms.security.validation;

import com.unifiedmedia.cms.security.store.ManagedSecretStoreException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetiredExecutionConfigurationGuardTest {
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final RetiredExecutionConfigurationGuard guard=new RetiredExecutionConfigurationGuard(jdbc);
    @Test void retiredConfigurationNeedsNoPluginCatalogOrSchema() {
        when(jdbc.queryForObject(anyString(),eq(Long.class))).thenReturn(0L);
        assertDoesNotThrow(()->guard.run(null));
        verify(jdbc).queryForObject(contains("compiled_plan_snapshot IS NOT NULL"),eq(Long.class));
        verifyNoMoreInteractions(jdbc);
    }
    @Test void reintroducedConfigurationFailsClosedWithoutMutationOrDisclosure() {
        when(jdbc.queryForObject(anyString(),eq(Long.class))).thenReturn(1L);
        assertThrows(ManagedSecretStoreException.class,()->guard.run(null));
        verify(jdbc).queryForObject(anyString(),eq(Long.class));verifyNoMoreInteractions(jdbc);
    }
    @Test void failedOrMissingReadCannotPassAsEmpty() {
        when(jdbc.queryForObject(anyString(),eq(Long.class))).thenReturn(null);
        assertThrows(ManagedSecretStoreException.class,()->guard.run(null));
        when(jdbc.queryForObject(anyString(),eq(Long.class))).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("private database details"));
        var failure=assertThrows(ManagedSecretStoreException.class,()->guard.run(null));
        assertFalse(failure.getMessage().contains("private database details"));
    }
}
