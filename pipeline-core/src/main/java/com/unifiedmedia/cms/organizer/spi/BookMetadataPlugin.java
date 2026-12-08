package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.FieldValue;
import com.unifiedmedia.cms.pipeline.core.SourceArbitrationRequest;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import org.pf4j.ExtensionPoint;
import java.util.*;
import java.util.function.Supplier;

/** Direct source lookup. Credentials are leased for this call, never frozen in a plan. */
public interface BookMetadataPlugin extends ExtensionPoint {
    String sourceId();
    Declaration declaration();
    Result lookup(Input input) throws Exception;
    /** Each attempt owns and releases its configuration lease. Custom sources may consume declared settings. */
    default Result lookupConfigured(Input input, com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration configuration) throws Exception {
        if (!Set.of(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.SOURCE_PRIORITY_KEY).containsAll(configuration.values().keySet())
                || !Set.of("cookie").containsAll(configuration.credentialKeys()))
            throw new IllegalArgumentException("资料来源未实现声明的查询配置");
        return lookup(input);
    }
    /** Business configuration, not graph ports or node metadata. */
    record Declaration(String configurationId,String name,boolean providesCover,PluginConfigurationSpec configuration,Set<String> taskOnlyKeys,String category,boolean defaultEnabled) {
        public Declaration(String configurationId,String name,boolean providesCover,PluginConfigurationSpec configuration,Set<String> taskOnlyKeys) {
            this(configurationId,name,providesCover,configuration,taskOnlyKeys,null,false);
        }
        public Declaration {
            // Stable persisted settings identity, not a class name to resolve or execute.
            if(configurationId==null || !configurationId.matches("[A-Za-z][A-Za-z0-9_.-]{0,127}"))
                throw new IllegalArgumentException("资料来源配置标识无效");
            if(name==null || name.isBlank() || name.length()>200)throw new IllegalArgumentException("资料来源名称无效");
            Objects.requireNonNull(configuration);taskOnlyKeys=Set.copyOf(taskOnlyKeys);
            var keys=new HashSet<String>();configuration.fields().forEach(field->keys.add(field.key()));
            if(!keys.containsAll(taskOnlyKeys))throw new IllegalArgumentException("单次资料配置未声明");
            if(category!=null && category.isBlank()) category=null;
        }
        public PluginConfigurationSpec globalConfiguration() {
            var required=new HashSet<>(configuration.required());required.removeAll(taskOnlyKeys);
            return new PluginConfigurationSpec(configuration.fields().stream()
                    .filter(field->!taskOnlyKeys.contains(field.key())).toList(),required);
        }
    }
    enum Status { FOUND, NOT_FOUND, NEEDS_SELECTION, ERROR }
    record Input(String title, String author, String isbn, String externalId,
                 MetadataLookupCache cache, Supplier<PipelineResolvedSecret> credential,
                 Runnable cancellationCheckpoint,
                 Supplier<com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration> configuration) {
        public Input(String title, String author, String isbn, String externalId, MetadataLookupCache cache,
                     Supplier<PipelineResolvedSecret> credential, Runnable cancellationCheckpoint) {
            this(title,author,isbn,externalId,cache,credential,cancellationCheckpoint,
                    () -> new com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration(Map.of(),Map.of()));
        }
        public Input {
            Objects.requireNonNull(cache);
            Objects.requireNonNull(credential);
            Objects.requireNonNull(cancellationCheckpoint);
            Objects.requireNonNull(configuration);
        }
    }
    record Result(Status status, Map<String, FieldValue> fields, String coverUrl,
                  boolean complete, List<String> warnings, SourceArbitrationRequest selection) {
        public Result {
            Objects.requireNonNull(status);
            fields = Map.copyOf(fields);
            warnings = List.copyOf(warnings);
            if ((status == Status.NEEDS_SELECTION) != (selection != null))
                throw new IllegalArgumentException("Selection must belong to an ambiguous lookup");
            if (status != Status.FOUND && (!fields.isEmpty() || coverUrl != null || complete))
                throw new IllegalArgumentException("Unmatched lookup cannot contain adopted metadata");
        }
    }
}
