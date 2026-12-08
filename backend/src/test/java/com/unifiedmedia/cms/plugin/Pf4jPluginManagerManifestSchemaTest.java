package com.unifiedmedia.cms.plugin;

import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Pf4jPluginManagerManifestSchemaTest {

    @Test
    void rejectsUnknownManifestKey() {
        Properties props = validManifest();
        props.setProperty("plugin.nodes", "SomeNode");

        assertThatThrownBy(() -> Pf4jPluginManager.validateManifestSchema(props, "demo-plugin"))
                .isInstanceOf(PluginMetadataException.class)
                .hasMessageContaining("未知字段")
                .hasMessageContaining("plugin.nodes");
    }

    @Test
    void rejectsMissingRequiredField() {
        Properties props = validManifest();
        props.remove("plugin.description");

        assertThatThrownBy(() -> Pf4jPluginManager.validateManifestSchema(props, "demo-plugin"))
                .isInstanceOf(PluginMetadataException.class)
                .hasMessageContaining("plugin.description");
    }

    @Test
    void rejectsBlankOptionalPluginClass() {
        Properties props = validManifest();
        props.setProperty("plugin.class", "   ");

        assertThatThrownBy(() -> Pf4jPluginManager.validateManifestSchema(props, "demo-plugin"))
                .isInstanceOf(PluginMetadataException.class)
                .hasMessageContaining("plugin.class");
    }

    private static Properties validManifest() {
        Properties props = new Properties();
        props.setProperty("plugin.id", "demo-plugin");
        props.setProperty("plugin.version", "1.0.0");
        props.setProperty("plugin.provider", "unified-media");
        props.setProperty("plugin.name", "Demo");
        props.setProperty("plugin.description", "Demo plugin");
        return props;
    }
}
