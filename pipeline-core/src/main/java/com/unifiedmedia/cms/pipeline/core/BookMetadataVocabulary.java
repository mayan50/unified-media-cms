package com.unifiedmedia.cms.pipeline.core;

import java.util.*;

/** Read-only library names shared with analysis plugins; new meaningful terms remain allowed. */
public record BookMetadataVocabulary(List<String> categories,List<String> tags) {
    public static final BookMetadataVocabulary EMPTY=new BookMetadataVocabulary(List.of(),List.of());
    public BookMetadataVocabulary {
        categories=List.copyOf(categories);tags=List.copyOf(tags);
    }
    public List<String> preferExisting(String field,List<String> proposed) {
        return BookTaxonomy.normalize(proposed, field.equals("categories") ? categories : tags, false);
    }
}
