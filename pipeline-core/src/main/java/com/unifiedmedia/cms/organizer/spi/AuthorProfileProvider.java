package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.pf4j.ExtensionPoint;
import java.util.Map;

/** Optional, public author lookup for an already selected work. The host checks saved facts first. */
public interface AuthorProfileProvider extends ExtensionPoint {
    String sourceId();
    /** Optional checked-page contract: avoids refetching known-empty fields; a new contract fills newly supported facts once. */
    default String profileVersion() { return null; }
    Map<String,String> lookupAuthor(String name,String sourceId,MetadataLookupCache cache,Runnable cancellation);
}
