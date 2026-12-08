package com.unifiedmedia.cms.pipeline.graph;

import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AiConfigSchemaTest {
    private final PluginConfigurationSpec schema = new PluginConfigurationSpec(List.of(
            ConfigFieldDef.aiModel("model", "模型"),
            ConfigFieldDef.multiSelect("fields", "触发字段", "summary", List.of("summary", "tags"))),
            Set.of());

    @Test void stableModelAndDeclaredListAreAccepted() {
        String model = UUID.randomUUID() + "/model/with/slash";
        assertEquals(Map.of("model", model, "fields", List.of("summary", "tags")),
                schema.values(Map.of("model", model, "fields", List.of("summary", "tags"))));
        assertEquals(Map.of("model", "", "fields", List.of()),
                schema.values(Map.of("model", "", "fields", List.of())));
    }

    @Test void malformedReferencesAndListsCannotBypassPluginValidation() {
        for (Object model : List.of("invented", false, "00000000-0000-0000-0000-000000000000/"))
            assertThrows(IllegalArgumentException.class,
                    () -> schema.values(Map.of("model", model, "fields", List.of())));
        for (Object fields : List.of("summary", List.of("unknown"), List.of("tags", "tags"), List.of(1)))
            assertThrows(IllegalArgumentException.class,
                    () -> schema.values(Map.of("model", "", "fields", fields)));
    }
}
