package com.unifiedmedia.cms.pipeline.spi;
import java.util.*;

/** Host-owned search policy/budget/credentials; plugins receive only normalized evidence and safe statuses. */
public interface WebSearchCapability {
    record Provider(String id,String name,boolean configured) { }
    List<Provider> providers();
    record Context(UUID runId,UUID taskId,String purpose){
        public Context {if(runId==null||taskId==null||purpose==null||!purpose.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}"))throw new IllegalArgumentException("搜索能力缺少有效调用身份");}
    }
    record Result(String title,String url,String description,List<String> snippets,List<String> providerIds){
        public Result {snippets=List.copyOf(snippets);providerIds=List.copyOf(providerIds);}
        @Override public String toString(){return "WebSearchEvidence{content=***}";}
    }
    record Attempt(String providerId,String status,int results) { }
    record Outcome(List<Result> results,List<Attempt> attempts){public Outcome{results=List.copyOf(results);attempts=List.copyOf(attempts);}}
    @FunctionalInterface interface Cancellation {boolean cancelled();static Cancellation none(){return ()->false;}}
    Outcome search(String query,Context context,Cancellation cancellation);
}
