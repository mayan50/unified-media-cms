package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.dto.PipelineJobResponse;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.payload.PipelineKeys;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.service.PipelineJobService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Product 层入口：普通用户只描述任务，不接触 Template/Graph/内部发布节点。
 */
@Service
@RequiredArgsConstructor
public class ProductService {

    private final BuiltInProductCatalog catalog;
    private final PipelineJobService jobService;
    private final StorageNodeRepository storageNodeRepository;
    private final com.unifiedmedia.cms.content.BookContentLocation resourceLocation;
    private final com.unifiedmedia.cms.service.SettingsService settingsService;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;
    private final com.unifiedmedia.cms.pipeline.engine.JobSourceScanner sourceScanner;
    private final com.unifiedmedia.cms.plugin.NodeDefaultSettingsService nodeDefaults;
    private final OrganizerCapabilityService capabilities;
    @org.springframework.beans.factory.annotation.Autowired
    private OrganizerInternetService internet;
    @org.springframework.beans.factory.annotation.Autowired
    private com.unifiedmedia.cms.plugin.InternetMetadataSettingsService internetSettings;
    @org.springframework.beans.factory.annotation.Autowired
    private FileRecognitionService recognition;
    @org.springframework.beans.factory.annotation.Autowired
    private OrganizerMetadataChoices metadataChoices;

    @org.springframework.beans.factory.annotation.Autowired
    private OrganizerInputPreviewService inputPreviews;

    public record Submission(UUID jobId,UUID runId,String status,List<String> warnings) { }

    /** 单事务保存作业和运行；Controller 仅在本方法提交后派发既有执行器。 */
    @Transactional
    public Submission submit(String productId,ProductJobRequest request) {
        return submit(productId,request,com.unifiedmedia.cms.entity.RunTriggerType.MANUAL);
    }

    @Transactional
    public Submission submit(String productId,ProductJobRequest request,com.unifiedmedia.cms.entity.RunTriggerType trigger) {
        var job=createJob(productId,request);
        var run=jobService.startRun(job.id(),trigger);
        Object raw=job.jobConfigs().get("productWarnings");
        List<String> warnings=raw instanceof List<?> list ? list.stream().map(Object::toString).toList() : List.of();
        return new Submission(job.id(),run.getId(),run.getStatus().name(),warnings);
    }

