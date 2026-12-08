package com.unifiedmedia.cms.search.brave;

import com.unifiedmedia.cms.pipeline.spi.*;
import org.pf4j.Extension;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Extension
public final class BraveSearchProvider implements WebSearchProvider {
    private final WebSearchHttp.Transport transport;
    public BraveSearchProvider(){this(WebSearchHttp.transport());}
    public BraveSearchProvider(WebSearchHttp.Transport transport){this.transport=transport;}
    public String id(){return "brave-search";}
    public List<String> engines(){return List.of("brave");}
    public Integer defaultMonthlyRequestLimit(){return 1000;}
    public boolean supportsConnectionCheck(){return true;}
    public boolean connectionCheckConsumesSearch(){return true;}
    public AccountInfo checkConnection(byte[] apiKey){
        search(new Query("connection test","brave",1),apiKey);
        return null; // A successful search proves connectivity, not account balance.
    }
    public List<Result> search(Query query,byte[] apiKey){
        if(!engines().contains(query.engine()))throw new IllegalArgumentException("Brave插件只支持brave引擎");
        var uri=URI.create("https://api.search.brave.com/res/v1/web/search?q="+WebSearchHttp.encode(query.text())+"&count="+query.count()+"&spellcheck=false&extra_snippets=true");
        var json=transport.get(uri,Map.of("X-Subscription-Token",new String(apiKey,StandardCharsets.UTF_8)));
        if(!"search".equals(json.path("type").asText()))throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);
        if(!json.path("web").isMissingNode()&&!json.path("web").path("results").isArray())throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);
        var results=new ArrayList<Result>();
        for(var node:json.path("web").path("results")){
            var result=WebSearchHttp.result(node,"url","description");
            if(result!=null&&results.size()<query.count())results.add(result);
        }
        if(results.isEmpty()&&json.path("web").path("results").size()>0)
            throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);
        return List.copyOf(results);
    }
}
