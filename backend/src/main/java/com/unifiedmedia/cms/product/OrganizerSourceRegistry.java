package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

/** A single registry snapshot determines discoverable automatic sources and their binding. */
@Service @RequiredArgsConstructor
public class OrganizerSourceRegistry {
    private final Pf4jPluginManager plugins;
    /** Public product formats come from executable direct readers, not retired graph port declarations. */
    public Set<MediaFormat> inputFormats() {
        return plugins.captureBookReaders().formats();
    }
    public record Identity(String pluginId, String version, com.unifiedmedia.cms.organizer.spi.BookPluginSettings settings) {}
    public List<Identity> identities() {
        var result = new TreeMap<String,Identity>();
        for (var capability : plugins.captureBookIdentities()) {
            var identity = new Identity(capability.pluginId(),capability.version(),capability.plugin().settings());
            var previous = result.putIfAbsent(identity.settings().id(),identity);
            if (previous != null && !previous.equals(identity))
                throw new IllegalStateException("基础信息配置声明冲突");
        }
        return List.copyOf(result.values());
    }
    public record Extension(String id,String nodeType,String pluginId,String name,String description,
                            com.unifiedmedia.cms.organizer.spi.BookExtension implementation) {
        public boolean image(){return implementation instanceof com.unifiedmedia.cms.organizer.spi.BookImagePlugin;}
    }
    public List<Extension> extensions(){
        var result=new TreeMap<String,Extension>();
        plugins.captureBookExtensions().forEach((id,capability)->{
            var extension=capability.plugin();var declaration=extension.declaration();
            result.put(id,new Extension(id,extension.settings().id(),capability.pluginId(),
                    declaration.name(),declaration.description(),extension));
        });
        return List.copyOf(result.values());
    }
    public record Source(String id, String name, String pluginId, String nodeType, boolean enabledByDefault, boolean hasCover, String category) {
        public Source(String id, String name, String pluginId, String nodeType, boolean enabledByDefault, boolean hasCover) {
            this(id, name, pluginId, nodeType, enabledByDefault, hasCover, null);
        }
        public String capabilityId() { return "metadata." + (enabledByDefault ? id : pluginId + "." + id); }
    }
    public List<Source> current() {
        var sources = new TreeMap<String, Source>();
        plugins.captureBookMetadata().forEach((id, capability) -> {
            var declaration=capability.plugin().declaration();
            String owner=capability.pluginId(),type=declaration.configurationId();
            if(!owner.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,511}")) throw new IllegalStateException("图书来源插件标识不合法");
            boolean defaultOn = declaration.defaultEnabled();
            if (sources.putIfAbsent(id, new Source(id, declaration.name(), owner, type, defaultOn, declaration.providesCover(), declaration.category())) != null)
                throw new IllegalStateException("图书来源标识重复");
        });
        return List.copyOf(sources.values());
    }
}
