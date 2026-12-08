package com.unifiedmedia.cms.product;

import java.util.Map;
import java.util.UUID;

/** 普通用户运行成品时需要提供的最小请求。 */
public record ProductJobRequest(
        String name,
        StoragePath input,
        Map<String, Object> options,
        Map<String, Map<String,Object>> capabilityOverrides,
        java.util.List<String> selectedPaths,
        Map<String,String> identity,
        com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Plan internetPlan,
        UUID metadataChoiceId,
        StoragePath output,
        String sourceFileAction,
        java.util.List<ConfirmedFragments.Group> confirmedFragments,
        UUID directoryPreviewId,
        SelectedMetadata reuseMetadata,
        String expectedReuseContentHash) {
    public ProductJobRequest(String name, StoragePath input, Map<String,Object> options, Map<String,Map<String,Object>> overrides,
            java.util.List<String> selectedPaths, Map<String,String> identity, com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Plan internetPlan,
            UUID metadataChoiceId, StoragePath output, String sourceFileAction, java.util.List<ConfirmedFragments.Group> confirmedFragments,
            UUID directoryPreviewId, SelectedMetadata reuseMetadata) {
        this(name,input,options,overrides,selectedPaths,identity,internetPlan,metadataChoiceId,output,sourceFileAction,confirmedFragments,directoryPreviewId,reuseMetadata,null);
    }
    public ProductJobRequest(String name, StoragePath input, Map<String,Object> options, Map<String,Map<String,Object>> overrides,
            java.util.List<String> selectedPaths, Map<String,String> identity, com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Plan internetPlan,
            UUID metadataChoiceId, StoragePath output, String sourceFileAction, java.util.List<ConfirmedFragments.Group> confirmedFragments,
            UUID directoryPreviewId) {
        this(name,input,options,overrides,selectedPaths,identity,internetPlan,metadataChoiceId,output,sourceFileAction,confirmedFragments,directoryPreviewId,null,null);
    }
    public ProductJobRequest(String name, StoragePath input, Map<String,Object> options, Map<String,Map<String,Object>> overrides,
            java.util.List<String> selectedPaths, Map<String,String> identity, com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Plan internetPlan,
            UUID metadataChoiceId, StoragePath output, String sourceFileAction, java.util.List<ConfirmedFragments.Group> confirmedFragments) {
        this(name,input,options,overrides,selectedPaths,identity,internetPlan,metadataChoiceId,output,sourceFileAction,confirmedFragments,null,null);
    }
    public ProductJobRequest(String name,StoragePath input,Map<String,Object> options,Map<String,Map<String,Object>> overrides,
            java.util.List<String> selectedPaths,Map<String,String> identity,com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Plan internetPlan,
            UUID metadataChoiceId,StoragePath output,String sourceFileAction) {
        this(name,input,options,overrides,selectedPaths,identity,internetPlan,metadataChoiceId,output,sourceFileAction,java.util.List.of());
    }

    public ProductJobRequest(String name, StoragePath input, Map<String,Object> options,
            Map<String,Map<String,Object>> overrides, java.util.List<String> selectedPaths,
            Map<String,String> identity, com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Plan internetPlan,
            UUID metadataChoiceId) {
        this(name,input,options,overrides,selectedPaths,identity,internetPlan,metadataChoiceId,null,"NONE");
    }
    public ProductJobRequest {
        confirmedFragments=confirmedFragments==null?java.util.List.of():java.util.List.copyOf(confirmedFragments);
        sourceFileAction=sourceFileAction==null?"NONE":sourceFileAction;
        com.unifiedmedia.cms.pipeline.core.SourceFileAction.valueOf(sourceFileAction);
        identity=com.unifiedmedia.cms.pipeline.payload.ManualIdentityCorrection.validate(identity);
        options = options == null ? Map.of() : Map.copyOf(options);
        selectedPaths = selectedPaths == null ? null : java.util.List.copyOf(selectedPaths);
        if(capabilityOverrides==null) capabilityOverrides=Map.of();
        else {
            var copy=new java.util.LinkedHashMap<String,Map<String,Object>>();
            capabilityOverrides.forEach((key,value)->copy.put(key,Map.copyOf(value)));
            capabilityOverrides=Map.copyOf(copy);
        }
        // Both channels freeze an already-adopted bibliography through the same selected-metadata plan.
        if(reuseMetadata!=null && metadataChoiceId!=null)
            throw new IllegalArgumentException("资料复用不能与刮削候选选择同时使用");
    }
    public ProductJobRequest(String name,StoragePath input,Map<String,Object> options) {
        this(name,input,options,Map.of(),null,Map.of(),null);
    }
    public ProductJobRequest(String name,StoragePath input,Map<String,Object> options,Map<String,Map<String,Object>> overrides) {
        this(name,input,options,overrides,null,Map.of(),null);
    }
    public ProductJobRequest(String name,StoragePath input,Map<String,Object> options,Map<String,Map<String,Object>> overrides,java.util.List<String> selectedPaths){this(name,input,options,overrides,selectedPaths,Map.of(),null);}
    public ProductJobRequest(String name,StoragePath input,Map<String,Object> options,Map<String,Map<String,Object>> overrides,java.util.List<String> selectedPaths,Map<String,String> identity){this(name,input,options,overrides,selectedPaths,identity,null);}
    public ProductJobRequest(String name,StoragePath input,Map<String,Object> options,Map<String,Map<String,Object>> overrides,java.util.List<String> selectedPaths,Map<String,String> identity,com.unifiedmedia.cms.plugin.InternetMetadataExtractionService.Plan internetPlan){this(name,input,options,overrides,selectedPaths,identity,internetPlan,null);}

    public record StoragePath(UUID storageNodeId, String path) {
    }
}
