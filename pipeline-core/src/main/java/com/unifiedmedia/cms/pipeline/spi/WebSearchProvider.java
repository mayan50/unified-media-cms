package com.unifiedmedia.cms.pipeline.spi;

import org.pf4j.ExtensionPoint;
import java.util.List;

/** Web discovery, NOT book metadata or a workflow node. Borrow credentials for one call only. */
public interface WebSearchProvider extends ExtensionPoint {
    String id();
    List<String> engines();
    default java.util.Map<String,String> engineLabels(){return java.util.Map.of();}
    default PluginConfigurationSpec configuration(){return new PluginConfigurationSpec(List.of(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.secret("apiKey","API Key")),java.util.Set.of("apiKey"));}
    /** Reference only, never an account balance; null means no suggested local cap. */
    default Integer defaultMonthlyRequestLimit() { return null; }
    default List<Result> search(Query query, byte[] apiKey){throw new UnsupportedOperationException("请实现搜索调用");}
    default List<Result> searchConfigured(Query query,PluginCallConfiguration configuration){return search(query,configuration.secret("apiKey"));}
    /** Checks may consume a search only when explicitly declared and confirmed by the caller. */
    default boolean supportsConnectionCheck() { return false; }
    default boolean connectionCheckConsumesSearch() { return false; }
    default AccountInfo checkConnection(byte[] apiKey) { throw new UnsupportedOperationException("连接检查不受支持"); }
    default AccountInfo checkConfiguredConnection(PluginCallConfiguration configuration){return checkConnection(configuration.secret("apiKey"));}
    /** Allowlisted account fields only: never include vendor API key, email or raw response. */
    record AccountInfo(Integer monthlyLimit, Integer remaining, Integer used, Integer hourlyLimit,
                       Integer hourlyUsed, String renewsAt) { }
    record Query(String text, String engine, int count) {
        public Query {
            if(text==null || text.isBlank() || text.length()>500 || text.chars().anyMatch(c->c<32||c==127))
                throw new IllegalArgumentException("查询须为1～500字符且不能含控制字符");
            if(count<1||count>10) throw new IllegalArgumentException("结果数量须为1～10");
        }
        @Override public String toString(){return "WebSearchQuery{content=***}";}
    }
    record Result(String title,String url,String description,List<String> snippets) {
        /** Description/extra snippets may be absent; the host normalizes bounded display fragments. */
        public Result { snippets=snippets==null?List.of():List.copyOf(snippets); }
        @Override public String toString(){return "WebSearchResult{content=***}";}
    }
}
