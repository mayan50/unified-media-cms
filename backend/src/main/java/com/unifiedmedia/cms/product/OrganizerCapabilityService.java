package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.plugin.SourceSearchService;
import com.unifiedmedia.cms.service.SettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.List;

/** Configuration readiness is not a cached connectivity verdict. Every read checks current settings. */
@Service
@RequiredArgsConstructor
public class OrganizerCapabilityService {
    private final SettingsService settings;
    private final SourceSearchService sources;
    private final com.unifiedmedia.cms.plugin.NodeDefaultSettingsService defaults;
    private final OrganizerSourceRegistry sourceRegistry;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.unifiedmedia.cms.ai.AiCapabilityService ai;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.unifiedmedia.cms.plugin.WebSearchCapabilityService webSearch;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.unifiedmedia.cms.content.cover.CoverBackgroundService backgrounds;

    public void validateImageConfiguration(String type,java.util.Map<String,Object> configuration){
        var extension=sourceRegistry.extensions().stream().filter(item->item.nodeType().equals(type)&&item.image()).findFirst();
        if(extension.isPresent()){
            var image=(com.unifiedmedia.cms.organizer.spi.BookImagePlugin)extension.get().implementation();
            var parameters=new java.util.LinkedHashMap<String,Object>();
            for(var field:image.settings().schema().fields())if(configuration.containsKey(field.key()))parameters.put(field.key(),configuration.get(field.key()));
            image.validateConfiguration(parameters);
            String background=java.util.Objects.toString(parameters.get("coverBackgroundId"),"");
            if(!background.isBlank()&&backgrounds!=null)backgrounds.require(com.unifiedmedia.cms.content.cover.CoverStyleSettings.background(background));
        }
    }

    public enum State { NOT_INSTALLED, NOT_CONFIGURED, CONFIGURATION_ERROR, READY_UNCHECKED }
    public record Capability(String id, boolean installed, boolean configured, State state, String reason,
                             String name, String pluginId, String nodeType, boolean enabledByDefault,
                             String group,String description,List<String> requirements,String configurationEditor,String category) {
        public Capability(String id,boolean installed,boolean configured,State state,String reason,String name,String pluginId,String nodeType,boolean enabledByDefault,
                          String group,String description,List<String> requirements,String configurationEditor){
            this(id,installed,configured,state,reason,name,pluginId,nodeType,enabledByDefault,group,description,requirements,configurationEditor,null);
        }
        public Capability(String id,boolean installed,boolean configured,State state,String reason,String name,String pluginId,String nodeType,boolean enabledByDefault){
            this(id,installed,configured,state,reason,name,pluginId,nodeType,enabledByDefault,"metadata","",List.of(),null,null);
        }
        public Capability(String id,boolean installed,boolean configured,State state,String reason,String name,String pluginId,String nodeType,boolean enabledByDefault,String category){
            this(id,installed,configured,state,reason,name,pluginId,nodeType,enabledByDefault,"metadata","",List.of(),null,category);
        }
    }

    private Capability extension(OrganizerSourceRegistry.Extension extension){
        State state=State.READY_UNCHECKED;String reason="配置可用，将按插件条件执行";
        try{
            var config=defaults.effective(extension.nodeType(),java.util.Map.of());
            for(var field:extension.implementation().settings().schema().fields())if(field.type().equals("ai_model")){
                if(!(config.get(field.key()) instanceof String ref)||ref.isBlank()){state=State.NOT_CONFIGURED;reason="请先选择模型";break;}
                if(ai==null)throw new IllegalStateException();
                ai.freeze(com.unifiedmedia.cms.pipeline.spi.AiCapability.ModelRef.parse(ref));
            }
            if(state==State.READY_UNCHECKED)extension.implementation().validateConfiguration(config);
            if(state==State.READY_UNCHECKED)validateImageConfiguration(extension.nodeType(),config);
            if(state==State.READY_UNCHECKED&&extension.implementation().declaration().requirements().contains(com.unifiedmedia.cms.organizer.spi.BookExtension.Requirement.WEB_SEARCH)){if(webSearch==null)throw new IllegalStateException();webSearch.checkConfiguration();}
        }catch(IllegalArgumentException invalid){state=State.NOT_CONFIGURED;reason="请先完成插件配置";}
        catch(RuntimeException invalid){state=State.CONFIGURATION_ERROR;reason="插件配置不可用，请检查插件及依赖服务";}
        return new Capability(extension.id(),true,state==State.READY_UNCHECKED,state,reason,extension.name(),extension.pluginId(),extension.nodeType(),false,
                "enrichment",extension.description(),extension.implementation().declaration().requirements().stream().map(Enum::name).sorted().toList(),
                extension.implementation().configurationEditor());
    }

