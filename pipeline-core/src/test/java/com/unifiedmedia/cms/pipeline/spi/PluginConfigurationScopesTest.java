package com.unifiedmedia.cms.pipeline.spi;

import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PluginConfigurationScopesTest {
    static class Node implements PluginConfigurationScopes {
        List<Scope> scopes=List.of(new Scope("common","通用",null,List.of(new Field("model","model",null))),new Scope("format","格式","common",List.of(new Field("model","formatModel","inheritModel"))));
        public List<Scope> configurationScopes(){return scopes;}
        public List<ConfigFieldDef> getGlobalConfigSchema(){return List.of(ConfigFieldDef.aiModel("model","模型"),ConfigFieldDef.aiModel("formatModel","模型"),ConfigFieldDef.toggle("inheritModel","继承",true));}
    }
    @Test void followsTheCurrentParentWithoutCopyingAndRestoresInheritance(){
        var node=new Node();assertDoesNotThrow(()->PluginConfigurationScopes.validate(node));
        var values=new HashMap<String,Object>();values.put("model","A");values.put("formatModel","B");
        assertEquals("model",PluginConfigurationScopes.valueKey(node.scopes,values,"format","model"));
        values.put("inheritModel",false);assertEquals("formatModel",PluginConfigurationScopes.valueKey(node.scopes,values,"format","model"));
        values.put("model","C");assertEquals("formatModel",PluginConfigurationScopes.valueKey(node.scopes,values,"format","model"));
        values.put("inheritModel",true);assertEquals("model",PluginConfigurationScopes.valueKey(node.scopes,values,"format","model"));
    }
    @Test void rejectsCyclesDuplicateScopesAndUnownedFields(){
        var node=new Node();node.scopes=List.of(new PluginConfigurationScopes.Scope("child","错误","child",List.of(new PluginConfigurationScopes.Field("model","model",null))));
        assertThrows(IllegalArgumentException.class,()->PluginConfigurationScopes.validate(node));
        node.scopes=List.of(new PluginConfigurationScopes.Scope("common","通用",null,List.of(new PluginConfigurationScopes.Field("model","unknown",null))));
        assertThrows(IllegalArgumentException.class,()->PluginConfigurationScopes.validate(node));
        node.scopes=List.of(new PluginConfigurationScopes.Scope("common","通用",null,List.of(new PluginConfigurationScopes.Field("model","model",null))),new PluginConfigurationScopes.Scope("common","重复",null,List.of(new PluginConfigurationScopes.Field("model","formatModel","inheritModel"))));
        assertThrows(IllegalArgumentException.class,()->PluginConfigurationScopes.validate(node));
    }
    @Test void rejectsMalformedRuntimeFlagsAndMissingScopes(){
        var node=new Node();assertThrows(IllegalArgumentException.class,()->PluginConfigurationScopes.valueKey(node.scopes,Map.of("inheritModel","false"),"format","model"));
        assertThrows(IllegalArgumentException.class,()->PluginConfigurationScopes.valueKey(node.scopes,Map.of(),"unknown","model"));
    }
    @Test void aDeclaredSpecialFieldBelongsOnlyToItsOwnScope(){
        var node=new Node(){@Override public List<ConfigFieldDef> getGlobalConfigSchema(){var fields=new ArrayList<>(super.getGlobalConfigSchema());fields.add(ConfigFieldDef.text("pattern","格式专属规则",""));return fields;}};
        node.scopes=List.of(node.scopes.get(0),new PluginConfigurationScopes.Scope("format","格式","common",List.of(new PluginConfigurationScopes.Field("model","formatModel","inheritModel"),new PluginConfigurationScopes.Field("pattern","pattern",null))));
        assertDoesNotThrow(()->PluginConfigurationScopes.validate(node));
        assertEquals("pattern",PluginConfigurationScopes.valueKey(node.scopes,Map.of(),"format","pattern"));
        assertThrows(IllegalArgumentException.class,()->PluginConfigurationScopes.valueKey(node.scopes,Map.of(),"common","pattern"));
    }
}
