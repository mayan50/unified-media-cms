package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.ai.AiCapabilityService;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.pipeline.spi.AiCapabilityException;
import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import com.unifiedmedia.cms.pipeline.core.EnrichmentResult;
import com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy;
import org.springframework.stereotype.Service;
import java.util.*;

/** Shared evidence extraction for explicit previews and ordinary organizing, always through AiCapability. */
@Service
public class InternetMetadataExtractionService {
    private final AiCapability ai;
    private final InternetMetadataSettingsService settings;
    private final InternetSearchService search;
    private final InternetEvidenceExtractor extractor;
    private final InternetExecutionGuard execution;
    @org.springframework.beans.factory.annotation.Autowired
    private InternetBookDetails details;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private InternetPageEvidence pageEvidence;
    public InternetMetadataExtractionService(AiCapabilityService ai,InternetMetadataSettingsService settings,InternetSearchService search,InternetEvidenceExtractor extractor,InternetExecutionGuard execution){
        this.ai=ai.forConsumer("system.internet-metadata");this.settings=settings;this.search=search;this.extractor=extractor;
        this.execution=execution;
    }
    public record Plan(InternetMetadataSettingsService.ModelSelection model,InternetMetadataSettingsService.Mode mode,List<InternetMetadataSettingsService.Choice> providers){
        public Plan {
            if(providers==null || providers.stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException("请选择有效的搜索服务");
            providers=List.copyOf(providers);
        }
    }
    public record ProviderExtraction(List<String> providerIds,InternetEvidenceExtractor.Report extraction){
        public ProviderExtraction {providerIds=List.copyOf(providerIds);}
    }
    public record Result(InternetEvidenceExtractor.Report extraction,List<InternetSearchService.Attempt> attempts,
                         List<ProviderExtraction> providerExtractions,AiCapability.Usage totalUsage,InternetBookDetails.Receipt details,List<String> detailPages){
        public Result(InternetEvidenceExtractor.Report extraction,List<InternetSearchService.Attempt> attempts,List<ProviderExtraction> providerExtractions,AiCapability.Usage totalUsage,InternetBookDetails.Receipt details){this(extraction,attempts,providerExtractions,totalUsage,details,List.of());}
        public Result(InternetEvidenceExtractor.Report extraction,List<InternetSearchService.Attempt> attempts,List<ProviderExtraction> providerExtractions,AiCapability.Usage totalUsage){this(extraction,attempts,providerExtractions,totalUsage,null);}
        public Result {attempts=List.copyOf(attempts);providerExtractions=List.copyOf(providerExtractions);detailPages=detailPages==null?List.of():List.copyOf(detailPages);}
        @Override public String toString(){return "InternetMetadataResult{status="+extraction.status()+"}";}
    }
    public Plan savedPlan(){var config=settings.configuration();return new Plan(config.modelSelection(),config.mode(),settings.validate(config.mode(),config.providers()));}
    public Plan validatePlan(Plan plan){
        if(plan==null||plan.model()==null||plan.model().serviceId()==null||plan.model().modelKey()==null||plan.model().modelKey().isBlank())throw new IllegalArgumentException("请选择本次使用的模型");
        return new Plan(plan.model(),plan.mode(),settings.validate(plan.mode(),plan.providers()));
    }
    public Result extract(InternetEvidenceExtractor.Identity identity,Plan plan,AiCapability.Context context,AiCapability.Cancellation cancellation){
        return completeDetails(identity,extract(identity,plan,context,cancellation,
                report->report.patch().fields().containsKey("summary")),context,cancellation);
    }
    /** Internal organizer boundary; an empty Optional means not triggered and zero external calls. */
    public Optional<Supplement> supplement(InternetEvidenceExtractor.Identity identity,MetadataSupplementPolicy policy,
            Map<String,?> current,Set<String> lockedFields,Plan plan,AiCapability.Context context,AiCapability.Cancellation cancellation){
        return supplement(identity,policy,current,lockedFields,plan,context,cancellation,ai,null);
    }
    public Optional<Supplement> supplement(InternetEvidenceExtractor.Identity identity,MetadataSupplementPolicy policy,
            Map<String,?> current,Set<String> lockedFields,Plan plan,AiCapability.Context context,AiCapability.Cancellation cancellation,
            AiCapability executionAi,Map<String,WebSearchSettingsService.Frozen> frozenSearch){
        Objects.requireNonNull(policy);
        if(!policy.needsSupplement(current))return Optional.empty();
        var values=Collections.unmodifiableMap(new LinkedHashMap<>(current));var locks=Set.copyOf(lockedFields);
        var result=extract(identity,plan,context,cancellation,
                report->MetadataSupplementPolicy.missingOnly(report.patch(),values,locks).fields().containsKey("summary"),executionAi,frozenSearch);
        result=completeDetails(identity,result,context,cancellation);
        var patch=result.extraction().status()==InternetEvidenceExtractor.Status.MATCHED
                ?MetadataSupplementPolicy.missingOnly(result.extraction().patch(),values,locks)
                :new EnrichmentResult("internet-metadata",Map.of(),-1000);
        return Optional.of(new Supplement(result,patch));
    }
    /** Read bibliography after automatic or explicit identity confirmation; never searches or invokes AI. */
    public Result completeDetails(InternetEvidenceExtractor.Identity identity,Result result,
            AiCapability.Context context,AiCapability.Cancellation cancellation) {
        if(result.details()!=null)return result;
        if(details!=null && result.extraction().status()==InternetEvidenceExtractor.Status.MATCHED) {
            var matched=result;
            try {
                var page=execution.execute(true,context.runId(),cancellation,control->details.read(identity,matched.extraction(),control,matched.detailPages()));
                result=new Result(page.report(),result.attempts(),result.providerExtractions(),result.totalUsage(),page.receipt());
            } catch(AiCapabilityException failure) {
                if(failure.code()==AiCapabilityException.Code.CANCELLED)throw failure;
                // Optional detail fetching must not discard already verified search evidence.
                result=new Result(result.extraction(),result.attempts(),result.providerExtractions(),result.totalUsage(),
                        new InternetBookDetails.Receipt(0,0,List.of(),List.of(),true));
            }
        }
        return result;
    }
    public record Supplement(Result result,EnrichmentResult patch,boolean manuallyReviewed){
        public Supplement(Result result,EnrichmentResult patch){this(result,patch,false);}
        public boolean supplemented(){return !patch.fields().isEmpty();}
        @Override public String toString(){return "InternetSupplement{status="+result.extraction().status()+",fields="+patch.fields().keySet()+"}";}
    }
    private Result extract(InternetEvidenceExtractor.Identity identity,Plan plan,AiCapability.Context context,
            AiCapability.Cancellation cancellation,java.util.function.Predicate<InternetEvidenceExtractor.Report> usable){
        return extract(identity,plan,context,cancellation,usable,ai,null);
    }
    private Result extract(InternetEvidenceExtractor.Identity identity,Plan plan,AiCapability.Context context,
            AiCapability.Cancellation cancellation,java.util.function.Predicate<InternetEvidenceExtractor.Report> usable,
            AiCapability gateway,Map<String,WebSearchSettingsService.Frozen> frozenSearch){
        Objects.requireNonNull(context);Objects.requireNonNull(cancellation);
        return execution.execute(true,context.runId(),cancellation,control->extractWithinDeadline(identity,plan,context,
                control,usable,gateway,frozenSearch));
    }
    private Result extractWithinDeadline(InternetEvidenceExtractor.Identity identity,Plan plan,AiCapability.Context context,
            AiCapability.Cancellation cancellation,java.util.function.Predicate<InternetEvidenceExtractor.Report> usable,
            AiCapability gateway,Map<String,WebSearchSettingsService.Frozen> frozenSearch){
        Objects.requireNonNull(identity);Objects.requireNonNull(plan);Objects.requireNonNull(cancellation);
        if(cancellation.cancelled())throw new AiCapabilityException(AiCapabilityException.Code.CANCELLED);
        if(plan.model()==null)throw new AiCapabilityException(AiCapabilityException.Code.CONFIGURATION);
        var choices=frozenSearch==null?settings.validate(plan.mode(),plan.providers()):plan.providers();
        if(choices.stream().noneMatch(InternetMetadataSettingsService.Choice::enabled))throw new AiCapabilityException(AiCapabilityException.Code.CONFIGURATION);
        String query="\""+identity.title().replace('"',' ').trim()+"\"";
        if(identity.author()!=null&&!identity.author().isBlank())query+=" \""+identity.author().replace('"',' ').trim()+"\"";
        new WebSearchProvider.Query(query,"validation",10);
        if(frozenSearch!=null)search.validateFrozen(choices,frozenSearch);
        // Resolve and freeze the execution session before spending any search allowance.
        try(var session=gateway.open(new AiCapability.ModelRef(plan.model().serviceId(),plan.model().modelKey()),context)){
            var inspectedPages=new LinkedHashMap<String,String>();
            extractor.checkCapacity(identity,session);
            if(plan.mode()==InternetMetadataSettingsService.Mode.ALL){
                var found=search.search(query,plan.mode(),choices,frozenSearch,cancellation::cancelled);
                checkCancellation(cancellation);
                if(found.results().isEmpty()&&found.attempts().stream().anyMatch(a->!List.of("FOUND","EMPTY").contains(a.status())))throw new ExtractionSearchFailure(found.attempts());
                var report=extractor.extract(identity,enrichPages(identity,found.results(),inspectedPages,cancellation),session,cancellation);
                return withPages(result(report,found.attempts(),found.results().isEmpty()?List.of():List.of(new ProviderExtraction(found.attempts().stream().filter(a->a.status().equals("FOUND")).map(InternetSearchService.Attempt::providerId).toList(),report))),inspectedPages);
            }
            // Search-only testing still stops at nonempty pages. Supplementation stops at usable metadata.
            var attempts=new ArrayList<InternetSearchService.Attempt>();var reports=new ArrayList<ProviderExtraction>();
            InternetEvidenceExtractor.Report pending=null,last=null,matched=null;
            for(var choice:choices){
                if(!choice.enabled())continue;
                checkCancellation(cancellation);
                var found=search.search(query,InternetMetadataSettingsService.Mode.SEQUENTIAL,List.of(choice),frozenSearch,cancellation::cancelled);attempts.addAll(found.attempts());
                checkCancellation(cancellation);
                if(found.results().isEmpty()){
                    boolean terminal=found.attempts().stream().anyMatch(a->!Set.of("EMPTY","QUOTA","LOCAL_LIMIT").contains(a.status()));
                    if(terminal){if(pending!=null)return result(pending,attempts,reports);if(matched!=null)return result(matched,attempts,reports);throw new ExtractionSearchFailure(attempts);}
                    continue;
                }
                var report=extractor.extract(identity,enrichPages(identity,found.results(),inspectedPages,cancellation),session,cancellation);last=report;
                reports.add(new ProviderExtraction(List.of(choice.providerId()),report));
                if(report.status()==InternetEvidenceExtractor.Status.MATCHED){
                    // A later page must not silently erase an already evidenced same-work field conflict.
                    if(pending!=null&&!pending.conflictingFields().isEmpty())return result(pending,attempts,reports);
                    matched=combine(matched,report);
                    if(matched.status()==InternetEvidenceExtractor.Status.NEEDS_REVIEW)return result(matched,attempts,reports);
                    if(usable.test(matched))return withPages(result(matched,attempts,reports),inspectedPages);
                }
                if(report.status()==InternetEvidenceExtractor.Status.NEEDS_REVIEW
                        &&(pending==null||!report.conflictingFields().isEmpty()))pending=report;
            }
            if(pending!=null)return result(pending,attempts,reports);
            if(matched!=null)return withPages(result(matched,attempts,reports),inspectedPages);
            if(attempts.stream().anyMatch(a->!Set.of("FOUND","EMPTY").contains(a.status())))throw new ExtractionSearchFailure(attempts);
            if(last==null)last=extractor.extract(identity,List.of(),session,cancellation);
            return result(last,attempts,reports);
        }
    }
    private List<InternetSearchService.Result> enrichPages(InternetEvidenceExtractor.Identity identity,
            List<InternetSearchService.Result> results,Map<String,String> inspected,AiCapability.Cancellation cancellation) {
        // Keep supplier result/evidence order, but spend the bounded detail budget on known-author pages first.
        var eligible=results.stream().filter(result->InternetBookEvidence.relevant(result,identity)).toList();
        if(pageEvidence!=null) {
            var candidates=new ArrayList<>(eligible);String author=InternetBookEvidence.authorKey(identity.author());
            candidates.sort(Comparator.comparingInt(result->{
                String text=result.title()+" "+result.description()+" "+String.join(" ",result.snippets());
                return author.isBlank()||InternetBookEvidence.authorKey(text).contains(author)?0:1;
            }));
            int fetched=0;
            for(var result:candidates) {
                checkCancellation(cancellation);
                if(inspected.containsKey(result.url())||fetched>=3||inspected.size()>=6)continue;
                fetched++;inspected.put(result.url(),"");
                try {
                    // The page, rather than a truncated search snippet, must independently confirm title and author.
                    String text=pageEvidence.metadataText(pageEvidence.load(result.url()),identity);
                    checkCancellation(cancellation);inspected.put(result.url(),text);
                } catch(RuntimeException unavailable){checkCancellation(cancellation);}
            }
        }
        var enriched=new ArrayList<InternetSearchService.Result>();
        for(var result:eligible) {
            checkCancellation(cancellation);var snippets=new ArrayList<>(result.snippets());
            String text=inspected.getOrDefault(result.url(),"");if(!text.isBlank())snippets.add("作品详情页原文：\n"+text);
            enriched.add(new InternetSearchService.Result(result.title(),result.url(),result.description(),snippets,result.providerIds()));
        }
        return enriched;
    }

