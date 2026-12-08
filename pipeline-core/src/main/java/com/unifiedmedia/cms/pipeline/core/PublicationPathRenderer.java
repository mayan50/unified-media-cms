package com.unifiedmedia.cms.pipeline.core;

import java.util.Map;

/** Shared template boundary; the integration layer owns the one rendering grammar. */
@FunctionalInterface
public interface PublicationPathRenderer {
    String render(String template, Map<String, Object> variables);
}