    public Map<String,Object> defaultPolicy() {
        var setting=settingsService.getSetting("organizer_policy");
        if (setting.isEmpty()) return Map.of("retries",3,"exhausted","continue",
                BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY,com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy.ASK.name());
        try {
            var raw=mapper.readValue(setting.get().getSettingValue(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
            Object original=raw.getOrDefault("retries",3);
            int stored=new java.math.BigDecimal(original.toString()).intValueExact();
            if(!(original instanceof Number)||stored<0||stored==Integer.MAX_VALUE)throw new IllegalArgumentException();
            var readable=new LinkedHashMap<>(raw);readable.put("retries",Math.min(stored,10));
            var normalized=catalog.normalizeOptions(readable);
            // Existing saved values remain visible/editable; never silently rewrite a user's setting.
            return Map.of("retries",stored,"exhausted",normalized.get("exhausted"),
                    BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY,normalized.get(BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY));
        } catch (Exception e) { throw new IllegalStateException("统一失败策略配置不合法，请检查设置"); }
    }

    private Map<String,Object> savedCapabilities() {
        var setting=settingsService.getSetting("organizer_capabilities");
        if(setting.isEmpty()) return Map.of();
        try {
            Map<String,Object> saved=mapper.readValue(setting.get().getSettingValue(),new com.fasterxml.jackson.core.type.TypeReference<>(){});
            for(var entry:saved.entrySet())
                if(!(entry.getKey().equals(BuiltInProductCatalog.OPTION_AI_ANALYSIS)||entry.getKey().equals(BuiltInProductCatalog.OPTION_IDENTITY_AI)||entry.getKey().matches("(?:metadata|extension)\\.[A-Za-z0-9][A-Za-z0-9._-]{0,1023}"))||!(entry.getValue() instanceof Boolean))
                    throw new IllegalArgumentException();
            return saved;
        } catch(Exception invalid) { throw new IllegalStateException("整理默认来源配置不可读取，请检查整理设置"); }
    }
    public Map<String,Object> organizerSettings() {
        var sources=catalog.sources();
        var saved=savedCapabilities();
        var selected=new LinkedHashMap<String,Object>();
        boolean identityAiEnabled=!Boolean.FALSE.equals(saved.get(BuiltInProductCatalog.OPTION_IDENTITY_AI));
        selected.put(BuiltInProductCatalog.OPTION_IDENTITY_AI,identityAiEnabled);
        catalog.extensions().forEach(extension->selected.put(extension.id(),saved.getOrDefault(extension.id(),false)));
        sources.forEach(source->selected.put(source.capabilityId(),saved.getOrDefault(source.capabilityId(),source.enabledByDefault())));
        var result=new LinkedHashMap<String,Object>(defaultPolicy());
        result.put("capabilities",selected);
        result.put(BuiltInProductCatalog.OPTION_IDENTITY_AI,identityAiEnabled);
        result.put("sourcePriorities",sourcePriorities());
        result.put("extensionOrder",extensionOrder());
        result.putAll(analysisOptions());
        result.put("inputFormats",catalog.inputFormats().stream().map(Enum::name).sorted().toList());
        result.put("internetSupplement",internet==null?com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy.defaults():internet.policy());
        return result;
    }
    private Map<String,Object> sourcePriorities() {
        var result=new LinkedHashMap<String,Object>();
        for(var source:catalog.sources()) {
            var view=nodeDefaults.view(source.pluginId(),source.nodeType());
            result.put(source.capabilityId(),view==null?0:view.values().getOrDefault("sourcePriority",0));
        }
        savedSourcePriorities().forEach((key,value)->{if(result.containsKey(key)) result.put(key,value);});
        return result;
    }
    private List<String> extensionOrder(){
        var current=catalog.extensions().stream().map(OrganizerSourceRegistry.Extension::id).toList();
        var row=settingsService.getSetting("organizer_extension_order");var result=new java.util.ArrayList<String>();
        if(row.isPresent())try{
            var stored=mapper.readValue(row.get().getSettingValue(),new com.fasterxml.jackson.core.type.TypeReference<List<String>>(){});
            for(String id:stored)if(current.contains(id)&&!result.contains(id))result.add(id);
        }catch(Exception invalid){throw new IllegalStateException("整理扩展顺序无法读取");}
        current.forEach(id->{if(!result.contains(id))result.add(id);});return List.copyOf(result);
    }
    private Map<String,Object> analysisOptions() {
        var result=new LinkedHashMap<String,Object>();
        result.put(BuiltInProductCatalog.OPTION_RECOGNIZE_FRAGMENTS,true);
        result.put(BuiltInProductCatalog.OPTION_COMPARE_TEXTS,true);
        var row=settingsService.getSetting("organizer_analysis");
        if(row.isPresent())try {
            Map<String,Object> stored=mapper.readValue(row.get().getSettingValue(),new com.fasterxml.jackson.core.type.TypeReference<>(){});
            if(!result.keySet().containsAll(stored.keySet())||stored.values().stream().anyMatch(value->!(value instanceof Boolean)))
                throw new IllegalArgumentException();
            result.putAll(stored);
        }catch(Exception invalid){throw new IllegalStateException("分段与正文比较配置无法读取，请检查整理设置");}
        return result;
    }
    private Map<String,Object> savedSourcePriorities() {
        var row=settingsService.getSetting("organizer_source_priorities");
        if(row.isEmpty()) return Map.of();
        try {
            Map<String,Object> saved=mapper.readValue(row.get().getSettingValue(),new com.fasterxml.jackson.core.type.TypeReference<>(){});
            for(var entry:saved.entrySet()) {
                if(!entry.getKey().matches("metadata\\.[A-Za-z0-9][A-Za-z0-9._-]{0,1023}")
                        ||!(entry.getValue() instanceof Integer value)||value < -1000||value > 1000)
                    throw new IllegalArgumentException();
            }
            return saved;
        }catch(Exception invalid){throw new IllegalStateException("来源优先级配置不可读取，请检查整理设置");}
    }
    @Transactional
    public Map<String,Object> saveOrganizerSettings(Map<String,Object> request) {
        if(request==null||!java.util.Set.of("capabilities","retries","exhausted",BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY,"sourcePriorities","internetSupplement","extensionOrder","internetConfiguration",BuiltInProductCatalog.OPTION_RECOGNIZE_FRAGMENTS,BuiltInProductCatalog.OPTION_COMPARE_TEXTS).containsAll(request.keySet())
                ||!(request.get("capabilities") instanceof Map<?,?> selected)) throw new IllegalArgumentException("整理设置结构不合法");
        com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.View savedInternet=null;
        if(request.containsKey("internetConfiguration")){
            if(!(request.get("internetConfiguration") instanceof Map<?,?>))throw new IllegalArgumentException("互联网补充配置结构不合法");
            var configuration=mapper.convertValue(request.get("internetConfiguration"),com.unifiedmedia.cms.plugin.InternetMetadataSettingsService.Configuration.class);
            savedInternet=internetSettings.save(configuration);
        }
        for(var extension:catalog.extensions())if(Boolean.TRUE.equals(selected.get(extension.id()))&&!capabilities.check(extension.id()).configured())
            throw new IllegalArgumentException(extension.name()+"：请先完成插件及依赖配置");
        var sourceDefinitions=catalog.sources();
        if(request.containsKey("sourcePriorities")) {
            if(!(request.get("sourcePriorities") instanceof Map<?,?> priorities)) throw new IllegalArgumentException("来源优先级配置不合法");
            var checked=new LinkedHashMap<String,Object>(savedSourcePriorities());
            for(var entry:priorities.entrySet()) {
                var source=sourceDefinitions.stream().filter(s->s.capabilityId().equals(entry.getKey())).findFirst().orElseThrow(()->new IllegalArgumentException("不支持的元数据来源"));
                checked.put(source.capabilityId(),nodeDefaults.validateProductOverrides(source.nodeType(),Map.of("sourcePriority",entry.getValue())).get("sourcePriority"));
            }
            settingsService.saveSetting("organizer_source_priorities",checked);
        }
        var raw=new LinkedHashMap<String,Object>();
        for(var entry:selected.entrySet()) {
            if(!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("整理设置结构不合法");
            raw.put(key,entry.getValue());
        }
        raw.put("retries",request.get("retries"));raw.put("exhausted",request.get("exhausted"));
        raw.put(BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY,request.getOrDefault(
                BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY,
                defaultPolicy().get(BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY)));
        raw.put("extensionOrder",request.getOrDefault("extensionOrder",extensionOrder()));
        var analysis=analysisOptions();
        analysis.forEach((key,value)->raw.put(key,request.getOrDefault(key,value)));
        var normalized=catalog.normalizeOptions(raw,sourceDefinitions);
        var saved=new LinkedHashMap<String,Object>(savedCapabilities());
        saved.replaceAll((key,value)->key.startsWith("extension.")&&catalog.extensions().stream().noneMatch(extension->extension.id().equals(key))?false:value);
        normalized.forEach((key,value)->{if(key.equals(BuiltInProductCatalog.OPTION_AI_ANALYSIS)||key.equals(BuiltInProductCatalog.OPTION_IDENTITY_AI)||key.startsWith("metadata.")||key.startsWith("extension.")) saved.put(key,value);});
        settingsService.saveSetting("organizer_extension_order",normalized.get("extensionOrder"));
        var savedAnalysis=new LinkedHashMap<String,Object>();
        analysis.keySet().forEach(key->savedAnalysis.put(key,normalized.get(key)));
        settingsService.saveSetting("organizer_analysis",savedAnalysis);
        settingsService.saveSetting("organizer_capabilities",saved);
        // Discovery history, not another configuration copy: identify a removed selected image producer.
        var imageCatalog=new LinkedHashMap<String,String>();
        settingsService.getSetting("organizer_image_catalog").ifPresent(row->{try{imageCatalog.putAll(mapper.readValue(row.getSettingValue(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,String>>(){}));}
            catch(Exception invalid){throw new IllegalStateException("图片补充插件目录记录不可读取");}});
        catalog.extensions().stream().filter(OrganizerSourceRegistry.Extension::image).forEach(extension->imageCatalog.put(extension.id(),extension.name()));
        settingsService.saveSetting("organizer_image_catalog",imageCatalog);
        settingsService.saveSetting("organizer_policy",Map.of(
                "retries",normalized.get("retries"),
                "exhausted",normalized.get("exhausted"),
                BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY,normalized.get(BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY)));
        if(request.containsKey("internetSupplement"))internet.save(request.get("internetSupplement"));
        var result=new LinkedHashMap<String,Object>(organizerSettings());
        if(savedInternet!=null)result.put("internetConfiguration",savedInternet.configuration());
        return result;
    }

    public List<ProductDefinition> listProducts() {
        return catalog.list();
    }

    public ProductDefinition getProduct(String productId) {
        return catalog.find(productId)
                .orElseThrow(() -> new IllegalArgumentException("未知成品: " + productId));
    }

    @Transactional
    public PipelineJobResponse createJob(String productId, ProductJobRequest request) {
        ProductDefinition product = getProduct(productId);
        if (request == null || request.input() == null
                || request.input().storageNodeId() == null
                || request.input().path() == null
                || request.input().path().isBlank()) {
            throw new IllegalArgumentException("请选择要处理的输入位置");
        }

        StorageNode inputNode = storageNodeRepository.findById(request.input().storageNodeId())
                .orElseThrow(() -> new IllegalArgumentException("输入存储不存在"));
        if (Boolean.TRUE.equals(inputNode.getIsMaintaining())) {
            throw new IllegalArgumentException("输入存储正在维护，暂时不能处理");
        }

        if(request.directoryPreviewId()!=null && request.selectedPaths()!=null)
            throw new IllegalArgumentException("目录预览不能与手动文件选择混用");
        // 预览只作确认凭据（快照存在、未过期、位置一致）；采样预览不代表全量，真实输入清单改为提交时现场全量枚举。
        if(request.directoryPreviewId()!=null)inputPreviews.resolve(request.directoryPreviewId(),inputNode,request.input().path());
        var sourceDefinitions=catalog.sources();
        var rawOptions=new LinkedHashMap<String,Object>();
        rawOptions.putAll(analysisOptions());
        var internetPolicy=internet==null?com.unifiedmedia.cms.pipeline.core.MetadataSupplementPolicy.defaults():internet.policy();
        rawOptions.put(BuiltInProductCatalog.OPTION_INTERNET,internetPolicy.enabled());
        rawOptions.put(BuiltInProductCatalog.OPTION_INTERNET_FIELDS,internetPolicy.requiredFields());
        var saved=savedCapabilities();
        if(saved.containsKey(BuiltInProductCatalog.OPTION_AI_ANALYSIS))
            rawOptions.put(BuiltInProductCatalog.OPTION_AI_ANALYSIS,saved.get(BuiltInProductCatalog.OPTION_AI_ANALYSIS));
        if(saved.containsKey(BuiltInProductCatalog.OPTION_IDENTITY_AI))
            rawOptions.put(BuiltInProductCatalog.OPTION_IDENTITY_AI,saved.get(BuiltInProductCatalog.OPTION_IDENTITY_AI));
        sourceDefinitions.forEach(source->{if(saved.containsKey(source.capabilityId()))rawOptions.put(source.capabilityId(),saved.get(source.capabilityId()));});
        if(!"custom".equals(request.options().get("policyMode"))&&saved.entrySet().stream().anyMatch(entry->entry.getKey().startsWith("extension.")
            &&Boolean.TRUE.equals(entry.getValue())&&!Boolean.FALSE.equals(request.options().get(entry.getKey()))
            &&catalog.extensions().stream().noneMatch(extension->extension.id().equals(entry.getKey()))))
            throw new IllegalArgumentException("已选用的补充插件未安装，请恢复插件，或改为自定义本次配置");
        catalog.extensions().forEach(extension->{if(saved.containsKey(extension.id()))rawOptions.put(extension.id(),saved.get(extension.id()));});
        rawOptions.put("extensionOrder",extensionOrder());
        rawOptions.putAll(request.options());
        if(!"custom".equals(request.options().get("policyMode")))rawOptions.putAll(analysisOptions());
        Map<String, Object> options = new LinkedHashMap<>(catalog.normalizeOptions(rawOptions,sourceDefinitions));
        if(request.internetPlan()!=null&&(!"custom".equals(options.get("policyMode"))||!Boolean.TRUE.equals(options.get(BuiltInProductCatalog.OPTION_INTERNET))))throw new IllegalArgumentException("本次互联网配置仅在自定义并启用补充时生效");
        if(request.metadataChoiceId()==null&&request.reuseMetadata()==null
                &&Boolean.TRUE.equals(options.get(BuiltInProductCatalog.OPTION_INTERNET))) {
            if(request.internetPlan()==null) internet.freeze();
            else internet.freeze(request.internetPlan());
        }
        var overrideTypes=new LinkedHashMap<String,String>();
        sourceDefinitions.forEach(source->overrideTypes.put(source.capabilityId(),source.nodeType()));
        catalog.extensions().forEach(extension->overrideTypes.put(extension.id(),extension.nodeType()));
        var overridesByType=new LinkedHashMap<String,Map<String,Object>>();
        for(var entry:request.capabilityOverrides().entrySet()) {
            String type=overrideTypes.get(entry.getKey());
            if(type==null) throw new IllegalArgumentException("整理配置包含不支持的能力");
        }
        String conflictOption = BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY;
        boolean explicitConflictPolicy = request.options().containsKey(conflictOption);
        if ("inherit".equals(options.get("policyMode"))) {
            Object runConflictPolicy = options.get(conflictOption);
            options.putAll(defaultPolicy());
            if (explicitConflictPolicy) options.put(conflictOption, runConflictPolicy);
        } else if (!explicitConflictPolicy) {
            options.put(conflictOption, defaultPolicy().get(conflictOption));
        }
        options=new LinkedHashMap<>(catalog.normalizeOptions(options,sourceDefinitions));
        if(request.metadataChoiceId()!=null||request.reuseMetadata()!=null){
            // An already-adopted bibliography is replayed through the selected-metadata plan:
            // no provider, internet or AI re-query is allowed to silently alter it.
            for(var definition:sourceDefinitions)options.put(definition.capabilityId(),false);
            options.put(BuiltInProductCatalog.OPTION_INTERNET,false);
            options.put(BuiltInProductCatalog.OPTION_AI_ANALYSIS,false);
        }
        List<String> warnings=new java.util.ArrayList<>();
        List<com.unifiedmedia.cms.pipeline.core.VfsFile> entries;
        try { entries=request.directoryPreviewId()!=null?inputPreviews.enumerate(request.input()):sourceScanner.scanFiles(inputNode,request.input().path()); }
        catch (RuntimeException e) { throw new IllegalArgumentException("输入目录无法读取，请检查目录和存储连接"); }
        var supportedFormats=catalog.inputFormats();
        if(request.selectedPaths()!=null)entries=SelectedOrganizerInputs.select(inputNode,entries,request.selectedPaths(),supportedFormats);
        Map<String,Object> manualIdentity=Map.of();
        Map<String,Object> selectedMetadata=Map.of();
        if(!request.identity().isEmpty()||request.metadataChoiceId()!=null||request.reuseMetadata()!=null){
            if(request.selectedPaths()==null||entries.size()!=1)throw new IllegalArgumentException("人工纠正或资料复用仅用于明确选中的单个文件，请分别整理");
            var identified=recognition.recognize(new FileRecognitionService.Request(inputNode.getId(),entries.get(0).getRemotePath()));
            if(request.expectedReuseContentHash()!=null && !request.expectedReuseContentHash().equals(identified.contentHash()))
                throw new IllegalArgumentException("原文件内容已变化，未采用选定资料；请刷新后重新确认");
            if(request.metadataChoiceId()!=null){
                var choice=metadataChoices.resolve(request.metadataChoiceId(),inputNode.getId(),entries.get(0).getRemotePath());
                selectedMetadata=Map.of("path",identified.path(),"contentHash",identified.contentHash(),"metadata",mapper.convertValue(choice,Map.class));
            }else if(request.reuseMetadata()!=null){
                // The grant pins the bytes the bibliography was built from. A same-path file replaced
                // before submit must be refused honestly, not silently re-bound to the new bytes.
                // Execution-time adoption still re-checks path+contentHash as the second gate.
                // Re-bind the persisted bibliography to the current input identity. Execution-time
                // adoption re-checks path+contentHash, so a changed file is refused honestly instead
                // of silently replaying stale metadata. No provider or AI call takes place.
                selectedMetadata=Map.of("path",identified.path(),"contentHash",identified.contentHash(),
                        "metadata",mapper.convertValue(request.reuseMetadata(),Map.class));
            }else manualIdentity=com.unifiedmedia.cms.pipeline.payload.ManualIdentityCorrection.freeze(identified.path(),identified.contentHash(),request.identity());
        }
        if (entries.stream().noneMatch(f->supportedFormats.contains(f.getFormat())))
            throw new IllegalArgumentException("所选目录没有当前支持的图书文件，请检查格式和读取插件");
        if (entries.stream().anyMatch(f->!supportedFormats.contains(f.getFormat())))
            warnings.add("目录包含当前不支持的图书输入格式，原文件未修改");
        for(String feature:options.keySet().stream().filter(overrideTypes::containsKey).toList()) {
            if(!Boolean.TRUE.equals(options.get(feature))) continue;
            var source=sourceDefinitions.stream().filter(s->s.capabilityId().equals(feature)).findFirst().orElse(null);
            var readiness=capabilities.check(feature,source);
            if(!readiness.configured()) {
                if(source==null)throw new IllegalArgumentException(readiness.name()+"：配置不可用，请配置插件或关闭本次使用");
                options.put(feature,false);
                warnings.add(readiness.name()+"："+readiness.reason()+"，本次跳过");
            }
        }
        for(var entry:request.capabilityOverrides().entrySet()) {
            if(Boolean.TRUE.equals(options.get(entry.getKey()))) {
                String type=overrideTypes.get(entry.getKey());
                overridesByType.put(type,nodeDefaults.validateProductOverrides(type,entry.getValue()));
            }
        }
        var priorities=sourcePriorities();
        var sourceIds=new java.util.ArrayList<String>();
        var fixedOverrides=new LinkedHashMap<String,Map<String,Object>>();
        for(var source:sourceDefinitions)if(Boolean.TRUE.equals(options.get(source.capabilityId()))) {
            sourceIds.add(source.id());
            var values=new LinkedHashMap<String,Object>();
            values.put("sourcePriority",priorities.get(source.capabilityId()));
            values.putAll(overridesByType.getOrDefault(source.nodeType(),Map.of()));
            fixedOverrides.put(source.id(),values);
        }
        var extensionIds=new java.util.ArrayList<String>();
        for(var id:(List<?>)options.get("extensionOrder"))if(Boolean.TRUE.equals(options.get(id))) {
            String key=(String)id;extensionIds.add(key);
            fixedOverrides.put(key,overridesByType.getOrDefault(overrideTypes.get(key),Map.of()));
        }

        Map<String, Object> jobConfigs = new LinkedHashMap<>();
        if(request.metadataChoiceId()==null&&request.reuseMetadata()==null&&request.internetPlan()!=null)jobConfigs.put(OrganizerInternetService.PLAN,mapper.convertValue(request.internetPlan(),Map.class));
        if(!manualIdentity.isEmpty())jobConfigs.put(com.unifiedmedia.cms.pipeline.payload.ManualIdentityCorrection.KEY,manualIdentity);
        jobConfigs.put(PipelineKeys.PRODUCT_ID, product.id());
        jobConfigs.put("executionMode", "parallel");
        jobConfigs.put(PipelineKeys.METADATA_PERSISTENCE_SCOPE,"TASK");
        jobConfigs.put(PipelineKeys.PRODUCT_OPTIONS, options);
        if(!request.confirmedFragments().isEmpty()) {
            if(!Boolean.TRUE.equals(options.get(BuiltInProductCatalog.OPTION_RECOGNIZE_FRAGMENTS)))throw new IllegalArgumentException("请先开启分段识别，或取消本次分段确认");
            jobConfigs.put(ConfirmedFragments.KEY,mapper.convertValue(ConfirmedFragments.freeze(inputNode.getId(),request.confirmedFragments(),entries),List.class));
        }
        jobConfigs.put("product.inputFormats",supportedFormats.stream().map(Enum::name).sorted().toList());
        if(request.selectedPaths()!=null||request.directoryPreviewId()!=null)jobConfigs.put(SelectedOrganizerInputs.KEY,SelectedOrganizerInputs.freeze(entries));
        jobConfigs.put(PipelineKeys.METADATA_PERSISTENCE_SCOPE,"TASK");
        jobConfigs.put("productWarnings",warnings);
        // 受管阅读产物（如扫描 PDF 的 .pdfbook OCR 结果）留在系统受管资源位置，不再往输出/作品目录写入 .umc/reading；
        // 普通 TXT 直接指向已核验的归档原书。
        var managedReadingTarget=resourceLocation.target();
        var resourceTarget=managedReadingTarget;
        if (request.output()!=null) {
            var targetNode=storageNodeRepository.findById(request.output().storageNodeId())
                    .orElseThrow(() -> new IllegalArgumentException("所选输出存储不存在"));
            if (Boolean.TRUE.equals(targetNode.getIsReadonly()) || Boolean.TRUE.equals(targetNode.getIsMaintaining()))
                throw new IllegalArgumentException("所选输出存储只读或正在维护");
            String outputRoot=com.unifiedmedia.cms.pipeline.storage.StoragePaths.directory(targetNode,request.output().path());
            if("LOCAL".equalsIgnoreCase(targetNode.getProviderType())) {
                try {outputRoot=java.nio.file.Path.of(outputRoot).toRealPath().toString();}
                catch(java.io.IOException failure){throw new IllegalArgumentException("输出目录不存在或不可读取",failure);}
            }
            resourceTarget=new com.unifiedmedia.cms.content.BookContentLocation.Target(targetNode,outputRoot);
        }
        jobConfigs.put(PipelineKeys.PREFERRED_OUTPUT_STORAGE_NODE_ID,resourceTarget.node().getId().toString());
        jobConfigs.put(PipelineKeys.PREFERRED_OUTPUT_DIRECTORY,resourceTarget.directory());
        jobConfigs.put(PipelineKeys.MANAGED_RESOURCE_LOCATION,Map.of(
                "storageNodeId",managedReadingTarget.node().getId().toString(),
                "path",managedReadingTarget.directory()));

        String name = request.name();
        if (name == null || name.isBlank()) {
            name = product.name() + " · " + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS"));
        }

        BookTaskInformationStage.Correction correction=manualIdentity.isEmpty()?null:new BookTaskInformationStage.Correction(
                (String)manualIdentity.get("path"),(String)manualIdentity.get("contentHash"),
                mapper.convertValue(manualIdentity.get("fields"),new com.fasterxml.jackson.core.type.TypeReference<Map<String,String>>(){}));
        BookSelectedMetadata.Snapshot chosen=selectedMetadata.isEmpty()?null:new BookSelectedMetadata.Snapshot(
                (String)selectedMetadata.get("path"),(String)selectedMetadata.get("contentHash"),
                mapper.convertValue(selectedMetadata.get("metadata"),SelectedMetadata.class));
        var fixed=new BookRunConfiguration.Request(supportedFormats.stream().sorted().toList(),sourceIds,extensionIds,fixedOverrides,
                chosen==null&&Boolean.TRUE.equals(options.get(BuiltInProductCatalog.OPTION_IDENTITY_AI)),Boolean.TRUE.equals(options.get(BuiltInProductCatalog.OPTION_INTERNET)),
                ((Number)options.get("retries")).intValue(),"continue".equals(options.get("exhausted")),List.of("title"),
                correction,chosen,com.unifiedmedia.cms.pipeline.core.PublicationPolicy.defaultPolicy(),
                resourceTarget.node().getId(),resourceTarget.directory(),Map.of(),
                com.unifiedmedia.cms.pipeline.core.SourceFileAction.valueOf(request.sourceFileAction()),
                com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy.parseOrDefault(
                        options.get(BuiltInProductCatalog.OPTION_TARGET_CONFLICT_POLICY),
                        com.unifiedmedia.cms.pipeline.core.TargetConflictPolicy.ASK));
        return jobService.submitBookJob(name,request.input().storageNodeId(),
                com.unifiedmedia.cms.pipeline.storage.StoragePaths.directory(inputNode,request.input().path()),jobConfigs,fixed);
    }
}
