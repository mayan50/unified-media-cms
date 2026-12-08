package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.core.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/** Preview a source with its current draft. Does not save settings or adopt metadata. */
@RestController @RequiredArgsConstructor
@RequestMapping("/api/plugins/{plugin}/nodes/{type}/configuration")
public class SourceConfigurationSearchController {
    private final SearchProviderRegistry registry;
    private final SourceSearchService sources;
    public record Search(Map<String,String> query,NodeDefaultSettingsController.ConfigurationUpdate configuration) {
        @Override public String toString(){return "SourcePreview[query=***,configuration=***]";}
    }
    @PostMapping("/search")
    public List<ScraperSearchResult> search(@PathVariable String plugin,@PathVariable String type,@RequestBody Search body){
        var matches=registry.getAllProviders().stream().filter(provider->type.equals(provider.getConfigurationNodeTypeId())).toList();
        if(matches.size()!=1)throw new IllegalArgumentException("该配置没有可用的搜索来源");
        var provider=matches.get(0);var query=body.query();
        if(query==null||query.isEmpty()||query.values().stream().allMatch(value->value==null||value.isBlank()))
            throw new IllegalArgumentException("请填写搜索条件");
        var declared=provider.getSearchFields();
        for(var entry:query.entrySet()){
            // B12 体检：externalId 沿用 ScrapeController.search 的标识直达语义，来源无需逐个声明该字段。
            if(!Set.of("title","author","query","year","externalId").contains(entry.getKey())
                    ||!"externalId".equals(entry.getKey())&&declared.stream().noneMatch(field->field.getKey().equals(entry.getKey())))
                throw new IllegalArgumentException("来源不支持该搜索条件");
            if(entry.getValue()==null||entry.getValue().length()>500||entry.getValue().chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("搜索条件不合法");
        }
        var identifier=query.get("externalId");
        var hasIdentifier=identifier!=null&&!identifier.isBlank();
        if(!hasIdentifier&&declared.stream().anyMatch(field->field.isRequired()&&query.getOrDefault(field.getKey(),"").isBlank()))
            throw new IllegalArgumentException("请填写必要的搜索条件");
        String title=query.get("title"),text=query.get("query"),author=query.get("author");
        if(hasIdentifier){
            // 与显式标识路径一致：编号即查询词，不做标题归一化猜测。
            title=null;text=identifier.strip();
        }else if(provider.getSupportedMediaTypes().stream().anyMatch("Book"::equalsIgnoreCase)){
            if(title!=null)title=TitleMatchUtil.cleanSearchQuery(title);
            if(text!=null)text=TitleMatchUtil.cleanSearchQuery(text);
        }
        Integer year=null;
        if(query.containsKey("year")&&!query.get("year").isBlank()){
            if(!query.get("year").matches("[0-9]{1,4}"))throw new IllegalArgumentException("年份不合法");
            year=Integer.valueOf(query.get("year"));
        }
        var request=ScraperSearchRequest.builder().title(title).query(text).author(author==null?null:author.strip()).year(year)
                .externalId(hasIdentifier?identifier.strip():null).build();
        var draft=body.configuration()==null?new NodeDefaultSettingsController.ConfigurationUpdate(null,null):body.configuration();
        return sources.search(provider,request,plugin,draft);
    }
}