    public List<Capability> current() {
        var result=new java.util.ArrayList<Capability>();
        sourceRegistry.identities().forEach(extraction->{
            String owner=extraction.pluginId(),configurationId=extraction.settings().id();
            State state=State.READY_UNCHECKED;String reason="基础提取可用；AI仅作可选辅助";
            try{
                var frozen=defaults.freezeBook(configurationId,java.util.Map.of());
                if(!owner.equals(frozen.pluginId())||!extraction.version().equals(frozen.version()))throw new IllegalStateException();
                var config=frozen.values();
                try{
                    for(var field:extraction.settings().schema().fields()) {
                        if(!"ai_model".equals(field.type()))continue;
                        var ref=java.util.Objects.toString(config.get(field.key()),"");
                        if(ref.isBlank())continue;
                        if(ai==null)throw new IllegalStateException();
                        ai.freeze(com.unifiedmedia.cms.pipeline.spi.AiCapability.ModelRef.parse(ref));
                    }}catch(RuntimeException unavailable){reason="AI辅助不可用，仍使用原有方式提取基础信息";}
            }catch(RuntimeException invalid){state=State.CONFIGURATION_ERROR;reason="基础信息提取配置不可读取，请重新配置";}
            result.add(new Capability("extraction."+owner+"."+configurationId,true,state==State.READY_UNCHECKED,state,reason,
                    "基础信息提取",owner,configurationId,true,"extraction","读取文件资料并识别作品名称、作者；可选模型辅助补充",List.of(),null));
        });
        sourceRegistry.extensions().forEach(extension->result.add(extension(extension)));
        sourceRegistry.current().forEach(source -> result.add(check(source.capabilityId(), source)));
        return List.copyOf(result);
    }

    public Capability check(String id) {
        var source=sourceRegistry.current().stream().filter(s->s.capabilityId().equals(id)).findFirst().orElse(null);
        if(source==null && sourceRegistry.extensions().stream().noneMatch(item->item.id().equals(id))) throw new IllegalArgumentException("不支持的整理能力");
        return check(id,source);
    }
    public Capability check(String id, OrganizerSourceRegistry.Source source) {
        var extension=sourceRegistry.extensions().stream().filter(item->item.id().equals(id)).findFirst();
        if(extension.isPresent())return extension(extension.get());
        String type=source==null?"":source.nodeType();
        String name=source==null?"AI 内容分析":source.name(), plugin=source==null?"":source.pluginId();
        boolean enabled=source==null||source.enabledByDefault();
        if(source==null)throw new IllegalArgumentException("整理扩展未安装");
        if(sourceRegistry.current().stream().noneMatch(source::equals))
            return new Capability(id,false,false,State.NOT_INSTALLED,"插件未安装，本次不会使用",name,plugin,type,enabled,source.category());
        try {
            defaults.effective(type,java.util.Map.of());
            sources.checkConfiguration(type);
            return new Capability(id,true,true,State.READY_UNCHECKED,"配置检查通过，尚未检查来源可用性",name,plugin,type,enabled,source.category());
        } catch(RuntimeException invalid) {
            // Never echo exception messages or references across this boundary.
            return new Capability(id,true,false,State.CONFIGURATION_ERROR,"配置不可读取，请检查插件配置及主密钥",name,plugin,type,enabled,source.category());
        }
    }
}
