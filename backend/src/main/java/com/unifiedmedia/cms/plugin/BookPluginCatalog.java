package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import java.util.*;

/** Management projection of direct business capabilities, never executable nodes. */
public final class BookPluginCatalog {
    private BookPluginCatalog() {}
    public record Capability(String configurationId,String label,String category,boolean configurable,String configurationEditor) {}
    public record Entry(PluginDescriptorSnapshot descriptor,List<Capability> capabilities) {
        public Entry { capabilities=List.copyOf(capabilities); }
    }

    static Map<String,List<Capability>> discover(Pf4jPluginManager manager) {
        var result=new LinkedHashMap<String,List<Capability>>();
        for(var reader:manager.getExtensions(BookReaderPlugin.class))
            add(result,manager,reader,settings(reader.settings(),"读取文件","reading",null));
        for(var identity:manager.getExtensions(BookIdentityPlugin.class))
            add(result,manager,identity,settings(identity.settings(),"提取基础信息","extraction",null));
        for(var chapter:manager.getExtensions(BookChapterPlugin.class))
            add(result,manager,chapter,new Capability(null,"识别章节与目录","reading",false,null));
        for(var source:manager.getExtensions(BookMetadataPlugin.class)) {
            var declaration=source.declaration();
            add(result,manager,source,settings(new BookPluginSettings(declaration.configurationId(),declaration.globalConfiguration()),
                    "查找作品资料","metadata",null));
        }
        for(var extension:manager.getExtensions(BookExtension.class))
            add(result,manager,extension,settings(extension.settings(),extension.declaration().name(),
                    extension instanceof BookImagePlugin?"other":"analysis",extension.configurationEditor()));
        for(var converter:manager.getExtensions(BookConversionPlugin.class))
            add(result,manager,converter,new Capability(null,"转换为 "+converter.outputFormat(),"conversion",false,null));
        for(var provider:manager.getExtensions(WebSearchProvider.class))
            add(result,manager,provider,new Capability(null,"互联网搜索","webSearch",false,null));
        for(var provider:manager.getExtensions(com.unifiedmedia.cms.storage.spi.StorageProviderPlugin.class))
            add(result,manager,provider,new Capability(null,"存储连接","storage",false,null));
        var snapshot=new LinkedHashMap<String,List<Capability>>();
        result.forEach((id,capabilities)->snapshot.put(id,List.copyOf(capabilities)));
        return Map.copyOf(snapshot);
    }
    private static Capability settings(BookPluginSettings settings,String label,String category,String editor) {
        return new Capability(settings.id(),label,category,!settings.schema().fields().isEmpty(),editor);
    }
    private static void add(Map<String,List<Capability>> result,Pf4jPluginManager manager,Object extension,Capability capability) {
        var owner=manager.whichPlugin(extension.getClass());
        if(owner==null||owner.getPluginState()!=org.pf4j.PluginState.STARTED)
            throw new PluginMetadataException("业务能力必须属于已启动的插件包");
        result.computeIfAbsent(owner.getPluginId(),ignored->new ArrayList<>()).add(capability);
    }
}
