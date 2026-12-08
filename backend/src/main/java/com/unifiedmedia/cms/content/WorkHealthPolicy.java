package com.unifiedmedia.cms.content;

import java.util.*;

/** Product-level minimum, not a score for optional resources or metadata richness. */
public final class WorkHealthPolicy {
    private WorkHealthPolicy(){}
    public record Outcome(String state,String message,boolean cleanupEligible,boolean pending){
        public Outcome(String state,String message,boolean cleanupEligible){this(state,message,cleanupEligible,false);}
    }
    public static Outcome book(List<String> coreStates,String coverState,boolean hasTitle,
                               boolean recoveryExhausted,boolean recoveryPending) {
        if(coreStates.contains("AVAILABLE")) {
            if(!hasTitle)return new Outcome("INCOMPLETE","缺少作品名称，内容仍可使用",false);
            if(Set.of("MISSING","CORRUPT").contains(coverState))
                return new Outcome("INCOMPLETE","封面待补全，正文可正常使用",false);
            if(!"AVAILABLE".equals(coverState))return new Outcome("UNCONFIRMED","正文可用，封面暂无法确认",false);
            return new Outcome("NORMAL","",false);
        }
        if(coreStates.stream().anyMatch(s->!Set.of("MISSING","CORRUPT").contains(s)))
            return new Outcome("UNCONFIRMED","暂时无法读取内容，请检查存储连接或权限",false);
        if(recoveryPending)return new Outcome("UNUSABLE","核心内容不可用，正在尝试恢复",false);
        return new Outcome("UNUSABLE",recoveryExhausted?"核心内容不可用，未找到可恢复来源":"核心内容不可用，恢复来源仍需确认",recoveryExhausted);
    }
}
