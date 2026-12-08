package com.unifiedmedia.cms.pipeline.spi;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MetadataJsonCodecsTest {
    @Test void sharedApiDoesNotExposePluginLibraryTypes() {
        for(var method:MetadataJsonCodecs.class.getDeclaredMethods())
            for(var type:method.getParameterTypes())
                assertFalse(type.getName().startsWith("com.fasterxml."));
    }
    @Test void callerOwnedRoundTripAndEmptyCachePolicy() throws Exception {
        var codec=MetadataJsonCodecs.<String>nonEmptyList(value->String.join("|",value),
                json->json.isEmpty()?List.of():List.of(json.split("\\|")));
        assertEquals(List.of("甲","乙"),codec.decode(codec.encode(List.of("甲","乙"))));
        assertTrue(codec.cacheable(List.of("甲")));
        assertFalse(codec.cacheable(List.of()));
        assertFalse(codec.cacheable(null));
    }
}
