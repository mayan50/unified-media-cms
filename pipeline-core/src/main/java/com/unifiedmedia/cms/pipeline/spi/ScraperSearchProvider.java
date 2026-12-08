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

    /** Node that owns this source's global settings; null means no inherited credentials. */
    default String getConfigurationNodeTypeId() { return null; }
    default List<ScraperSearchResult> searchConfigured(ScraperSearchRequest request,PluginCallConfiguration configuration){return search(request,configuration.secret("cookie"));}
    default void checkConfiguredConnectivity(PluginCallConfiguration configuration){checkConnectivity(configuration.secret("cookie"));}
    /** Legacy providers remain optional; credential-only providers must opt in explicitly. */
    default boolean requiresCookie() { return false; }
    enum CookieStatus { NOT_CONFIGURED, VALID, INVALID, UNKNOWN }
    /** Optional read-only login probe. Search success is never proof of a valid session. */
    default CookieStatus checkCookie(byte[] cookie) { return CookieStatus.UNKNOWN; }
    default CookieStatus checkConfiguredCookie(PluginCallConfiguration configuration) { return checkCookie(configuration.secret("cookie")); }

    /** Explicit user-requested check; must bypass caches, validate structure and avoid detail scraping. */
    default void checkConnectivity(byte[] cookie) {
        throw new UnsupportedOperationException("该来源尚未提供连通检查");
    }

    /** Borrowed credential bytes, valid only for this call. Never retain or serialize them. */
    default List<ScraperSearchResult> search(ScraperSearchRequest request, byte[] cookie) {
        if (cookie != null) throw new IllegalStateException("该来源尚未支持认证搜索");
        return search(request);
    }
}
