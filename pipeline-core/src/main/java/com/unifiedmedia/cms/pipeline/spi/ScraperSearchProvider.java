package com.unifiedmedia.cms.pipeline.spi;

import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.core.SearchFieldDef;
import org.pf4j.ExtensionPoint;

import java.util.List;
import java.util.Set;

/**
 * SPI for scraper plugins that support manual search.
 * 继承 {@link ExtensionPoint} 以支持 PF4J 插件系统的标准扩展发现机制。
 * Implementations are discovered via the plugin system and exposed
 * through the REST API for on-demand metadata lookup.
 */
public interface ScraperSearchProvider extends ExtensionPoint {

    /**
     * Unique identifier of this search source (e.g. "jjwxc", "douban").
     */
    String getSource();

    /**
     * Display label for the UI (e.g. "晋江文学城", "豆瓣").
     */
    default String getLabel() {
        return getSource();
    }

    /**
     * Media types this provider can search for (e.g. {"Book"}, {"Book","Video"}).
     */
    Set<String> getSupportedMediaTypes();

    /**
     * Declares the search fields this provider accepts.
     * The frontend uses this to dynamically render the search form.
     */
    List<SearchFieldDef> getSearchFields();

    /**
     * Execute a search and return structured results matching the asset data model.
     * Each result contains an AssetDraft + MediaDetailDraft so the frontend can
     * reuse existing rendering components and the backend can apply via Synchronizers.
     */
    List<ScraperSearchResult> search(ScraperSearchRequest request);
}
