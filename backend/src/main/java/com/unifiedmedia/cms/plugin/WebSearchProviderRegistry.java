package com.unifiedmedia.cms.plugin;
import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class WebSearchProviderRegistry {
    record Entry(WebSearchProvider provider,String version) { }
    private volatile Map<String,Entry> providers=Map.of();
    public static void validate(WebSearchProvider provider){
        if(provider==null||provider.id()==null||!provider.id().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))throw new IllegalArgumentException("搜索插件标识无效");
        var engines=provider.engines();
        if(engines==null||engines.isEmpty())throw new IllegalArgumentException("搜索插件能力声明无效");
        java.util.Objects.requireNonNull(provider.configuration(),"搜索插件未声明配置");
        var labels=provider.engineLabels();
        if(labels==null||!engines.containsAll(labels.keySet())||labels.values().stream().anyMatch(s->s==null||s.isBlank()||s.length()>200))throw new IllegalArgumentException("搜索引擎名称声明无效");
        if(engines==null||engines.isEmpty()||engines.size()>32||new HashSet<>(engines).size()!=engines.size()
                ||engines.stream().anyMatch(e->e==null||!e.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))
                ||provider.defaultMonthlyRequestLimit()!=null&&provider.defaultMonthlyRequestLimit()<1
                ||provider.connectionCheckConsumesSearch()&&!provider.supportsConnectionCheck())throw new IllegalArgumentException("搜索插件能力声明无效");
    }
    /** In-process fixtures may have no manifest; PF4J production registration always supplies versions. */
    public void replaceAll(Collection<WebSearchProvider> values){
        replaceAll(values,Map.of());
    }
    /** Production registrations use versions from validated manifests, not a second provider declaration. */
    public void replaceAll(Collection<WebSearchProvider> values,Map<String,String> versions){
        var next=new LinkedHashMap<String,Entry>();
        for(var p:values){
            validate(p);String version=versions.get(p.id());
            if(versions.containsKey(p.id())&&(version==null||version.isBlank()||version.length()>200||version.chars().anyMatch(c->c<32||c==127)))
                throw new IllegalArgumentException("搜索插件版本声明无效");
            if(next.putIfAbsent(p.id(),new Entry(p,version))!=null)throw new IllegalArgumentException("互联网搜索插件标识重复");
        }
        if(!versions.isEmpty()&&!versions.keySet().equals(next.keySet()))throw new IllegalArgumentException("搜索插件版本归属不完整");
        providers=Map.copyOf(next);
    }
    Entry entry(String id){
        var p=providers.get(id);if(p==null)throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND,"搜索插件未加载");return p;
    }
    public WebSearchProvider require(String id){return entry(id).provider();}
    public Set<String> ids(){return Set.copyOf(providers.keySet());}
}
