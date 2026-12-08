package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WebSearchProviderRegistryTest {
    WebSearchProvider provider(String id,List<String> engines){return new WebSearchProvider(){
        public String id(){return id;}
        public List<String> engines(){return engines;}
        public Integer defaultMonthlyRequestLimit(){return 37;}
        public List<Result> search(Query query,byte[] key){return List.of();}
    };}
    @Test void arbitraryProviderIsAcceptedAndFailedReplacementPreservesRegistry(){
        var registry=new WebSearchProviderRegistry();var third=provider("third-provider",List.of("custom-engine"));
        registry.replaceAll(List.of(third));assertSame(third,registry.require("third-provider"));assertEquals(37,registry.require("third-provider").defaultMonthlyRequestLimit());
        assertThrows(IllegalArgumentException.class,()->registry.replaceAll(List.of(provider("third-provider",List.of("a")),provider("third-provider",List.of("b")))));
        assertSame(third,registry.require("third-provider"));
        assertThrows(IllegalArgumentException.class,()->registry.replaceAll(List.of(provider("invalid/id",List.of("a")))));
        assertSame(third,registry.require("third-provider"));
    }
    @Test void invalidCapabilitiesAreRejectedBeforePublication(){
        assertThrows(IllegalArgumentException.class,()->WebSearchProviderRegistry.validate(provider("fixture",null)));
        for(var engines:List.of(List.<String>of(),List.of("same","same"),List.of("invalid engine")))
            assertThrows(IllegalArgumentException.class,()->WebSearchProviderRegistry.validate(provider("fixture",engines)));
        var invalid=new WebSearchProvider(){
            public String id(){return "fixture";}public List<String> engines(){return List.of("engine");}
            public boolean connectionCheckConsumesSearch(){return true;}
            public List<Result> search(Query query,byte[] key){return List.of();}
        };
        assertThrows(IllegalArgumentException.class,()->WebSearchProviderRegistry.validate(invalid));
    }
    @Test void versionsPublishWithTheirProvidersAndFailedPublicationKeepsTheOldPair(){
        var registry=new WebSearchProviderRegistry();var p=provider("fixture",List.of("engine"));
        registry.replaceAll(List.of(p),java.util.Map.of("fixture","1.2.3"));
        assertSame(p,registry.entry("fixture").provider());assertEquals("1.2.3",registry.entry("fixture").version());
        assertThrows(IllegalArgumentException.class,()->registry.replaceAll(List.of(p),java.util.Map.of("wrong-owner","2")));
        assertThrows(IllegalArgumentException.class,()->registry.replaceAll(List.of(p),java.util.Map.of("fixture"," ")));
        assertEquals("1.2.3",registry.entry("fixture").version());
    }
}
