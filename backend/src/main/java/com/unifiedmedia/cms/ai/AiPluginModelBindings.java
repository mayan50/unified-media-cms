package com.unifiedmedia.cms.ai;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Schema-driven model references; no plugin-name branches in central AI management. */
@Service
public class AiPluginModelBindings {
    private final AiCatalogService catalog;
    private final JdbcTemplate jdbc;
    public AiPluginModelBindings(AiCatalogService catalog,JdbcTemplate jdbc){this.catalog=catalog;this.jdbc=jdbc;}
    @Transactional
    public void replace(String plugin,String type,List<ConfigFieldDef> fields,Map<String,Object> values){
        jdbc.update("DELETE FROM ai_plugin_model_bindings WHERE plugin_id=? AND node_type=?",plugin,type);
        for(var field:fields)if(field.type().equals("ai_model")&&values.get(field.key()) instanceof String value&&!value.isBlank()){
            var ref=AiCapability.ModelRef.parse(value);UUID model=catalog.ensureCatalogModel(ref.serviceId(),ref.modelKey());
            jdbc.update("INSERT INTO ai_plugin_model_bindings(plugin_id,node_type,field_key,model_id) VALUES (?,?,?,?)",plugin,type,field.key(),model);
        }
    }
}
