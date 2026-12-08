package com.unifiedmedia.cms.plugin;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternetEvidenceCacheTest {
    @Test void cacheHitDoesNotFetchAndDoesNotContainPlainQueryInKey() {
        var jdbc=mock(JdbcTemplate.class);
        when(jdbc.query(anyString(),any(RowMapper.class),any(Object[].class))).thenReturn(List.of("saved evidence"));
        var cache=new InternetEvidenceCache(jdbc);var calls=new AtomicInteger();
        String key=InternetEvidenceCache.key("private query");
        assertEquals(64,key.length());assertFalse(key.contains("query"));
        assertEquals("saved evidence",cache.readThrough(key,()->{calls.incrementAndGet();return "new";}));
        assertEquals(0,calls.get());
    }
    @Test void failuresAndEmptySearchAreNotCached() {
        var jdbc=mock(JdbcTemplate.class);
        when(jdbc.query(anyString(),any(RowMapper.class),any(Object[].class))).thenReturn(List.of());
        var cache=new InternetEvidenceCache(jdbc);
        assertThrows(IllegalStateException.class,()->cache.readThrough("a",()->{throw new IllegalStateException();}));
        assertEquals("[]",cache.readThrough("a",()->"[]"));
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
}
