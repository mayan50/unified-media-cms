package com.unifiedmedia.cms.pipeline.spi;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PluginConfigurationSpecTest {
    PluginConfigurationSpec spec(){return new PluginConfigurationSpec(List.of(ConfigFieldDef.url("endpoint","实例地址",""),ConfigFieldDef.secret("token","访问令牌"),ConfigFieldDef.multiSelect("fields","字段","summary",List.of("summary","tags"))),Set.of("endpoint"));}
    @Test void keylessRequiredAddressAndOptionalSecretAreIndependent(){
        var values=spec().values(Map.of("endpoint","http://localhost:8080/search"));
        assertDoesNotThrow(()->spec().validateRequired(values,Set.of()));assertEquals(List.of("summary"),values.get("fields"));assertFalse(values.containsKey("token"));
        assertThrows(IllegalArgumentException.class,()->spec().validateRequired(spec().values(Map.of()),Set.of("token")));
        assertThrows(UnsupportedOperationException.class,()->values.put("endpoint","changed"));
    }
    @Test void addressNeverContainsCredentialsOrQueryAndInvalidInputsAreNotEchoed(){
        for(String address:List.of("https://user:secret@example.org","https://example.org?q=private","https://example.org/#fragment","file:///tmp/private","http://host:0","http://host:99999")){
            var error=assertThrows(IllegalArgumentException.class,()->spec().values(Map.of("endpoint",address)));assertFalse(error.getMessage().contains(address));
        }
        assertThrows(IllegalArgumentException.class,()->spec().values(Map.of("token","private")));
        assertThrows(IllegalArgumentException.class,()->spec().values(Map.of("unknown",1)));
        assertThrows(IllegalArgumentException.class,()->spec().values(Map.of("fields",List.of("summary","summary"))));
    }
    @Test void declarationsRejectMissingRequiredUnknownTypesAndDuplicateKeys(){
        assertThrows(IllegalArgumentException.class,()->new PluginConfigurationSpec(List.of(),Set.of("missing")));
        assertThrows(IllegalArgumentException.class,()->new PluginConfigurationSpec(List.of(ConfigFieldDef.text("same","A",""),ConfigFieldDef.secret("same","B")),Set.of()));
        assertThrows(IllegalArgumentException.class,()->new PluginConfigurationSpec(List.of(new ConfigFieldDef("test","Test","arbitrary-type",null,null,null,false)),Set.of()));
    }
    @Test void callConfigurationClosesAndWipesBorrowedCredentials(){
        byte[] token="temporary".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var c=new PluginCallConfiguration(Map.of("endpoint","http://localhost"),Map.of("token",token));
        assertSame(token,c.secret("token"));assertFalse(c.toString().contains("temporary"));c.close();assertArrayEquals(new byte[token.length],token);
        assertThrows(IllegalStateException.class,()->c.secret("token"));c.close();
    }
}
