package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.ai.AiCapabilityService;
import com.unifiedmedia.cms.organizer.spi.BookImagePlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.WebSearchCapabilityService;
import org.springframework.stereotype.Service;
import java.util.*;

/** One submission-time capture of the business plan and its private system connections. No graph compiler. */
@Service
public final class BookRunConfiguration {
    private final BookInformationConfiguration information;
    private final BookMetadataConfiguration metadata;
    private final BookSupplementConfiguration supplements;
    private final BookImageConfiguration images;
    private final Pf4jPluginManager plugins;
    private final OrganizerInternetService internet;
    private final AiCapabilityService ai;
    private final WebSearchCapabilityService search;
    private final com.unifiedmedia.cms.service.StorageRoutingService routing;

    public BookRunConfiguration(BookInformationConfiguration information,BookMetadataConfiguration metadata,
            BookSupplementConfiguration supplements,BookImageConfiguration images,Pf4jPluginManager plugins,
            OrganizerInternetService internet,AiCapabilityService ai,WebSearchCapabilityService search,
            com.unifiedmedia.cms.service.StorageRoutingService routing) {
        this.information=information;this.metadata=metadata;this.supplements=supplements;this.images=images;
        this.plugins=plugins;this.internet=internet;this.ai=ai;this.search=search;this.routing=routing;
    }

    /** Source and extension identifiers are business identities, never node instances. */
    public record Request(@com.fasterxml.jackson.databind.annotation.JsonSerialize(contentUsing=com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class)
                          List<MediaFormat> formats,List<String> sources,List<String> extensions,
                          Map<String,Map<String,Object>> overrides,boolean identityAi,boolean internet,
                          int retries,boolean continueOnFailure,List<String> requiredFields,
                          BookTaskInformationStage.Correction correction,BookSelectedMetadata.Snapshot selected,
                          PublicationPolicy paths,UUID outputStorage,String outputDirectory,
                          Map<String,AssetDecisionEngine.AssetSelectionPolicy> selectionPolicies,com.unifiedmedia.cms.pipeline.core.SourceFileAction sourceAction,
                          com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy targetConflictPolicy) {
        public Request(List<MediaFormat> formats,List<String> sources,List<String> extensions,Map<String,Map<String,Object>> overrides,
                boolean identityAi,boolean internet,int retries,boolean continueOnFailure,List<String> requiredFields,
                BookTaskInformationStage.Correction correction,BookSelectedMetadata.Snapshot selected,PublicationPolicy paths,
                UUID outputStorage,String outputDirectory,Map<String,AssetDecisionEngine.AssetSelectionPolicy> selectionPolicies,
                com.unifiedmedia.cms.pipeline.core.SourceFileAction sourceAction) {
            this(formats,sources,extensions,overrides,identityAi,internet,retries,continueOnFailure,requiredFields,correction,
                    selected,paths,outputStorage,outputDirectory,selectionPolicies,sourceAction,com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy.ASK);
        }
        public Request(List<MediaFormat> formats,List<String> sources,List<String> extensions,Map<String,Map<String,Object>> overrides,
                boolean identityAi,boolean internet,int retries,boolean continueOnFailure,List<String> requiredFields,
                BookTaskInformationStage.Correction correction,BookSelectedMetadata.Snapshot selected,PublicationPolicy paths,
                UUID outputStorage,String outputDirectory,Map<String,AssetDecisionEngine.AssetSelectionPolicy> selectionPolicies) {
            this(formats,sources,extensions,overrides,identityAi,internet,retries,continueOnFailure,requiredFields,correction,
                    selected,paths,outputStorage,outputDirectory,selectionPolicies,com.unifiedmedia.cms.pipeline.core.SourceFileAction.NONE,com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy.ASK);
        }
        public Request {
            sourceAction=sourceAction==null?com.unifiedmedia.cms.pipeline.core.SourceFileAction.NONE:sourceAction;
            targetConflictPolicy=targetConflictPolicy==null?com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy.ASK:targetConflictPolicy;
            formats=List.copyOf(formats);sources=List.copyOf(sources);extensions=List.copyOf(extensions);
            overrides=Map.copyOf(overrides);requiredFields=List.copyOf(requiredFields);selectionPolicies=Map.copyOf(selectionPolicies);
            if(formats.isEmpty()||new HashSet<>(formats).size()!=formats.size()
                    ||new HashSet<>(sources).size()!=sources.size()||new HashSet<>(extensions).size()!=extensions.size())
                throw new IllegalArgumentException("本次格式或插件选择无效");
            var selectedIds=new HashSet<>(sources);selectedIds.addAll(extensions);
            if(!selectedIds.containsAll(overrides.keySet()))throw new IllegalArgumentException("配置不属于本次选择的插件");
            if(retries<0||retries>10)throw new IllegalArgumentException("来源重试次数须在0～10之间");
            if(selected!=null&&(correction!=null||identityAi||internet||!sources.isEmpty()))
                throw new IllegalArgumentException("选定资料后不能再次识别身份或查询资料");
        }
        @Override public String toString() { return "BookRunRequest"; }
    }