    private static void checkCancellation(AiCapability.Cancellation cancellation){if(cancellation.cancelled())throw new AiCapabilityException(AiCapabilityException.Code.CANCELLED);}
    private static Result withPages(Result result,Map<String,String> pages) {
        return new Result(result.extraction(),result.attempts(),result.providerExtractions(),result.totalUsage(),result.details(),
                pages.entrySet().stream().filter(e->!e.getValue().isBlank()).map(Map.Entry::getKey).toList());
    }
    /** Preserve useful fields from earlier services; do not silently pick between conflicting facts. */
    private static InternetEvidenceExtractor.Report combine(InternetEvidenceExtractor.Report first,InternetEvidenceExtractor.Report next) {
        if(first==null)return next;
        var fields=new LinkedHashMap<>(first.candidates().get(first.selectedIndex()).fields());
        var conflicts=new LinkedHashSet<String>();
        next.candidates().get(next.selectedIndex()).fields().forEach((name,finding)->{
            var old=fields.get(name);
            if(old==null)fields.put(name,finding);
            else if(old.value().equals(finding.value()) || InternetBookEvidence.sameIdentityField(name,old.value(),finding.value())) {
                var evidence=new LinkedHashSet<>(old.evidence());evidence.addAll(finding.evidence());
                fields.put(name,new InternetEvidenceExtractor.Finding(old.value(),List.copyOf(evidence)));
            } else {
                if(name.equals("tags")||name.equals("categories")) {
                    var values=new LinkedHashSet<Object>((List<?>)old.value());values.addAll((List<?>)finding.value());
                    var evidence=new ArrayList<>(old.evidence());evidence.addAll(finding.evidence());
                    fields.put(name,new InternetEvidenceExtractor.Finding(List.copyOf(values),evidence));
                } else if(!InternetBookEvidence.sameIdentityField(name,old.value(),finding.value()))conflicts.add(name);
            }
        });
        var candidates=List.of(new InternetEvidenceExtractor.Candidate(fields));
        if(!conflicts.isEmpty())candidates=List.of(first.candidates().get(first.selectedIndex()),next.candidates().get(next.selectedIndex()));
        return new InternetEvidenceExtractor.Report(conflicts.isEmpty()?InternetEvidenceExtractor.Status.MATCHED:InternetEvidenceExtractor.Status.NEEDS_REVIEW,
                candidates,conflicts.isEmpty()?0:null,conflicts.isEmpty()?next.reason():"FIELD_CONFLICT",conflicts,
                conflicts.isEmpty()?List.of():candidates,first.includedSources()+next.includedSources(),first.omittedSources()+next.omittedSources(),
                first.rejectedFields()+next.rejectedFields(),null);
    }
    private static Result result(InternetEvidenceExtractor.Report report,List<InternetSearchService.Attempt> attempts,List<ProviderExtraction> reports){
        var usage=reports.stream().map(r->r.extraction().usage()).toList();
        var total=reports.isEmpty()?null:new AiCapability.Usage(sum(usage,0),sum(usage,1),sum(usage,2));
        var combined=new InternetEvidenceExtractor.Report(report.status(),report.candidates(),report.selectedIndex(),report.reason(),report.conflictingFields(),report.alternatives(),report.includedSources(),report.omittedSources(),report.rejectedFields(),total);
        return new Result(combined,attempts,reports,total);
    }
    private static Long sum(List<AiCapability.Usage> usages,int field){
        long total=0;for(var usage:usages){if(usage==null)return null;Long value=switch(field){case 0->usage.inputTokens();case 1->usage.outputTokens();default->usage.totalTokens();};if(value==null)return null;try{total=Math.addExact(total,value);}catch(ArithmeticException overflow){return null;}}return total;
    }
    /** Safe attempt codes, no credential, provider response, query or request URL. */
    public static final class ExtractionSearchFailure extends RuntimeException {
        private final List<InternetSearchService.Attempt> attempts;
        public ExtractionSearchFailure(List<InternetSearchService.Attempt> attempts){super("互联网搜索未完成，尚未抽取资料");this.attempts=List.copyOf(attempts);}
        public List<InternetSearchService.Attempt> attempts(){return attempts;}
    }
}
