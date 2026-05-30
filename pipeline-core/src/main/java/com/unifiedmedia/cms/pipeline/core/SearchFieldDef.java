package com.unifiedmedia.cms.pipeline.core;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Describes a single search form field for dynamic UI rendering.
 * Returned by {@link com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider#getSearchFields()}.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SearchFieldDef {

    /** Field key matching the request class field name (e.g. "title", "author", "isbn") */
    private String key;

    /** Display label (e.g. "书名", "作者", "ISBN") */
    private String label;

    /** Input type: text | number | select | date */
    private FieldType type;

    /** Whether this field is required */
    private boolean required;

    /** Placeholder hint text */
    private String placeholder;

    /** Options for select type fields */
    private List<SelectOption> options;

    public SearchFieldDef(String key, String label, FieldType type, boolean required) {
        this(key, label, type, required, null, null);
    }

    public SearchFieldDef(String key, String label, FieldType type, boolean required, String placeholder) {
        this(key, label, type, required, placeholder, null);
    }

    public enum FieldType {
        TEXT, NUMBER, SELECT, DATE
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SelectOption {
        private String value;
        private String label;
    }
}
