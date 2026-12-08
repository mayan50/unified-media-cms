package com.unifiedmedia.cms.pipeline.spi;

import org.junit.jupiter.api.Test;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class AiRequestBudgetTest {
    AiCapability.Model model(Integer context,Integer output){return new AiCapability.Model(new AiCapability.ModelRef(UUID.randomUUID(),"fixture"),"fixture","fixture",context,output,Set.of());}
    @Test void largeModelsShare32kWithoutExpandingEvidence(){
        for(int bytes:new int[]{7680,60*1024,64*1024}){
            var plan=AiRequestBudget.plan(model(1_000_000,128_000),bytes);
            assertEquals(32768,plan.outputTokens());assertEquals(bytes,plan.inputBytes());
        }
    }
    @Test void modelLimitsAndSmallUnknownContextsRemainBounded(){
        assertEquals(1024,AiRequestBudget.plan(model(8192,1024),65536).outputTokens());
        var small=AiRequestBudget.plan(model(4096,32768),65536);
        assertEquals(2048,small.outputTokens());assertEquals(2048,small.inputBytes());
        var unknown=AiRequestBudget.plan(model(null,null),65536);
        assertEquals(8192,unknown.outputTokens()+unknown.inputBytes());
        assertEquals(32768,AiRequestBudget.plan(model(1_000_000,null),100).outputTokens());
        assertEquals(32768,AiRequestBudget.plan(model(null,393216),65536).outputTokens());
        assertThrows(AiCapabilityException.class,()->AiRequestBudget.plan(model(1,1),100));
    }
}
