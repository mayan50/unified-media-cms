package com.unifiedmedia.cms.pipeline.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.text.Normalizer;
import java.util.*;

/** Book terminology only. Raw source terms are evidence, never a replacement for adopted fields. */
public final class BookTaxonomy {
    public static final String SOURCES = "taxonomySources";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Catalog CATALOG;
    static {
        try (var input = BookTaxonomy.class.getResourceAsStream("/taxonomy/book-taxonomy.json")) {
            CATALOG = JSON.readValue(Objects.requireNonNull(input, "Missing book taxonomy"), Catalog.class);
        } catch (IOException invalid) {
            throw new ExceptionInInitializerError(invalid);
        }
    }
    private BookTaxonomy() {}
    public record Synonym(String name, List<String> aliases, List<String> fictionAliases, List<String> legacyAliases) {
        public Synonym {
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            fictionAliases = fictionAliases == null ? List.of() : List.copyOf(fictionAliases);
            legacyAliases = legacyAliases == null ? List.of() : List.copyOf(legacyAliases);
        }
        /** Historical auto-produced spellings (e.g. long English variants); never preferred by new adoption. */
        public Synonym(String name, List<String> aliases, List<String> fictionAliases) {
            this(name, aliases, fictionAliases, List.of());
        }
    }
    public record Catalog(String version, List<String> categories, List<String> tags, List<Synonym> synonyms) {}
    public record Observation(String source, String field, List<String> terms, String url, String ruleVersion) {
        public Observation {
            Objects.requireNonNull(source);
            if (!Set.of("categories", "tags").contains(field)) throw new IllegalArgumentException("分类标签来源字段无效");
            terms = List.copyOf(terms);
        }
    }
    public static List<String> suggestions(String field) {
        return List.copyOf(field.equals("categories") ? CATALOG.categories() : CATALOG.tags());
    }
    /** 来源观察留证用的当前规则版本（宿主边界写入 ruleVersion 时使用）。 */
    public static String ruleVersion() {
        return CATALOG.version();
    }
    public static String key(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).replace('’', '\'').replace('‘', '\'')
                .replaceAll("[\\s\\p{Z}]+", "").toLowerCase(Locale.ROOT);
    }
    /** All equivalent spellings, including historical forms; used for search expansion and matching. */
    public static List<String> equivalents(String term, boolean fiction) {
        var group = matchingGroup(term, fiction);
        if (group == null) return List.of(term.strip());
        return List.copyOf(spellings(group, fiction, true));
    }
    private static Synonym matchingGroup(String term, boolean fiction) {
        String match = key(term);
        for (var group : CATALOG.synonyms()) {
            if (spellings(group, fiction, true).stream().anyMatch(name -> key(name).equals(match))) return group;
        }
        return null;
    }
    /** Preference candidates never include legacyAliases, which are historical auto-produced spellings. */
    private static List<String> spellings(Synonym group, boolean fiction, boolean includeLegacy) {
        var names = new ArrayList<String>();
        names.add(group.name()); names.addAll(group.aliases());
        if (fiction) names.addAll(group.fictionAliases());
        if (includeLegacy) names.addAll(group.legacyAliases());
        return names;
    }
    public static List<String> normalize(List<String> proposed, List<String> existing, boolean fiction) {
        var known = new LinkedHashMap<String, String>();
        existing.forEach(name -> known.putIfAbsent(key(name), name));
        var result = new LinkedHashMap<String, String>();
        for (String name : proposed) {
            if (name.isBlank()) continue;
            var group = matchingGroup(name, fiction);
            if (group == null) {
                // Terms without a confirmed mapping (including other-language source terms) stay untouched,
                // apart from folding onto an identical-key library spelling such as width variants.
                String stripped = name.strip();
                result.putIfAbsent(key(stripped), known.getOrDefault(key(stripped), stripped));
                continue;
            }
            // A real library/user spelling wins; historical auto spellings are recognized but never preferred.
            String chosen = spellings(group, fiction, false).stream().filter(candidate -> known.containsKey(key(candidate)))
                    .map(candidate -> known.get(key(candidate))).findFirst().orElse(group.name());
            result.putIfAbsent(key(group.name()), chosen);
        }
        return List.copyOf(result.values());
    }
    public static List<Observation> observations(Object raw) {
        return raw == null ? List.of() : JSON.convertValue(raw, new TypeReference<List<Observation>>() {});
    }
    public static List<Map<String, Object>> mergeSources(Object previous, Object added) {
        var all = new LinkedHashSet<>(observations(previous));
        all.addAll(observations(added));
        return all.stream().map(item -> {
            var value = new LinkedHashMap<String, Object>();
            value.put("source", item.source()); value.put("field", item.field()); value.put("terms", item.terms());
            if (item.url() != null) value.put("url", item.url());
            value.put("ruleVersion", item.ruleVersion());
            return (Map<String, Object>) value;
        }).toList();
    }
    public static EnrichmentResult normalize(EnrichmentResult patch, BookMetadataVocabulary vocabulary) {
        var fields = new LinkedHashMap<>(patch.fields());
        var provenance = fields.get(SOURCES);
        var observations = new ArrayList<>(observations(provenance == null ? null : provenance.value()));
        // Only known fiction providers establish this context; generic AI/web output does not.
        String source = patch.source().toLowerCase(Locale.ROOT);
        boolean fiction = source.contains("jjwxc") || source.contains("qidian") || source.contains("changpei");
        for (String field : List.of("categories", "tags")) {
            var value = fields.get(field);
            if (value == null) continue;
            if (!(value.value() instanceof Collection<?> items) || items.stream().anyMatch(item -> !(item instanceof String)))
                throw new IllegalArgumentException("分类与标签必须为文字列表");
            var terms = items.stream().map(String.class::cast).toList();
            if (observations.stream().noneMatch(item -> item.field().equals(field)))
                observations.add(new Observation(patch.source(), field, terms, value.sourceUrl(), CATALOG.version()));
            fields.put(field, new FieldValue(value.locked() ? terms : normalize(terms, field.equals("categories") ? vocabulary.categories() : vocabulary.tags(), fiction),
                    value.confidence(), value.sourceUrl(), value.locked()));
        }
        if (!observations.isEmpty()) fields.put(SOURCES, FieldValue.of(mergeSources(null, observations), Confidence.HIGH));
        return new EnrichmentResult(patch.source(), fields, patch.sourcePriority());
    }
}
