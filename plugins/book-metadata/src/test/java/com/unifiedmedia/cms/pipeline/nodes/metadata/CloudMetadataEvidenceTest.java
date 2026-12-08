package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.fasterxml.jackson.databind.*;
import com.unifiedmedia.cms.pipeline.core.BookTaxonomy;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Opt-in postconditions for real local-code and recorded real-AI executions.
 * The corpus stays outside Git. Missing evidence is skipped, never counted as correct.
 * This is an intentionally red baseline before product changes, not mocked AI validation.
 */
@EnabledIfEnvironmentVariable(named="CMS_CLOUD_COMPARISON",matches=".+")
class CloudMetadataEvidenceTest {
    private final ObjectMapper json=new ObjectMapper();
    static String normalized(String text){return Normalizer.normalize(text,Normalizer.Form.NFKC).strip().replaceAll("^《|》$","");}
    @TestFactory Stream<DynamicTest> explicitIdentityPostconditions()throws Exception{
        var quality=json.readTree(getClass().getResourceAsStream("/cloud-metadata-quality-cases.json"));
        var coverage=new ArrayList<Map<String,Object>>();
        try(var files=Files.list(Path.of(System.getenv("CMS_CLOUD_COMPARISON")).resolve("rows"))){
            var tests=new ArrayList<DynamicTest>();
            for(var file:files.filter(p->p.toString().endsWith(".json")).sorted().toList()){
                var row=json.readTree(file.toFile());String name=row.path("name").asText();
                var expected=new LinkedHashMap<String,String>();
                for(var header:row.path("explicitHeaders")){
                    var pair=Pattern.compile("(?U)《([^》]+)》\\s*作者\\s*[:：]\\s*([^\\s（(【\\[]+)").matcher(header.asText());
                    if(pair.find()){expected.putIfAbsent("title",pair.group(1));expected.putIfAbsent("author",pair.group(2));}
                    var author=Pattern.compile("(?U)^[\\s\\uFEFF]*作者\\s*[:：]\\s*([^\\s（(【\\[]+)").matcher(header.asText());
                    if(author.find())expected.putIfAbsent("author",author.group(1));
                }
                // Human-reviewed expectations from the user's reported cases and original headers.
                if(name.contains("再试一次")){expected.put("title","再试一次");expected.put("author","林光曦");}
                if(name.contains("狂龙诛神")){expected.put("title","狂龙诛神");expected.put("author","万丈寒冰");}
                if(name.contains("19班爆笑录")){expected.put("title","19班爆笑录");expected.put("author","魅宠小巫");}
                if(name.contains("捧在心尖上的病美人")){expected.put("title","捧在心尖上的病美人");expected.put("author","婻书");}
                if(name.contains("新建 文本文档 (8)")){expected.put("title","");expected.put("author","银色眼眸");}
                if(name.contains("新建 文本文档 (6)")){expected.put("title","");expected.put("author","");}
                if(name.contains("冰蓝整理书源"))expected.put("author","");
                for(String column:List.of("code","ai","adopted")){
                    // Extra local-original checks are not claims about evidence supplied to the AI.
                    var manual=column.equals("ai")?json.createObjectNode():quality.path(name);
                    var checkedFields=new LinkedHashSet<>(expected.keySet());
                    manual.fieldNames().forEachRemaining(checkedFields::add);
                    coverage.add(Map.of("number",row.path("number").asInt(),"column",column,"fields",List.copyOf(checkedFields)));
                    tests.add(DynamicTest.dynamicTest(row.path("number").asText()+"/"+column+" ["+String.join(",",checkedFields)+"]",()->{
                        assumeTrue(row.path("readStatus").asText().equals("OK"),"No readable TXT document");
                        assumeTrue(!column.equals("ai")&&!column.equals("adopted")||row.path("aiStatus").asText().equals("OK"),"No completed real model result");
                        assumeTrue(!checkedFields.isEmpty(),"No independently labelled identity; requires review");
                        var checks=new ArrayList<org.junit.jupiter.api.function.Executable>();
                        expected.entrySet().stream().filter(field->!manual.has(field.getKey())).forEach(field->checks.add(()->{
                            String actual=normalized(row.path(column).path(field.getKey()).asText()),wanted=normalized(field.getValue());
                            if(field.getKey().equals("title")&&wanted.contains("/"))
                                assertTrue(wanted.equals(actual)||Arrays.stream(wanted.split("/")).anyMatch(actual::equals),"title alias expected <"+wanted+"> but was <"+actual+">");
                            else if(field.getKey().equals("title") && row.path(column).path("aliases").isArray()
                                    && java.util.stream.StreamSupport.stream(row.path(column).path("aliases").spliterator(),false)
                                        .map(alias->normalized(alias.asText())).anyMatch(wanted::equals))
                                assertFalse(actual.isBlank(),"An alias requires a primary title");
                            else assertEquals(wanted,actual,field.getKey());
                        }));
                        manual.fields().forEachRemaining(field->checks.add(()->{
                            var actual=row.path(column).path(field.getKey());
                            if(field.getValue().isNull())assertTrue(actual.isMissingNode()||actual.isNull(),field.getKey()+" must not be inferred from this note");
                            else if(Set.of("categories","tags").contains(field.getKey())&&actual.isArray()) {
                                var wantedWords=json.convertValue(field.getValue(),new com.fasterxml.jackson.core.type.TypeReference<List<String>>(){});
                                var actualWords=json.convertValue(actual,new com.fasterxml.jackson.core.type.TypeReference<List<String>>(){});
                                assertEquals(BookTaxonomy.normalize(wantedWords,List.of(),false),BookTaxonomy.normalize(actualWords,List.of(),false),field.getKey());
                            } else assertEquals(field.getValue(),actual,field.getKey());
                        }));
                        assertAll(checks);
                    }));
                }
            }
            json.writerWithDefaultPrettyPrinter().writeValue(Path.of(System.getenv("CMS_CLOUD_COMPARISON")).resolve("checked-fields.json").toFile(),coverage);
            return tests.stream();
        }
    }
}
