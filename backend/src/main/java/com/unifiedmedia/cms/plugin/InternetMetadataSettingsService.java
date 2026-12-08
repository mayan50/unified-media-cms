package com.unifiedmedia.cms.plugin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.ai.AiCatalogService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@Service
public class InternetMetadataSettingsService {
    public enum Mode { SEQUENTIAL, ALL }
    public record Choice(String providerId,boolean enabled) { }
    public record ModelSelection(UUID serviceId,String modelKey) { }
    public record Configuration(int revision,UUID modelId,Mode mode,List<Choice> providers,ModelSelection modelSelection) {
        public Configuration(int revision,UUID modelId,Mode mode,List<Choice> providers){this(revision,modelId,mode,providers,null);}
    }
    public record Provider(String id,String name,boolean available,boolean keyConfigured,boolean configured) {
        public Provider(String id,String name,boolean available,boolean keyConfigured){this(id,name,available,keyConfigured,keyConfigured);}
    }
    public record View(Configuration configuration,List<Provider> providers) { }
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final WebSearchProviderRegistry registry;
    private final WebSearchSettingsService search;
    private final PluginService plugins;
    private final AiCatalogService models;
    public InternetMetadataSettingsService(JdbcTemplate jdbc,ObjectMapper mapper,WebSearchProviderRegistry registry,
            WebSearchSettingsService search,PluginService plugins,AiCatalogService models) {
        this.jdbc=jdbc;this.mapper=mapper;this.registry=registry;this.search=search;this.plugins=plugins;this.models=models;
    }
    public Configuration configuration() {
        return jdbc.queryForObject("SELECT s.*,m.service_id,m.model_key FROM internet_metadata_settings s LEFT JOIN ai_models m ON m.id=s.model_id WHERE singleton=TRUE",(rs,n)->{
            try { return new Configuration(rs.getInt("revision"),rs.getObject("model_id",UUID.class),Mode.valueOf(rs.getString("search_mode")),
                    List.copyOf(mapper.readValue(rs.getString("providers"),new TypeReference<List<Choice>>(){})),rs.getString("model_key")==null?null:new ModelSelection(rs.getObject("service_id",UUID.class),rs.getString("model_key"))); }
            catch(Exception invalid){throw new ResponseStatusException(HttpStatus.CONFLICT,"互联网资料补充配置无法读取，请重新加载");}
        });
    }
    public View view() {
        var current=configuration();var choices=new ArrayList<>(current.providers());
        var ids=new HashSet<String>();choices.forEach(c->ids.add(c.providerId()));
        registry.ids().stream().sorted().filter(id->!ids.contains(id)).forEach(id->choices.add(new Choice(id,false)));
        Map<String,String> names=new HashMap<>();plugins.listPlugins().forEach(p->{if(p.getName()!=null&&!p.getName().isBlank())names.put(p.getPluginId(),p.getName());});
        var providers=choices.stream().map(c->{boolean available=registry.ids().contains(c.providerId());
            return new Provider(c.providerId(),names.getOrDefault(c.providerId(),c.providerId()),available,
                    available&&search.view(c.providerId()).keyConfigured(),available&&search.view(c.providerId()).configured());}).toList();
        return new View(new Configuration(current.revision(),current.modelId(),current.mode(),List.copyOf(choices),current.modelSelection()),providers);
    }
    /** Validate the entire plan before issuing even the first paid request. */
    public List<Choice> validate(Mode mode,List<Choice> providers) {
        if(mode==null||providers==null||providers.size()>32)throw bad("请选择搜索方式及有效的搜索服务");
        var seen=new HashSet<String>();var saved=configuration().providers().stream().map(Choice::providerId).collect(java.util.stream.Collectors.toSet());
        for(var choice:providers) {
            if(choice==null||choice.providerId()==null||!choice.providerId().matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")||!seen.add(choice.providerId()))throw bad("搜索服务不能重复或为空");
            if(!registry.ids().contains(choice.providerId())&&!saved.contains(choice.providerId()))throw bad("搜索服务不存在，请刷新页面");
            if(choice.enabled()&&!registry.ids().contains(choice.providerId()))throw bad("已启用的搜索服务未加载，请先恢复或停用该服务");
            if(choice.enabled()&&!search.view(choice.providerId()).configured())throw bad("请先完成已启用搜索服务的配置");
        }
        return List.copyOf(providers);
    }
    @Transactional
    public View save(Configuration request) {
        if(request==null)throw bad("请填写配置");
        var choices=validate(request.mode(),request.providers());
        UUID modelId=request.modelId();
        if(request.modelSelection()!=null){
            var selection=request.modelSelection();
            UUID selected=models.ensureCatalogModel(selection.serviceId(),selection.modelKey());
            if(modelId!=null&&!modelId.equals(selected))throw bad("模型选择不一致，请重新选择");
            modelId=selected;
        }
        if(modelId!=null&&jdbc.query("SELECT id FROM ai_models WHERE id=? FOR SHARE",(rs,n)->rs.getObject(1,UUID.class),modelId).isEmpty())throw bad("所选模型已不存在，请重新选择");
        String json;try{json=mapper.writeValueAsString(choices);}catch(Exception invalid){throw bad("搜索服务配置无效");}
        if(jdbc.update("UPDATE internet_metadata_settings SET model_id=?,search_mode=?,providers=CAST(? AS jsonb),revision=revision+1 WHERE singleton=TRUE AND revision=?",modelId,request.mode().name(),json,request.revision())!=1)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"配置已被其他页面修改，请重新加载后再保存");
        return view();
    }
    private static ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
}
