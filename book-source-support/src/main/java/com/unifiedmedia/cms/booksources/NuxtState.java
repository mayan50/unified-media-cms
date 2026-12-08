package com.unifiedmedia.cms.booksources;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import org.jsoup.nodes.Document;
import java.io.IOException;
import java.util.*;

/** Reads the literal, variable-bound data emitted by Nuxt 2. Never evaluates JavaScript. */
public final class NuxtState {
    private static final ObjectReader READER = new ObjectMapper()
            .enable(JsonParser.Feature.ALLOW_UNQUOTED_FIELD_NAMES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readerFor(JsonNode.class);
    private NuxtState() {}
    public static JsonNode read(Document document) {
        String prefix = "window.__NUXT__=(function(";
        String code = document.select("script").stream().map(e -> e.data().strip())
                .filter(s -> s.startsWith(prefix)).findFirst().orElseThrow(PublicNovelClient::invalid);
        int parametersEnd = code.indexOf("){return", prefix.length());
        if (parametersEnd < 0) throw PublicNovelClient.invalid();
        String[] parameters = code.substring(prefix.length(), parametersEnd).split(",");
        int start = parametersEnd + "){return".length();
        while (start < code.length() && Character.isWhitespace(code.charAt(start))) start++;
        if (start >= code.length() || code.charAt(start) != '{') throw PublicNovelClient.invalid();
        int depth = 0, end = -1; boolean quoted = false, escaped = false;
        for (int i = start; i < code.length(); i++) {
            char c = code.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == '{' || c == '[') depth++;
            else if (c == '}' || c == ']') { if (--depth == 0) { end = i; break; } }
        }
        if (end < 0 || !code.startsWith("}(", end + 1)) throw PublicNovelClient.invalid();
        String tail = code.substring(end + 3).replaceFirst(";\\s*$", "");
        if (!tail.endsWith("))")) throw PublicNovelClient.invalid();
        try {
            var args = READER.<JsonNode>readValue(substitute("[" + tail.substring(0, tail.length() - 2) + "]", Map.of()));
            if (!args.isArray() || args.size() != parameters.length) throw PublicNovelClient.invalid();
            var bindings = new HashMap<String, String>();
            for (int i = 0; i < parameters.length; i++) {
                if (!parameters[i].matches("[A-Za-z_$][A-Za-z0-9_$]*")) throw PublicNovelClient.invalid();
                bindings.put(parameters[i], args.get(i).toString());
            }
            return READER.readValue(substitute(code.substring(start, end + 1), bindings));
        } catch (IOException invalid) { throw PublicNovelClient.invalid(); }
    }
    private static String substitute(String text, Map<String, String> bindings) {
        var result = new StringBuilder(); boolean quoted = false, escaped = false;
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            if (quoted) {
                result.append(c); i++;
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
            } else if (c == '"') { quoted = true; result.append(c); i++; }
            else if (Character.isDigit(c) || c == '-') {
                int end = i + 1;
                while (end < text.length() && "0123456789.eE+-".indexOf(text.charAt(end)) >= 0) end++;
                result.append(text, i, end); i = end;
            }
            else if (Character.isJavaIdentifierStart(c)) {
                int end = i + 1;
                while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) end++;
                String token = text.substring(i, end); int next = end;
                while (next < text.length() && Character.isWhitespace(text.charAt(next))) next++;
                result.append(next < text.length() && text.charAt(next) == ':' ? token
                        : token.equals("undefined") ? "null" : bindings.getOrDefault(token, token));
                i = end;
            } else { result.append(c); i++; }
        }
        return result.toString();
    }
}
