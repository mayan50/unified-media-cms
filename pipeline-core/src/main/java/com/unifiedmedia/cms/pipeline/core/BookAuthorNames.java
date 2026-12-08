package com.unifiedmedia.cms.pipeline.core;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;

/** Missing-author placeholders produced by book conversion tools; 佚名 remains a real attribution. */
public final class BookAuthorNames {
    private BookAuthorNames() {}
    public static boolean isPlaceholder(String name) {
        if(name==null)return true;
        String key=Normalizer.normalize(name,Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}]+","").toLowerCase(Locale.ROOT);
        return key.isEmpty()||Set.of("unknownauthor","未知作者","作者不详").contains(key);
    }
}
