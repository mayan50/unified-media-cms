package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.pf4j.Extension;
import com.unifiedmedia.cms.pipeline.payload.ScrapeCandidate;
import java.util.*;

/** Manual search exposes the same source evidence as the automatic node; never invents detail fields. */
@Extension
public class DoubanSearchProvider implements ScraperSearchProvider, MetadataCacheAware {
    private volatile MetadataLookupCache metadataCache=MetadataLookupCache.none();
    private final DoubanRequestGate requests;
    public DoubanSearchProvider() { this(DoubanRequestGate.SHARED); }
    DoubanSearchProvider(DoubanRequestGate requests) { this.requests = requests; }
    @Override public void setMetadataLookupCache(MetadataLookupCache cache) { metadataCache=Objects.requireNonNull(cache); }
    @Override public String getSource() { return "douban"; }
    @Override public String getLabel() { return "豆瓣图书"; }
    @Override public Set<String> getSupportedMediaTypes() { return Set.of("Book"); }
    @Override public List<SearchFieldDef> getSearchFields() {
        return List.of(new SearchFieldDef("title","书名或ISBN",SearchFieldDef.FieldType.TEXT,true,"输入图书名称或ISBN"),
                new SearchFieldDef("author","作者",SearchFieldDef.FieldType.TEXT,false,"作者名（可选）"));
    }
    @Override public List<ScraperSearchResult> search(ScraperSearchRequest request) {
        return search(request,null);
    }
    @Override public String getConfigurationNodeTypeId() { return "DoubanScraperNode"; }
    @Override public CookieStatus checkCookie(byte[] cookie) {
        return checkCookie(cookie, DoubanRequestGate.DEFAULT_MINUTES);
    }
    @Override public CookieStatus checkConfiguredCookie(PluginCallConfiguration configuration) {
        return checkCookie(configuration.secret("cookie"),DoubanRequestGate.minutes(configuration));
    }
    private CookieStatus checkCookie(byte[] cookie, String minutes) {
        if(cookie==null||cookie.length==0) return CookieStatus.NOT_CONFIGURED;
        try {
            return requests.call(minutes, () -> new DoubanCookieProbe().check(cookie));
        } catch(java.io.IOException unavailable) {
            return CookieStatus.UNKNOWN;
        }
    }
    @Override public void checkConnectivity(byte[] cookie) {
        checkConnectivity(cookie,DoubanRequestGate.DEFAULT_MINUTES);
    }
    @Override public void checkConfiguredConnectivity(PluginCallConfiguration configuration) {
        checkConnectivity(configuration.secret("cookie"),DoubanRequestGate.minutes(configuration));
    }
    private void checkConnectivity(byte[] cookie, String minutes) {
        new DoubanSearchClient(MetadataLookupCache.none(),guarded(minutes)).uncached("红楼梦",cookie);
    }
    @Override public List<ScraperSearchResult> searchConfigured(ScraperSearchRequest request,PluginCallConfiguration configuration) {
        return search(request,configuration.secret("cookie"),DoubanRequestGate.minutes(configuration));
    }
    @Override public List<ScraperSearchResult> search(ScraperSearchRequest request, byte[] cookie) {
        return search(request,cookie,DoubanRequestGate.DEFAULT_MINUTES);
    }
    private List<ScraperSearchResult> search(ScraperSearchRequest request, byte[] cookie, String minutes) {
        var fetcher=guarded(minutes);
        if (request.getExternalId() != null && !request.getExternalId().isBlank()) {
            var enriched = new DoubanDetailClient(metadataCache, fetcher).enrich(
                    new ScrapeCandidate("douban", request.getExternalId().strip(), null, null, null, List.of(), List.of(), Map.of()), cookie);
            if (enriched == null || enriched.title() == null) return List.of();
            var draft = new AssetDraft();
            draft.setTitle(enriched.title());
            draft.setSummary(enriched.summary());
            if (enriched.extraData() != null) draft.setOriginalTitle(enriched.extraData().get("originalTitle"));
            draft.setCoverUrl(enriched.coverUrl());
            if (enriched.authors() != null) enriched.authors().forEach(author -> draft.addCreator(CreatorRole.AUTHOR, author));
            return List.of(new ScraperSearchResult("douban", enriched.externalId(),
                    "https://book.douban.com/subject/" + enriched.externalId() + "/", draft, detail(enriched), enriched.extraData()));
        }
        String title=request.getTitle()!=null?request.getTitle():request.getQuery();
        if(title==null || title.isBlank()) return List.of();
        var client=new DoubanSearchClient(metadataCache,fetcher);
        String query=TitleMatchUtil.cleanSearchQuery(title);
        String expectedIsbn=BookIsbn.canonical(query);
        List<ScrapeCandidate> candidates;
        String searchNotice=null;
        try {
            candidates=client.fullSearch(query,cookie);
            if(!candidates.isEmpty())searchNotice="当前显示豆瓣搜索首页（最多20条），不代表全部版本。";
        } catch(MetadataSourceException failure) {
            // The public suggestion API is a distinct, limited discovery service;
            // never present its short list as a successful full-page search.
            if(failure.getReason()!=MetadataSourceException.Reason.ACCESS_DENIED&&failure.getReason()!=MetadataSourceException.Reason.INVALID_RESPONSE
                    &&failure.getReason()!=MetadataSourceException.Reason.COOLDOWN)throw failure;
            candidates=client.search(query,cookie);
            if(failure.getReason()==MetadataSourceException.Reason.COOLDOWN&&candidates.isEmpty())throw failure;
            searchNotice=failure.getReason()!=MetadataSourceException.Reason.INVALID_RESPONSE
                    ?"豆瓣完整搜索要求网站验证或限制了访问；当前仅显示搜索联想结果，版本可能不全。"
                    :"豆瓣搜索页面暂未能解析；当前仅显示搜索联想结果，版本可能不全。";
        }
        var results=new ArrayList<ScraperSearchResult>();
        for(var candidate:candidates) {
                    String warning=null;
                    try {candidate=new DoubanDetailClient(metadataCache,fetcher).enrich(candidate,cookie);}
                    catch(MetadataSourceException failure) {
                        // An access challenge is not a page of usable metadata. Stop the batch;
                        // do not hit every candidate or present incomplete results as ready to apply.
                        if(!failure.retryable()||failure.getReason()==MetadataSourceException.Reason.RATE_LIMITED)throw failure;
                        if(expectedIsbn!=null)throw failure;
                        warning="出版详情未取得："+failure.getMessage();
                    }
                    if(expectedIsbn!=null&&(candidate.extraData()==null||!expectedIsbn.equals(BookIsbn.canonical(candidate.extraData().get("isbn")))))continue;
                    if(request.getAuthor()!=null&&!request.getAuthor().isBlank()&&(candidate.authors()==null||candidate.authors().stream()
                            .noneMatch(name->TitleMatchUtil.normalizeForMatch(name).contains(TitleMatchUtil.normalizeForMatch(request.getAuthor())))))continue;
                    var draft=new AssetDraft(); draft.setTitle(candidate.title());
                    draft.setSummary(candidate.summary());
                    if(candidate.extraData()!=null)draft.setOriginalTitle(candidate.extraData().get("originalTitle"));
                    draft.setCoverUrl(candidate.coverUrl());
                    if(candidate.authors()!=null) candidate.authors().forEach(author->draft.addCreator(CreatorRole.AUTHOR,author));
                    var extra=candidate.extraData();
                    if(extra!=null&&extra.containsKey("translator"))draft.addCreator(CreatorRole.TRANSLATOR,extra.get("translator"));
                    if(extra!=null&&extra.containsKey("rating"))draft.addRating("douban",Double.valueOf(extra.get("rating")),10.0,
                        extra.containsKey("ratingCount")?Long.valueOf(extra.get("ratingCount")):null);
                    var result=new ScraperSearchResult("douban",candidate.externalId(),
                            "https://book.douban.com/subject/"+candidate.externalId()+"/",draft,detail(candidate),candidate.extraData());
                    var warnings=new ArrayList<String>();
                    if(searchNotice!=null)warnings.add(searchNotice);
                    if(warning!=null)warnings.add(warning);
                    result.setWarnings(List.copyOf(warnings));
                    results.add(result);
        }
        return List.copyOf(results);
    }
    static BookDetailDraft detail(ScrapeCandidate candidate) {
        var values=candidate.extraData()==null?Map.<String,String>of():candidate.extraData();
        var detail=new BookDetailDraft();detail.setPublisher(values.get("publisher"));detail.setPublishedDate(values.get("publishedDate"));
        detail.setSubtitle(values.get("subtitle"));detail.setSeriesName(values.get("seriesName"));
        if(values.getOrDefault("pages","").matches("[0-9]{1,7}"))detail.setPages(Integer.valueOf(values.get("pages")));
        if(values.containsKey("rating"))detail.setRating(new java.math.BigDecimal(values.get("rating")));
        var extra=new LinkedHashMap<String,Object>(values);
        var authorProfiles=DoubanMetadataMapper.fields(candidate).get("authorProfiles");
        if(authorProfiles!=null)extra.put("authorProfiles",authorProfiles.value());
        detail.setExtraData(extra);return detail;
    }
    org.jsoup.nodes.Document fetch(String url,String cookie) throws java.io.IOException {
        return DoubanSearchClient.fetch(url,cookie);
    }
    private DoubanSearchClient.Fetcher guarded(String minutes) {
        return (url, header) -> requests.call(minutes, () -> fetch(url,header));
    }
}
