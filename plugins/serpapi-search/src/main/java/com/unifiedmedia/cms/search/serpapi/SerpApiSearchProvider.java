package com.unifiedmedia.cms.search.serpapi;

import com.unifiedmedia.cms.pipeline.spi.*;
import org.pf4j.Extension;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Extension
public final class SerpApiSearchProvider implements WebSearchProvider {
    private final WebSearchHttp.Transport transport;
    public SerpApiSearchProvider(){this(WebSearchHttp.transport());}
    public SerpApiSearchProvider(WebSearchHttp.Transport transport){this.transport=transport;}
    public String id(){return "serpapi-search";}
    public List<String> engines(){return List.of("google","baidu","bing");}
    public Map<String,String> engineLabels(){return Map.of("google","Google","baidu","百度","bing","Bing");}
    public Integer defaultMonthlyRequestLimit(){return 250;}
    public boolean supportsConnectionCheck(){return true;}
    public AccountInfo checkConnection(byte[] apiKey){
        var uri=URI.create("https://serpapi.com/account.json?api_key="+WebSearchHttp.encode(new String(apiKey,StandardCharsets.UTF_8)));
        var json=transport.get(uri,Map.of());
        checkError(json);
        if(!"Active".equalsIgnoreCase(json.path("account_status").asText()))
            throw new WebSearchException(WebSearchException.Code.AUTH);
        Integer remaining=number(json,"total_searches_left");
        String renewal=json.path("plan_renewal_date").asText("");
        if(!renewal.isEmpty())try{java.time.LocalDate.parse(renewal);}catch(java.time.format.DateTimeParseException e){renewal="";}
        return new AccountInfo(number(json,"searches_per_month"),remaining,number(json,"this_month_usage"),
            number(json,"account_rate_limit_per_hour"),number(json,"this_hour_searches"),renewal.isEmpty()?null:renewal);
    }
    private static Integer number(com.fasterxml.jackson.databind.JsonNode json,String field){
        var value=json.path(field);
        if(value.isMissingNode()||value.isNull())return null;
        if(!value.isIntegralNumber()||!value.canConvertToInt()||value.intValue()<0)
            return null;
        return value.intValue();
    }
    public List<Result> search(Query query,byte[] apiKey){
        if(!engines().contains(query.engine()))throw new IllegalArgumentException("不支持此搜索引擎");
        // SerpApi requires the credential in the query; never log/rethrow the request URL.
        String options=switch(query.engine()) {
            case "google" -> "&nfpr=1"+(query.text().codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN)?"&hl=zh-cn":"");
            case "baidu" -> "&rn="+query.count();
            default -> "";
        };
        var uri=URI.create("https://serpapi.com/search.json?engine="+query.engine()+"&q="+WebSearchHttp.encode(query.text())+options+"&api_key="+WebSearchHttp.encode(new String(apiKey,StandardCharsets.UTF_8)));
        var json=transport.get(uri,Map.of());
        checkError(json);
        if(!"Success".equals(json.path("search_metadata").path("status").asText()))throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);
        if(json.has("organic_results")&&!json.path("organic_results").isArray())throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);
        var results=new ArrayList<Result>();
        for(var node:json.path("organic_results")){
            var result=WebSearchHttp.result(node,"link","snippet");
            if(result!=null&&results.size()<query.count())results.add(result);
        }
        if(results.isEmpty()&&json.path("organic_results").size()>0)
            throw new WebSearchException(WebSearchException.Code.INVALID_RESPONSE);
        return List.copyOf(results);
    }
    private static void checkError(com.fasterxml.jackson.databind.JsonNode json){
        if(json.has("error")) {
            String error=json.path("error").asText("").toLowerCase(Locale.ROOT);
            var code=error.contains("invalid api key")||error.contains("invalid api_key") ? WebSearchException.Code.AUTH
                : error.contains("run out of searches")||error.contains("exceeded your monthly") ? WebSearchException.Code.QUOTA
                : error.contains("rate limit") ? WebSearchException.Code.RATE_LIMIT : WebSearchException.Code.INVALID_RESPONSE;
            throw new WebSearchException(code);
        }
    }
}