    /** Persist privately with the run. The UI receives outcomes, not this configuration object. */
    public record Analysis(boolean recognizeFragments,boolean compareTexts,List<ConfirmedFragments.Part> fragments) {
        public Analysis(boolean recognizeFragments,boolean compareTexts){this(recognizeFragments,compareTexts,List.of());}
        public Analysis {fragments=fragments==null?List.of():List.copyOf(fragments);}
        public ConfirmedFragments.Part fragmentFor(String path){return recognizeFragments?fragments.stream().filter(f->f.path().equals(path)).findFirst().orElse(null):null;}
    }
    public record Plan(int version,List<BookTaskContentWorkflow.Plan> content,
                       BookTaskPublicationWorkflow.Plan publication,boolean continueOnFailure,Analysis analysis) {
        public Plan(int version,List<BookTaskContentWorkflow.Plan> content,BookTaskPublicationWorkflow.Plan publication,boolean continueOnFailure) {
            this(version,content,publication,continueOnFailure,new Analysis(false,false));
        }
        public Plan {
            analysis=analysis==null?new Analysis(false,false):analysis;
            content=List.copyOf(content);Objects.requireNonNull(publication);
            if(version!=1||content.isEmpty()||content.stream().map(item->item.information().plugins().format()).distinct().count()!=content.size())
                throw new IllegalArgumentException("固定整理方案版本或格式无效");
        }
        public BookTaskContentWorkflow.Plan forFormat(MediaFormat format) {
            return content.stream().filter(item->item.information().plugins().format()==format).findFirst()
                    .orElseThrow(()->new IllegalArgumentException("本次运行未启用此文件格式"));
        }
        @Override public String toString() { return "FixedBookRunPlan[v="+version+"]"; }
    }
    public record Frozen(Plan plan,Map<String,Object> privateConnections) {
        public Frozen { Objects.requireNonNull(plan);privateConnections=Map.copyOf(privateConnections); }
        @Override public String toString() { return "FrozenBookRun"; }
    }

    public Frozen freeze(Request request,Map<String,Object> configs) {
        var sourceOverrides=new LinkedHashMap<String,Map<String,Object>>();
        request.sources().forEach(id->{if(request.overrides().containsKey(id))sourceOverrides.put(id,request.overrides().get(id));});
        var sourcePlan=metadata.freeze(request.sources(),sourceOverrides,request.retries(),request.continueOnFailure());
        var available=plugins.captureBookExtensions();
        var supplementPlans=new ArrayList<BookSupplementConfiguration.Plan>();
        var imagePlans=new ArrayList<com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe>();
        var modelUses=new ArrayList<AiCapabilityService.ModelUse>();
        var searchConsumers=new LinkedHashSet<String>();
        // Preserve order within each business stage. Images always consume final registered metadata.
        for(var id:request.extensions()) {
            var capability=available.get(id);
            if(capability==null)throw new IllegalArgumentException("选定的整理插件不可用");
            var overrides=request.overrides().getOrDefault(id,Map.of());
            if(capability.plugin() instanceof BookImagePlugin image) {
                var recipe=images.freeze(image.recipeId(),overrides);
                if(!recipe.pluginId().equals(capability.pluginId())||!recipe.pluginVersion().equals(capability.version()))
                    throw new IllegalStateException("封面插件在配置期间发生变化");
                imagePlans.add(recipe);
            } else {
                var plan=supplements.freeze(id,overrides);
                supplementPlans.add(plan);modelUses.addAll(supplements.modelUses(plan));
                searchConsumers.addAll(supplements.searchConsumers(plan));
            }
        }
        var content=new ArrayList<BookTaskContentWorkflow.Plan>();
        for(var format:request.formats()) {
            var read=information.freeze(format,request.identityAi());
            if(!read.model().isBlank())modelUses.add(new AiCapabilityService.ModelUse(read.plugins().identityPlugin(),read.model(),true));
            content.add(new BookTaskContentWorkflow.Plan(read,sourcePlan,request.correction(),request.selected(),
                    request.internet(),supplementPlans,request.requiredFields()));
        }
        var publication=new BookTaskPublicationWorkflow.Plan(imagePlans,request.paths(),request.outputStorage(),
                request.outputDirectory(),request.selectionPolicies(),
                routing.templateForTarget(request.outputStorage(),request.outputDirectory(),"BOOK"),request.sourceAction(),request.targetConflictPolicy());
        var connectionInputs=new LinkedHashMap<>(Objects.requireNonNull(configs));
        var options=new LinkedHashMap<String,Object>();
        if(configs.get(PipelineKeys.PRODUCT_OPTIONS) instanceof Map<?,?> existing)
            existing.forEach((key,value)->{if(!(key instanceof String text))throw new IllegalArgumentException("整理配置键无效");options.put(text,value);});
        options.put(BuiltInProductCatalog.OPTION_INTERNET,request.internet());
        connectionInputs.put(PipelineKeys.PRODUCT_OPTIONS,options);
        var connections=internet.freezeRun(connectionInputs);
        connections=ai.freezeRun(connections,modelUses.stream().distinct().toList());
        connections=search.freezeRun(connections,List.copyOf(searchConsumers));
        return new Frozen(new Plan(1,content,publication,request.continueOnFailure(),new Analysis(
                Boolean.TRUE.equals(options.get(BuiltInProductCatalog.OPTION_RECOGNIZE_FRAGMENTS)),
                Boolean.TRUE.equals(options.get(BuiltInProductCatalog.OPTION_COMPARE_TEXTS)),
                new com.fasterxml.jackson.databind.ObjectMapper().convertValue(configs.getOrDefault(ConfirmedFragments.KEY,List.of()),
                        new com.fasterxml.jackson.core.type.TypeReference<List<ConfirmedFragments.Part>>(){}))),connections);
    }
}
