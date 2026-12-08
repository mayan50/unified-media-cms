package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService;
import com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.FrozenBookSettings;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import org.springframework.stereotype.Service;
import java.util.*;

/** Frozen inputs to the fixed information stage, captured before the run starts. */
@Service
public final class BookInformationConfiguration {
    private final BookInformationStage information;
    private final Pf4jPluginManager plugins;
    private final NodeDefaultSettingsService settings;
    public BookInformationConfiguration(BookInformationStage information,Pf4jPluginManager plugins,NodeDefaultSettingsService settings) {
        this.information=information;this.plugins=plugins;this.settings=settings;
    }
    public record Plan(BookInformationStage.Plan plugins,FrozenBookSettings reader,FrozenBookSettings identity) {
        public Plan {
            Objects.requireNonNull(plugins);Objects.requireNonNull(reader);Objects.requireNonNull(identity);
            if(!plugins.readerPlugin().equals(reader.pluginId())||!plugins.readerVersion().equals(reader.version())
                    ||!plugins.identityPlugin().equals(identity.pluginId())||!plugins.identityVersion().equals(identity.version()))
                throw new IllegalArgumentException("读取配置与插件版本不一致");
            // These capabilities use host-managed AI, never reader/identity credential injection.
            if(!reader.credentials().isEmpty()||!identity.credentials().isEmpty())
                throw new IllegalArgumentException("读取与基础提取不接受独立凭据");
        }
        public String model(){return Objects.toString(identity.values().get("aiModel"),"");}
        @Override public String toString(){return "FrozenBookInformationConfiguration";}
    }
    public Plan freeze(MediaFormat format,boolean useIdentityAi) {
        var plan=information.plan(format);
        var reader=plugins.captureBookReaders().require(format);
        var identity=plugins.requireBookIdentity(format);
        return new Plan(plan,settings.freezeBook(reader.reader().settings().id(),Map.of()),
                settings.freezeBook(identity.plugin().settings().id(),useIdentityAi?Map.of():Map.of("aiModel","")));
    }
}
