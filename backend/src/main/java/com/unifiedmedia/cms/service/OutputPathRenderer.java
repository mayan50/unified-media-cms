package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.pipeline.core.PublicationPathRenderer;
import io.pebbletemplates.pebble.PebbleEngine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.io.StringWriter;
import java.util.Map;

/** Routing, explicit publication and previews use the same Pebble grammar. */
@Service
@RequiredArgsConstructor
public class OutputPathRenderer implements PublicationPathRenderer {
    private final PebbleEngine engine;

    @Override public String render(String template, Map<String, Object> variables) {
        try {
            var output = new StringWriter();
            engine.getLiteralTemplate(template).evaluate(output, variables);
            String path=output.toString();
            if (path.isBlank() || path.startsWith("/") || path.contains("\\") || path.matches("^[A-Za-z]:.*")
                    || path.codePoints().anyMatch(c -> c<32 || c==127)
                    || java.util.Arrays.stream(path.split("/",-1)).anyMatch(s -> s.equals("..") || s.equals(".")))
                throw new IllegalArgumentException("invalid relative path");
            if (java.util.Arrays.stream(path.split("/",-1)).anyMatch(s -> s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                    > com.unifiedmedia.cms.pipeline.core.OutputPathSegment.MAX_UTF8_BYTES))
                throw new IllegalArgumentException("path segment too long");
            return path;
        } catch (Exception failure) {
            // Neither the template, resolved values nor a library cause can reach diagnostics.
            throw new IllegalArgumentException("输出路径规则无效或缺少必要字段");
        }
    }
}
