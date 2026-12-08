package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.net.URI;
import java.util.*;

/** Composes providers without coupling their implementations or bypassing credential/budget guards. */
@Service
public class InternetSearchService {
    public record Attempt(String providerId,String status,int results) { }
    public record Result(String title,String url,String description,List<String> snippets,List<String> providerIds) {
        public Result {snippets=List.copyOf(snippets);providerIds=List.copyOf(providerIds);}
        @Override public String toString(){return "InternetSearchResult{content=***}";}
    }
    public record Outcome(List<Result> results,List<Attempt> attempts) {
        public Outcome {results=List.copyOf(results);attempts=List.copyOf(attempts);}
    }
    private final InternetMetadataSettingsService settings;
    private final WebSearchSettingsService search;
    public InternetSearchService(InternetMetadataSettingsService settings,WebSearchSettingsService search){this.settings=settings;this.search=search;}
    public Outcome search(String text,InternetMetadataSettingsService.Mode mode,List<InternetMetadataSettingsService.Choice> choices) {
        return search(text,mode,choices,null);
    }
    public Outcome search(String text,InternetMetadataSettingsService.Mode mode,List<InternetMetadataSettingsService.Choice> choices,Map<String,WebSearchSettingsService.Frozen> frozen) {
        return search(text,mode,choices,frozen,()->false);
    }
    public Outcome search(String text,InternetMetadataSettingsService.Mode mode,List<InternetMetadataSettingsService.Choice> choices,Map<String,WebSearchSettingsService.Frozen> frozen,java.util.function.BooleanSupplier cancelled) {
        checkCancellation(cancelled);
        // Core query validation is shared with the provider boundary; never spend before validating input.
        new WebSearchProvider.Query(text,"validation",10);
        var selected=(frozen==null?settings.validate(mode,choices):choices).stream().filter(InternetMetadataSettingsService.Choice::enabled).toList();
        if(selected.isEmpty())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请先启用至少一个搜索服务");
        // A changed dependency invalidates the frozen plan before any account is contacted.
        if(frozen!=null)validateFrozen(selected,frozen);
        var configs=new LinkedHashMap<String,WebSearchSettingsService.View>();
        selected.forEach(c->configs.put(c.providerId(),frozen==null?search.view(c.providerId()):Objects.requireNonNull(frozen.get(c.providerId())).config()));
        var merged=new LinkedHashMap<String,Result>();var attempts=new ArrayList<Attempt>();
        for(var choice:selected) {
            checkCancellation(cancelled);
            String id=choice.providerId(),status;int count=0;
            try {
                var raw=frozen==null?search.searchConfigured(id,text,configs.get(id)):search.searchFrozen(id,text,frozen.get(id));
                checkCancellation(cancelled);
                if(raw==null)throw new WebSearchFailure(com.unifiedmedia.cms.pipeline.spi.WebSearchException.Code.INVALID_RESPONSE);
                for(var item:raw) {String url=canonical(item.url());if(url==null)continue;count++;
                    var previous=merged.get(url);var snippets=new LinkedHashSet<String>();var providers=new LinkedHashSet<String>();
                    if(previous!=null){snippets.addAll(previous.snippets());providers.addAll(previous.providerIds());}
                    if(item.description()!=null&&!item.description().isBlank())snippets.add(item.description());
                    snippets.addAll(item.snippets());providers.add(id);
                    merged.put(url,new Result(previous==null?item.title():previous.title(),url,previous==null?item.description():previous.description(),List.copyOf(snippets),List.copyOf(providers)));
                }
                status=count>0?"FOUND":"EMPTY";
            } catch(WebSearchBudgetFailure failure) {
                status=failure.kind()==WebSearchBudgetFailure.Kind.MONTHLY?"LOCAL_LIMIT":"RATE_LIMIT";
            } catch(WebSearchFailure failure) {
                status=failure.code().substring("WEB_SEARCH_".length());
            } catch(ResponseStatusException failure) {
                // Configuration/credential failures are not a reason to consume another account.
                status="CONFIGURATION";
            }
            attempts.add(new Attempt(id,status,count));
            checkCancellation(cancelled);
            if(mode==InternetMetadataSettingsService.Mode.SEQUENTIAL && !Set.of("EMPTY","QUOTA","LOCAL_LIMIT").contains(status))break;
        }
        return new Outcome(List.copyOf(merged.values()),List.copyOf(attempts));
    }
    private static void checkCancellation(java.util.function.BooleanSupplier cancelled){
        if(Thread.currentThread().isInterrupted()||cancelled.getAsBoolean())throw new com.unifiedmedia.cms.pipeline.spi.WebSearchCapabilityException(com.unifiedmedia.cms.pipeline.spi.WebSearchCapabilityException.Code.CANCELLED);
    }
    void validateFrozen(List<InternetMetadataSettingsService.Choice> choices,Map<String,WebSearchSettingsService.Frozen> frozen){
        choices.stream().filter(InternetMetadataSettingsService.Choice::enabled)
                .forEach(c->search.validateFrozen(c.providerId(),Objects.requireNonNull(frozen.get(c.providerId()))));
    }
    static String canonical(String value) {
        try {if(value==null||value.length()>4096||value.chars().anyMatch(c->c<=32||c==127))return null;
            var uri=URI.create(value);if(!Set.of("http","https").contains(uri.getScheme())||uri.getHost()==null||uri.getRawUserInfo()!=null||uri.getPort()==0||uri.getPort()>65535)return null;
            // Keep the path and query: they may identify distinct works. Only fragments are irrelevant.
            String url=uri.toASCIIString();int fragment=url.indexOf('#');return fragment<0?url:url.substring(0,fragment);
        }catch(Exception invalid){return null;}
    }
}
