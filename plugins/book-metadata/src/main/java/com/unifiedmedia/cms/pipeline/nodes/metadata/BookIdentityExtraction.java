package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import java.util.*;

/** Direct business extraction; no node execution, task context, ports or graph. */
public final class BookIdentityExtraction {
    private final BasicMetadataExtractors extractors=new BasicMetadataExtractors(List.of(new TextBasicMetadataExtractor(),new EpubBasicMetadataExtractor(),new EpubBasicMetadataExtractor(MediaFormat.MOBI),new EpubBasicMetadataExtractor(MediaFormat.AZW3),new EpubBasicMetadataExtractor(MediaFormat.AZW),new EpubBasicMetadataExtractor(MediaFormat.PDF)));
    public enum Assistance { NOT_CONFIGURED, NOT_NEEDED, VERIFIED, CONFLICT, SUPPLEMENTED, NO_ADDITION, FAILED }
    public record Message(String level,String text) {}
    public record Result(EnrichmentResult metadata, Map<String,List<BasicMetadataExtractor.Evidence>> evidence,
                         Assistance assistance,List<Message> messages,Map<String,String> review) {
        public Result(EnrichmentResult metadata,Map<String,List<BasicMetadataExtractor.Evidence>> evidence,Assistance assistance,List<Message> messages){this(metadata,evidence,assistance,messages,Map.of());}
    }
    public Set<MediaFormat> formats(){return extractors.formats();}
    /** Corrections must already be bound by the caller to the current source identity. */
    public Result extract(BookDocument document,Map<String,FieldValue> embedded,Map<String,String> corrections,
                          String model,AiCapability ai,AiMetadataMemo memo,AiCapability.Context execution) {
        Objects.requireNonNull(document,"document");
        Objects.requireNonNull(embedded,"embedded");
        Objects.requireNonNull(corrections,"corrections");
        var messages=new ArrayList<Message>();
        java.util.function.BiConsumer<String,String> log=(level,text)->messages.add(new Message(level,text));
        var result=extractors.extract(new BasicMetadataExtractor.Input(document.sourceFormat(),document.logicalName(),
                BookIdentityRules.introOf(document.content()),embedded));
        var fields=new LinkedHashMap<>(result.metadata().fields());
        var evidence=new LinkedHashMap<>(result.evidence());
        var embeddedTitleField=embedded.get("title");
        var adoptedTitleField=fields.get("title");
        // 「题名 - 文案」拆分（2026-11-23 目录名污染轮）：采用干净题名的同时，把来源
        // dc:title 原值保留为文件内资料证据，不回写来源文件。
        if(embeddedTitleField!=null&&adoptedTitleField!=null&&!adoptedTitleField.locked()
                &&!String.valueOf(adoptedTitleField.value()).equals(String.valueOf(embeddedTitleField.value()))
                &&evidence.getOrDefault("title",List.of()).stream()
                        .anyMatch(origin->origin.source()==BasicMetadataExtractor.EvidenceSource.EMBEDDED_METADATA))
            log.accept("info","文件内题名疑似混入文案（题名 - 简介公告），已采用与文件名/正文证据一致的干净题名；文件内原值未修改，保留为文件内资料证据");
        var summary=embedded.get("summary");
        boolean titleNeedsConfirmation=!corrections.containsKey("title")
                && embeddedTitleField!=null && adoptedTitleField!=null && !adoptedTitleField.locked()
                && embeddedTitleField.value() instanceof String rawTitle && rawTitle.equals(adoptedTitleField.value())
                && EmbeddedTitleEvidence.assess(rawTitle,head->false,BookIdentityRules.introOf(document.content()),
                        summary!=null&&summary.value() instanceof String description?description:null).suspectedBlurb();
        if(titleNeedsConfirmation){
            fields.remove("title");
            log.accept("warn","文件内题名疑似混入文案，请确认书名");
        }
        if(!fields.containsKey("author")) {
            // Local inspection only. A dated signature inside an explicit afterword is
            // stronger than an unrelated same-title internet result; story dialogue is not.
            String tail=document.content().substring(Math.max(0,document.content().length()-4096));
            var afterword=java.util.regex.Pattern.compile("(?m)^[\\t 　]*(?:作者有话要说[:：]|后记[\\t 　]*$|跋[\\t 　]*$)").matcher(tail);
            if(afterword.find()) {
                var signature=java.util.regex.Pattern.compile("(?m)^[\\t 　]*([\\p{IsHan}A-Za-z_·]{2,20})[\\t 　]*\\R(?:[\\t 　]*\\R)*[\\t 　]*(?:19|20)[0-9]{2}年[0-9]{1,2}月[0-9]{1,2}日[\\t 　]*$").matcher(tail);
                signature.region(afterword.end(),tail.length());
                if(signature.find()) {
                    String author=signature.group(1);
                    fields.put("author",FieldValue.of(author,Confidence.MEDIUM));
                    evidence.put("author",List.of(new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.END_MATTER,signature.start(1),signature.end(1))));
                }
            }
        }
        BookIdentityRules.separateRelationshipNotes(fields);
        var note=java.util.regex.Pattern.compile("[（(]([^()（）]+)[）)]").matcher(document.logicalName());
        while(note.find())if(BookIdentityRules.relationshipNote(note.group(1)))
            fields.putIfAbsent("tagline",FieldValue.of(note.group(1).strip(),Confidence.MEDIUM));
        var localFields=new LinkedHashMap<>(fields);
        var modelFields=new LinkedHashMap<String,FieldValue>();
        var provenance=new ArrayList<BookTaxonomy.Observation>();
        for(String role:List.of("categories","tags"))if(fields.containsKey(role))
            provenance.add(new BookTaxonomy.Observation("basic_metadata_rules",role,(List<String>)fields.get(role).value(),null,"identity-2"));
        log.accept("ok","文件资料和规则提取已完成，获得 "+fields.size()+" 个字段；AI仅作后续辅助");
        com.unifiedmedia.cms.pipeline.payload.ManualIdentityCorrection.validate(corrections).forEach((key,value)->fields.put(key,FieldValue.of(value,Confidence.HIGH)));
        String selection=model;
        Assistance assistance = model == null || model.isBlank() ? Assistance.NOT_CONFIGURED : Assistance.NOT_NEEDED;
        if(selection != null && !selection.isBlank()){
            log.accept("info","使用所选模型核对书名、作者及分类标签；仅发送文件名和有限前言");
            String value=selection;
            try{
                var executionMemo=memo;
                if(ai==null||executionMemo==null||execution==null)throw new AiCapabilityException(AiCapabilityException.Code.CONFIGURATION);
                var ref=AiCapability.ModelRef.parse(value);
                try(var session=ai.open(ref,execution)){
                    var input=new BasicMetadataExtractor.Input(document.sourceFormat(),document.logicalName(),BookIdentityRules.introOf(document.content()),Map.of());
                    var plan=ModelBasicMetadataExtraction.plan(input,session.model());
                    log.accept("info","本次模型辅助输出上限 "+plan.request().maxOutputTokens()+" Token（含思考与回答），仅发送文件名及有界头部材料");
                    var supplement=executionMemo.once(execution,document.contentHash(),ModelBasicMetadataExtraction.fingerprint(document.contentHash(),value,plan.request()),()->{
                        var answer=session.complete(plan.request(),()->Thread.currentThread().isInterrupted());
                        if(!"stop".equals(answer.finishReason()))throw new IllegalStateException("模型回答不完整");
                        return ModelBasicMetadataExtraction.parse(answer.text(),plan.evidence()).metadata();
                    });
                    modelFields.putAll(supplement.fields());
                    var added=new ArrayList<String>();
                    var conflicts=new ArrayList<String>();
                    var verified=new ArrayList<String>();
                    // The model can separate an existing composite name without changing work identity.
                    var proposedTitle=supplement.fields().get("title");
                    var proposedAuthor=supplement.fields().get("author");
                    var proposedAliases=supplement.fields().get("aliases");
                    var currentTitle=fields.get("title");
                    // A separator plus a model-supported pair can explain an entire weak filename
                    // guess. Merely finding two substrings in a signed title cannot.
                    if(currentTitle!=null&&proposedTitle!=null&&proposedAuthor!=null&&!currentTitle.locked()
                            &&!corrections.containsKey("title")&&!embedded.containsKey("title")
                            &&!BookIdentityRules.explicitFilenameIdentity("title",document.logicalName())
                            &&!evidence.getOrDefault("title",List.of()).isEmpty()
                            &&evidence.get("title").stream().allMatch(item->item.source()==BasicMetadataExtractor.EvidenceSource.FILE_NAME)
                            &&(!fields.containsKey("author")||fields.get("author").value().equals(proposedAuthor.value()))
                            &&BookIdentityRules.normalizeTitle(currentTitle.value().toString()).matches(
                                java.util.regex.Pattern.quote(proposedTitle.value().toString())+"[ _＿|｜—–-]+"
                                    +java.util.regex.Pattern.quote(proposedAuthor.value().toString()))) {
                        fields.put("title",proposedTitle);
                        String title=proposedTitle.value().toString();
                        int offset=document.logicalName().indexOf(title);
                        evidence.put("title",List.of(new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.FILE_NAME,offset,offset+title.length())));
                        added.add("书名（拆分文件名署名）");
                    }
                    if(currentTitle!=null&&proposedTitle!=null&&proposedAliases!=null&&!currentTitle.locked()
                            &&!corrections.containsKey("title")&&!embedded.containsKey("title")&&fields.containsKey("author")
                            &&supplement.fields().containsKey("author")
                            &&fields.get("author").value().equals(supplement.fields().get("author").value())) {
                        var parts=Arrays.stream(currentTitle.value().toString().split("[/／]"))
                                .map(String::strip).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
                        var names=new LinkedHashSet<String>((List<String>)proposedAliases.value());
                        names.add(proposedTitle.value().toString());
                        if(parts.size()>1&&parts.equals(names)) {
                            fields.put("title",proposedTitle);verified.add("主名与别名");
                        }
                    }
                    boolean unresolvedTitle=fields.containsKey("title")&&proposedTitle!=null
                            &&!BookIdentityRules.normalizeTitle(fields.get("title").value().toString()).equals(BookIdentityRules.normalizeTitle(proposedTitle.value().toString()))
                            &&!(fields.containsKey("aliases")&&((List<?>)fields.get("aliases").value()).contains(proposedTitle.value()));
                    supplement.fields().forEach((key,field)->{
                        if(key.equals("categories")||key.equals("tags")) {
                            var existing=fields.get(key);
                            if(unresolvedTitle||existing!=null&&existing.locked())return;
                            provenance.add(new BookTaxonomy.Observation("basic_metadata_model",key,(List<String>)field.value(),field.sourceUrl(),"identity-2"));
                            var terms=new LinkedHashSet<String>();
                            if(existing!=null)terms.addAll((List<String>)existing.value());
                            boolean changed=terms.addAll((List<String>)field.value());
                            String label=key.equals("categories")?"分类":"标签";
                            if(!changed){verified.add(label);return;}
                            fields.put(key,new FieldValue(List.copyOf(terms),Confidence.MEDIUM,
                                    existing==null?null:existing.sourceUrl(),false));
                            var origins=new LinkedHashSet<>(evidence.getOrDefault(key,List.of()));
                            for(String term:(List<String>)field.value()) {
                                int offset=plan.evidence().frontMatter().indexOf(term);
                                var origin=BasicMetadataExtractor.EvidenceSource.FRONT_MATTER;
                                if(offset<0){offset=plan.evidence().logicalName().indexOf(term);origin=BasicMetadataExtractor.EvidenceSource.FILE_NAME;}
                                if(offset>=0)origins.add(new BasicMetadataExtractor.Evidence(origin,offset,offset+term.length()));
                            }
                            evidence.put(key,List.copyOf(origins));
                            added.add(label);
                            return;
                        }
                        if(key.equals("aliases")) {
                            if(fields.containsKey("aliases")&&fields.get("aliases").locked())return;
                            var names=new LinkedHashSet<String>();
                            if(fields.containsKey(key))names.addAll((List<String>)fields.get(key).value());
                            names.addAll((List<String>)field.value());
                            if(fields.containsKey("title"))names.remove(String.valueOf(fields.get("title").value()));
                            if(!names.isEmpty()) {
                                var previous=fields.get(key);
                                if(previous==null||!previous.value().equals(List.copyOf(names)))added.add("别名");
                                fields.put(key,FieldValue.of(List.copyOf(names),Confidence.MEDIUM));
                                var origins=new ArrayList<BasicMetadataExtractor.Evidence>();
                                for(String name:names) {
                                    int offset=plan.evidence().frontMatter().indexOf(name);
                                    var origin=BasicMetadataExtractor.EvidenceSource.FRONT_MATTER;
                                    if(offset<0){offset=plan.evidence().logicalName().indexOf(name);origin=BasicMetadataExtractor.EvidenceSource.FILE_NAME;}
                                    if(offset>=0)origins.add(new BasicMetadataExtractor.Evidence(origin,offset,offset+name.length()));
                                }
                                evidence.put(key,List.copyOf(origins));
                            }
                            return;
                        }
                        String label=key.equals("title")?"书名":"作者";
                        var existing=fields.get(key);
                        if(existing==null){
                            if(key.equals("author")&&unresolvedTitle) {
                                conflicts.add("作者（书名尚有分歧）");
                                return;
                            }
                            fields.put(key,field);added.add(label);
                            String word=String.valueOf(field.value());
                            int offset=plan.evidence().frontMatter().indexOf(word);
                            var origin=BasicMetadataExtractor.EvidenceSource.FRONT_MATTER;
                            if(offset<0){offset=plan.evidence().logicalName().indexOf(word);origin=BasicMetadataExtractor.EvidenceSource.FILE_NAME;}
                            if(offset>=0)evidence.put(key,List.of(new BasicMetadataExtractor.Evidence(origin,offset,offset+word.length())));
                        }
                        else {
                            String old=String.valueOf(existing.value()).strip();
                            String proposed=String.valueOf(field.value()).strip();
                            if(key.equals("title")) { old=BookIdentityRules.normalizeTitle(old); proposed=BookIdentityRules.normalizeTitle(proposed); }
                            if(key.equals("author")) {
                                // A known nationality annotation is not a different name. Compare
                                // a marked name to its bare form, keeping the original stored value;
                                // two different annotations and pen-name notes still conflict.
                                String nationality="^[（(\\[【](?:日|日本|英|英国|美|美国|法|法国|德|德国|俄|俄罗斯|苏|苏联|意|意大利|加|加拿大|澳|澳大利亚|韩|韩国|中|中国)[）)\\]】][\\t 　]*";
                                String bareOld=old.replaceFirst(nationality,"");
                                String bareProposed=proposed.replaceFirst(nationality,"");
                                if(bareOld.equals(proposed))old=bareOld;
                                else if(bareProposed.equals(old))proposed=bareProposed;
                            }
                            if(old.equals(proposed)) verified.add(label);
                            else if(key.equals("title")&&fields.containsKey("aliases")
                                    &&((List<?>)fields.get("aliases").value()).contains(proposed)) verified.add("书名（已有别名）");
                            else {
                                // A model may correct a weak filename guess only with supplied header evidence.
                                // Manual, embedded and explicit identities remain protected.
                                boolean filenameGuess=!evidence.getOrDefault(key,List.of()).isEmpty()&&evidence.getOrDefault(key,List.of()).stream().allMatch(item->item.source()==BasicMetadataExtractor.EvidenceSource.FILE_NAME);
                                int offset=plan.evidence().frontMatter().indexOf(proposed);
                                if(!corrections.containsKey(key)&&!existing.locked()&&filenameGuess
                                        &&!BookIdentityRules.explicitFilenameIdentity(key,document.logicalName())&&offset>=0) {
                                    fields.put(key,field);
                                    evidence.put(key,List.of(new BasicMetadataExtractor.Evidence(BasicMetadataExtractor.EvidenceSource.FRONT_MATTER,offset,offset+proposed.length())));
                                    added.add(label+"（纠正文件名推断）");
                                } else conflicts.add(label);
                            }
                        }
                    });
                    Collections.sort(added);
                    assistance=!conflicts.isEmpty()?Assistance.CONFLICT:!added.isEmpty()?Assistance.SUPPLEMENTED:
                            !verified.isEmpty()?Assistance.VERIFIED:Assistance.NO_ADDITION;
                    if(!verified.isEmpty()) log.accept("ok","模型核对一致："+String.join("、",verified));
                    if(!added.isEmpty()) log.accept("ok","模型补充："+String.join("、",added));
                    if(!conflicts.isEmpty()) log.accept("warn","模型对"+String.join("、",conflicts)+"的判断与现有资料不同，未覆盖现有值");
                    if(verified.isEmpty()&&added.isEmpty()&&conflicts.isEmpty()) log.accept("info","模型未提供有依据的新资料，保留原结果");
                }
            }catch(RuntimeException failure){
                if(Thread.currentThread().isInterrupted()||failure instanceof AiCapabilityException safe&&safe.code()==AiCapabilityException.Code.CANCELLED)throw failure;
                log.accept("warn",failureReason(failure)+"；已保留文件资料和规则结果，继续处理，不自动重试");
                if(failure instanceof AiCapabilityException safe&&safe.responseInfo()!=null)log.accept("info",safe.responseInfo().summary());
                assistance=Assistance.FAILED;
            }
        }else log.accept("info","未选择模型，使用文件资料和规则结果");
        if(fields.isEmpty()){
            log.accept("warn","基础信息提取未取得可靠字段");
            return new Result(null,evidence,assistance,List.copyOf(messages),titleNeedsConfirmation
                    ?Map.of("title",com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.TITLE_CONFIRMATION_REQUIRED):Map.of());
        }
        for(var field:evidence.entrySet()){
            String origins=field.getValue().stream().map(item->switch(item.source()){
                case EMBEDDED_METADATA->"文件内资料";case FILE_NAME->"文件名规则";case FRONT_MATTER->"文件头部";case END_MATTER->"后记署名";
            }).distinct().collect(java.util.stream.Collectors.joining("、"));
            log.accept("ok","基础信息字段 "+field.getKey()+"，依据："+origins);
        }
        var review=new LinkedHashMap<String,String>();
        for(String key:List.of("title","author","aliases","categories","tags","tagline")) {
            if(corrections.containsKey(key)){review.put(key,"MANUAL");continue;}
            var adopted=fields.get(key);var proposed=modelFields.get(key);var local=localFields.get(key);
            if(proposed==null) {
                if(adopted!=null)review.put(key,model==null||model.isBlank()||assistance==Assistance.FAILED?"NOT_CHECKED":"NOT_RETURNED");
            } else if(adopted==null)review.put(key,"NOT_ADOPTED");
            else if(Set.of("categories","tags").contains(key)) {
                var proposedTerms=BookTaxonomy.normalize((List<String>)proposed.value(),List.of(),false);
                var adoptedTerms=BookTaxonomy.normalize((List<String>)adopted.value(),List.of(),false);
                var localTerms=local==null?List.<String>of():BookTaxonomy.normalize((List<String>)local.value(),List.of(),false);
                review.put(key,!proposedTerms.containsAll(adoptedTerms)?"PARTIAL":!localTerms.containsAll(adoptedTerms)?"ADOPTED":"CONFIRMED");
            } else if(adopted.value().equals(proposed.value()))
                review.put(key,local==null||!local.value().equals(adopted.value())?"ADOPTED":"CONFIRMED");
            else review.put(key,"CONFLICT");
        }
        if(titleNeedsConfirmation)review.put("title",com.unifiedmedia.cms.organizer.spi.BookIdentityPlugin.TITLE_CONFIRMATION_REQUIRED);
        if(!provenance.isEmpty())fields.put(BookTaxonomy.SOURCES,FieldValue.of(BookTaxonomy.mergeSources(null,provenance),Confidence.HIGH));
        return new Result(new EnrichmentResult(result.metadata().source(),fields), evidence, assistance, List.copyOf(messages),Map.copyOf(review));
    }
    private static String failureReason(RuntimeException failure){
        if(!(failure instanceof AiCapabilityException safe))return "模型辅助未完成（结果校验或执行状态异常）";
        return switch(safe.code()){
            case BILLING->"模型服务要求付款或计费受限（BILLING），请检查账户余额／额度";
            case AUTHENTICATION->"模型认证失败（AUTHENTICATION），请检查系统模型凭据";
            case RATE_LIMITED->"模型服务限流或额度受限（RATE_LIMITED），请检查账户状态";
            case TIMEOUT->"模型请求超时（TIMEOUT）";
            case CONNECTION->"模型服务连接失败（CONNECTION）";
            case CONFIGURATION,CLOSED->"所选模型或系统能力不可用（CONFIGURATION）";
            case UNAVAILABLE->"模型上游服务暂不可用（UNAVAILABLE）";
            case REJECTED->"模型服务拒绝请求（REJECTED），请检查服务账户和请求限制";
            case UNSUPPORTED->"模型服务不支持本次调用（UNSUPPORTED）";
            case INPUT_LIMIT->"模型容量不足（INPUT_LIMIT）";
            case INVALID_RESPONSE->"模型回答无效（INVALID_RESPONSE）";
            case OUTPUT_LIMIT->"模型输出达到本次预算而被截断，未采用不完整回答（OUTPUT_LIMIT）";
            case EMPTY_RESPONSE->"模型未返回可用回答（EMPTY_RESPONSE）";
            case CANCELLED->"模型调用已取消（CANCELLED）";
        };
    }
}
