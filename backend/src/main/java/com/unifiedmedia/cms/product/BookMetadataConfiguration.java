package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.springframework.stereotype.Service;
import java.util.*;

/** Capture source settings at submission, then bind extracted identity without rereading settings. */
@Service
public final class BookMetadataConfiguration {
    private final Pf4jPluginManager plugins;
    private final NodeDefaultSettingsService settings;

    public BookMetadataConfiguration(Pf4jPluginManager plugins, NodeDefaultSettingsService settings) {
        this.plugins = plugins;
        this.settings = settings;
    }

    public record Source(BookMetadataStage.SourcePlan plugin, int priority, Map<String,Object> values,
                         Map<String,Map<String,Object>> credentials) {
        public Source {
            // Share the validation and defensive copy used by persisted lookup checkpoints.
            var validated = new BookMetadataLookupPlan.Query(plugin,null,null,null,null,priority,values,credentials);
            values=validated.values();credentials=validated.credentials();
        }
        @Override public String toString() { return "FrozenMetadataSource"; }
    }

    public record Plan(List<Source> sources) {
        public Plan {
            sources = List.copyOf(sources);
            if (sources.stream().map(source -> source.plugin().sourceId()).distinct().count() != sources.size())
                throw new IllegalArgumentException("资料来源不能重复");
        }

        public BookMetadataLookupPlan lookup(String title, String author, String isbn, Map<String,String> externalIds) {
            Objects.requireNonNull(externalIds);
            var ids = sources.stream().map(source -> source.plugin().sourceId()).toList();
            if (!ids.containsAll(externalIds.keySet()))
                throw new IllegalArgumentException("指定作品不属于本次资料来源");
            return new BookMetadataLookupPlan(sources.stream().map(source -> new BookMetadataLookupPlan.Query(
                    source.plugin(),title,author,isbn,externalIds.get(source.plugin().sourceId()),
                    source.priority(),source.values(),source.credentials())).toList());
        }
        @Override public String toString() { return "FrozenMetadataSources[count=" + sources.size() + "]"; }
    }

    public Plan freeze(List<String> orderedSources, Map<String,Map<String,Object>> overrides) {
        return freeze(orderedSources, overrides, 0, false);
    }

    public Plan freeze(List<String> orderedSources, Map<String,Map<String,Object>> overrides,
                       int retries, boolean continueOnFailure) {
        if (retries < 0 || retries > 10) throw new IllegalArgumentException("来源重试次数须在0～10之间");
        Objects.requireNonNull(overrides);
        if (!orderedSources.containsAll(overrides.keySet()))
            throw new IllegalArgumentException("配置覆盖不属于本次资料来源");
        var available = plugins.captureBookMetadata();
        if (new HashSet<>(orderedSources).size() != orderedSources.size())
            throw new IllegalArgumentException("资料来源不能重复");
        var result = new ArrayList<Source>();
        for (var id : orderedSources) {
            var capability = available.get(id);
            if (capability == null) throw new IllegalArgumentException("资料来源不可用: " + id);
            var frozen = settings.freezeBook(capability.plugin().declaration().configurationId(),overrides.getOrDefault(id,Map.of()));
            if (!capability.pluginId().equals(frozen.pluginId()) || !capability.version().equals(frozen.version()))
                throw new IllegalStateException("资料来源配置期间插件版本已变化");
            var specification=capability.plugin().declaration().globalConfiguration();
            specification.values(frozen.values());
            var secretKeys=specification.fields().stream().filter(ConfigFieldDef::sensitive).map(ConfigFieldDef::key).collect(java.util.stream.Collectors.toSet());
            if(!secretKeys.containsAll(frozen.credentials().keySet()))throw new IllegalArgumentException("资料来源凭据未声明");
            specification.validateRequired(frozen.values(),frozen.credentials().keySet());
            int priority;
            try { priority = new java.math.BigDecimal(Objects.toString(
                    frozen.values().getOrDefault(ConfigFieldDef.SOURCE_PRIORITY_KEY,0))).intValueExact(); }
            catch (ArithmeticException | NumberFormatException error) {
                throw new IllegalArgumentException("资料来源优先级必须为整数",error);
            }
            result.add(new Source(new BookMetadataStage.SourcePlan(id,capability.pluginId(),capability.version(),retries+1,continueOnFailure,capability.plugin().declaration().name()),
                    priority,frozen.values(),frozen.credentials()));
        }
        return new Plan(result);
    }
}
