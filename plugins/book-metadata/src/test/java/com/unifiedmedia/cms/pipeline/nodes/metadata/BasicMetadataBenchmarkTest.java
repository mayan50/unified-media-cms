package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.BasicMetadataExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit opt-in quality measurement, not a claim that every synthetic case must pass. */
class BasicMetadataBenchmarkTest {
    @Test @EnabledIfSystemProperty(named="extraction.fixture",matches=".+")
    void measureFrozenSyntheticCasesWithoutChangingRulesToFitTheModel() throws Exception {
        var json=new ObjectMapper();
        var dataset=json.readTree(Path.of(System.getProperty("extraction.fixture")).toFile());
        var results=new ArrayList<Map<String,Object>>();
        int exact=0,fields=0,tp=0,fp=0,fn=0,absent=0,empty=0;
        for(var item:dataset.get("cases")) {
            var result=new TextBasicMetadataExtractor().extract(new BasicMetadataExtractor.Input(MediaFormat.TXT,item.get("name").asText(),item.get("header").asText(),Map.of()));
            var predicted=new LinkedHashMap<String,List<String>>();
            var expected=new LinkedHashMap<String,List<String>>();
            boolean all=true;
            for(String key:List.of("title","author")) {
                var raw=result.metadata().fields().get(key);
                var actual=raw==null||raw.value()==null?Set.<String>of():Set.of(raw.value().toString().strip().replaceAll("^[《「『]|[》」』]$","").strip());
                var wanted=new TreeSet<String>();item.get("expected").get(key).forEach(value->wanted.add(value.asText()));
                boolean same=actual.equals(wanted);all&=same;if(same)fields++;
                for(String value:actual)if(wanted.contains(value))tp++;else fp++;
                for(String value:wanted)if(!actual.contains(value))fn++;
                if(wanted.isEmpty()){absent++;if(actual.isEmpty())empty++;}
                predicted.put(key,actual.stream().sorted().toList());expected.put(key,List.copyOf(wanted));
            }
            if(all)exact++;
            results.add(Map.of("id",item.get("id").asText(),"predicted",predicted,"expected",expected,"exact",all));
        }
        assertEquals(136,results.size(),"Fixture version must be reviewed if samples change");
        var report=new LinkedHashMap<String,Object>();report.put("dataset",dataset.get("version").asText());report.put("cases",results.size());
        report.put("case_exact",exact);report.put("field_exact",fields);report.put("total_fields",results.size()*2);
        report.put("true_positive",tp);report.put("false_positive",fp);report.put("false_negative",fn);report.put("absent_fields",absent);report.put("correctly_empty",empty);report.put("rows",results);
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of(System.getProperty("extraction.output")).toFile(),report);
    }
}
