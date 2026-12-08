package com.unifiedmedia.cms.pipeline.core;

import java.util.*;

/** Shared read-only effective view for enrichment predicates and host acceptance. No persistence. */
public record OrganizerMetadataView(Map<String,Object> values, Set<String> lockedFields, boolean locked,
                                    BookMetadataVocabulary vocabulary) {
    public OrganizerMetadataView(Map<String,Object> values,Set<String> lockedFields,boolean locked) {
        this(values,lockedFields,locked,BookMetadataVocabulary.EMPTY);
    }
    public OrganizerMetadataView {
        Objects.requireNonNull(vocabulary);
        var fields=new LinkedHashMap<String,FieldValue>();
        values.forEach((key,value)->{if(value!=null)fields.put(key,new FieldValue(value,Confidence.MEDIUM,null,false));});
        var frozen=com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata.of(fields).fields();
        var snapshot=new LinkedHashMap<String,Object>();values.forEach((key,value)->snapshot.put(key,value==null?null:frozen.get(key).value()));
        values=Collections.unmodifiableMap(snapshot);lockedFields=Set.copyOf(lockedFields);
    }
    public EnrichmentResult accept(EnrichmentResult proposed,String source){
        var accepted=new LinkedHashMap<String,FieldValue>();
        proposed.fields().forEach((key,value)->{
            // 系统来源证据键（taxonomySources 等）只能由宿主生成：白名单之外一律拒绝，
            // 插件既不能伪造证据，也不会经此通道写入宿主字段。
            if(!Set.of("title","author","summary","categories","tags","characters","publisher","language").contains(key))
                throw new IllegalArgumentException("整理扩展返回了不支持的字段");
            if(value!=null&&!missing(value.value()))validateValue(key,value.value());
            if(!locked&&!lockedFields.contains(key)&&missing(values.get(key))
                    &&value!=null&&!missing(value.value())&&value.confidence()!=null
                    &&value.confidence().ordinal()<=MetadataPatchMerger.DEFAULT_THRESHOLD.ordinal())
                accepted.put(key,new FieldValue(value.value(),value.confidence(),value.sourceUrl(),false));
        });
        // 宿主在原词尚未归一化时先留证（受控来源=扩展 id、插件原词、URL、规则版本），
        // 再生成采用词形。taxonomySources 只能由宿主在此写入：插件提案自报系统键
        // 已在上方白名单整份拒绝，二者按所有权区分，不能为维持“边界无系统键”而丢原词。
        var hostObservations=new ArrayList<BookTaxonomy.Observation>();
        for(String field:List.of("categories","tags")){
            var current=accepted.get(field);
            if(current==null)continue;
            if(current.value() instanceof List<?> items&&items.stream().allMatch(String.class::isInstance)){
                var rawTerms=items.stream().map(String.class::cast).toList();
                hostObservations.add(new BookTaxonomy.Observation(source,field,rawTerms,
                        current.sourceUrl(),BookTaxonomy.ruleVersion()));
                var known=field.equals("categories")?vocabulary.categories():vocabulary.tags();
                accepted.put(field,new FieldValue(BookTaxonomy.normalize(rawTerms,known,false),
                        current.confidence(),current.sourceUrl(),false));
            }
        }
        if(!hostObservations.isEmpty())
            accepted.put(BookTaxonomy.SOURCES,FieldValue.of(BookTaxonomy.mergeSources(null,hostObservations),Confidence.HIGH));
        return new EnrichmentResult(source,com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata.of(accepted).fields(),-1000);
    }
    private static void validateValue(String key,Object value){
        if(Set.of("categories","tags","characters").contains(key)){
            if(!(value instanceof List<?> items)||items.size()>256)throw new IllegalArgumentException("整理扩展集合格式或数量不合法");
            for(Object item:items){
                if(item instanceof String text){text(text,200);continue;}
                if(key.equals("characters")&&item instanceof Map<?,?> person&&person.size()<=16&&person.get("name") instanceof String name){
                    text(name,200);person.forEach((field,content)->{if(!(field instanceof String label)||!(content instanceof String contentText))throw new IllegalArgumentException("人物资料格式不合法");text(label,80);text(contentText,1000);});continue;
                }
                throw new IllegalArgumentException("整理扩展集合元素格式不合法");
            }
        }else if(value instanceof String string)text(string,key.equals("summary")?32768:512);
        else throw new IllegalArgumentException("整理扩展文本格式不合法");
    }
    private static void text(String value,int limit){if(value.length()>limit||value.indexOf('\0')>=0)throw new IllegalArgumentException("整理扩展文本超出边界");}
    private static boolean missing(Object value){
        if(value instanceof String text)return java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}]+","").isEmpty();
        if(value instanceof Map<?,?> map)return map.isEmpty()||map.values().stream().allMatch(OrganizerMetadataView::missing);
        if(value instanceof Iterable<?> items){for(Object item:items)if(!missing(item))return false;return true;}
        return Boolean.FALSE.equals(value)||MetadataCompletenessChecker.isMissing(value);
    }
}
