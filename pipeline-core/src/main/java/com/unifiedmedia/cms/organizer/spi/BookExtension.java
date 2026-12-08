package com.unifiedmedia.cms.organizer.spi;

import org.pf4j.ExtensionPoint;
import java.util.*;

/** Product discovery and configuration, independent of executable graphs and ports. */
public interface BookExtension extends ExtensionPoint {
    enum Requirement { AI, WEB_SEARCH }
    record Declaration(String id, String name, String description, Set<Requirement> requirements) {
        public Declaration {
            if (id == null || !id.matches("[a-z][a-z0-9._-]{0,127}")
                    || !(id.startsWith("extension.") || id.equals("analysis.ai"))
                    || name == null || name.isBlank() || name.length() > 200
                    || description == null || description.length() > 1000)
                throw new IllegalArgumentException("整理扩展声明不合法");
            requirements = Set.copyOf(requirements);
        }
    }
    Declaration declaration();
    BookPluginSettings settings();
    default void validateConfiguration(Map<String,Object> configuration) {
        var schema = settings().schema();
        schema.validateRequired(schema.values(configuration), Set.of());
    }
    default String configurationEditor() { return null; }
}
