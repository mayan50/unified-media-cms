package com.unifiedmedia.cms.plugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.function.Function;

/** Manual and automatic sources inherit the same declared defaults/managed credentials. */
@Service @RequiredArgsConstructor
public class SourceSearchService {
    private final NodeDefaultSettingsService defaults;
    private final PipelineSecretResolver secrets;
    private final PluginRuntimeGate runtime;
    private final SearchProviderRegistry registry;
    public List<ScraperSearchResult> search(ScraperSearchProvider provider,ScraperSearchRequest request){
        return runtime.call(()->{requireCurrent(provider);return configured(provider.getConfigurationNodeTypeId(),configuration->{requireCookie(provider,configuration);return provider.searchConfigured(request,configuration);});});
    }
    public List<ScraperSearchResult> search(ScraperSearchProvider provider,ScraperSearchRequest request,String plugin,NodeDefaultSettingsController.ConfigurationUpdate draft){
        return runtime.call(()->{
            requireCurrent(provider);
            try(var configuration=defaults.borrowDraft(plugin,provider.getConfigurationNodeTypeId(),draft.values(),draft.cookieUpdate(),draft.secretUpdates())){
                requireCookie(provider,configuration);
                return provider.searchConfigured(request,configuration);
            }
        });
    }
    public void checkConfiguration(String type){configured(type,configuration->null);}
    public ScraperSearchProvider.CookieStatus checkConnectivity(ScraperSearchProvider provider){
        return runtime.call(()->{requireCurrent(provider);return configured(provider.getConfigurationNodeTypeId(),configuration->checkBorrowed(provider,configuration));});
    }
    public ScraperSearchProvider.CookieStatus checkConnectivity(ScraperSearchProvider provider,String plugin,NodeDefaultSettingsController.ConfigurationUpdate draft){
        return runtime.call(()->checkDraft(provider,plugin,draft));
    }
    private ScraperSearchProvider.CookieStatus checkDraft(ScraperSearchProvider provider,String plugin,NodeDefaultSettingsController.ConfigurationUpdate draft){
        requireCurrent(provider);
        try(var configuration=defaults.borrowDraft(plugin,provider.getConfigurationNodeTypeId(),draft.values(),draft.cookieUpdate(),draft.secretUpdates())){
            return checkBorrowed(provider,configuration);
        }
    }
    private void requireCurrent(ScraperSearchProvider provider){if(registry.getProvider(provider.getSource()).orElse(null)!=provider)throw new IllegalStateException("来源插件已更新，请重新搜索");}
    private static ScraperSearchProvider.CookieStatus checkBorrowed(ScraperSearchProvider provider,PluginCallConfiguration configuration){
        requireCookie(provider,configuration);
        var status=configuration.secret("cookie")==null?ScraperSearchProvider.CookieStatus.NOT_CONFIGURED:provider.checkConfiguredCookie(configuration);
        if(status==ScraperSearchProvider.CookieStatus.INVALID)return status;
        provider.checkConfiguredConnectivity(configuration);
        return status==null?ScraperSearchProvider.CookieStatus.UNKNOWN:status;
    }
    private static void requireCookie(ScraperSearchProvider provider,PluginCallConfiguration configuration){
        byte[] cookie=configuration.secret("cookie");if(provider.requiresCookie()&&(cookie==null||cookie.length==0))throw new MetadataSourceException(MetadataSourceException.Reason.AUTHENTICATION);
    }
    private <T>T configured(String type,Function<PluginCallConfiguration,T> operation){
        var values=new LinkedHashMap<String,Object>();var credentials=new LinkedHashMap<String,byte[]>();
        try{
            if(type!=null){
                var spec=defaults.specification(type);var config=defaults.effective(type,Map.of());
                for(var field:spec.fields()){
                    Object value=config.get(field.key());
                    if(!field.sensitive()){if(value!=null)values.put(field.key(),value);continue;}
                    try(var secret=secrets.resolveSensitiveValue(value).orElse(null)){
                        if(value!=null&&secret==null)throw new PipelineSecretResolutionException("来源凭据不可读取，请重新配置");
                        if(secret!=null){byte[] bytes=secret.copyBytes();if(bytes==null||bytes.length==0)throw new PipelineSecretResolutionException("来源凭据不可读取，请重新配置");credentials.put(field.key(),bytes);}
                    }
                }
                spec.validateRequired(values,credentials.keySet());
            }
            try(var configuration=new PluginCallConfiguration(values,credentials)){return operation.apply(configuration);}
        }finally{credentials.values().forEach(bytes->Arrays.fill(bytes,(byte)0));}
    }
}
