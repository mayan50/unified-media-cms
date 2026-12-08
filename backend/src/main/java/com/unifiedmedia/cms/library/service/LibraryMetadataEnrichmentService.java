package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchRequest;
import com.unifiedmedia.cms.pipeline.core.ScraperSearchResult;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import com.unifiedmedia.cms.plugin.SourceSearchService;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 资源库刮削集成（返工 R1）。
 * 旧实现把人工 key/value 补丁当作“刮削”，没有任何真实来源链路；本服务走完整 SPI：
 * SearchProviderRegistry 选源 → {@link SourceSearchService} 统一运行时门控 →
 * ScraperSearchProvider 真实检索 → 宿主持久化时经
 * {@link CollectionMetadataService#automatedAdopt} 落锁语义与来源证据。
 * 首包 A 不接入付费/外部云服务；测试用受控提供者在内存返回固定结果，页面与证据中显式标注“模拟”。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LibraryMetadataEnrichmentService {

    private final CollectionGroupRepository groups;
    private final AssetRepository assets;
    private final SearchProviderRegistry registry;
    private final SourceSearchService sourceSearch;
    private final CollectionMetadataService metadataService;

    /** 组媒体类型（BOOK/COMIC）→ SPI 提供者词表（Book/Comic），未知类型不给任何来源。 */
    private static String providerMediaType(String groupMediaType) {
        if (groupMediaType == null) return null;
        return switch (groupMediaType.toUpperCase(Locale.ROOT)) {
            case "BOOK" -> "Book";
            case "COMIC" -> "Comic";
            case "AUDIO" -> "Audio";
            case "VIDEO" -> "Video";
            default -> null;
        };
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> sources(UUID groupId) {
        CollectionGroup group = requireGroup(groupId);
        String mediaType = currentMediaType(group);
        String providerType = providerMediaType(mediaType);
        List<Map<String, Object>> out = new ArrayList<>();
        if (providerType == null) return out;
        for (ScraperSearchProvider provider : registry.getProvidersByMediaType(providerType)) {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("source", provider.getSource());
            info.put("label", provider.getLabel());
            info.put("requiresCookie", provider.requiresCookie());
            info.put("supportedMediaTypes", List.copyOf(provider.getSupportedMediaTypes()));
            info.put("searchFields", provider.getSearchFields());
            out.add(info);
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<ScraperSearchResult> search(UUID groupId, String source, String query) {
        CollectionGroup group = requireGroup(groupId);
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("刮削来源不能为空");
        }
        ScraperSearchProvider provider = registry.getProvider(source)
                .orElseThrow(() -> new IllegalArgumentException("未知刮削来源: " + source));
        String providerType = providerMediaType(currentMediaType(group));
        if (providerType == null || provider.getSupportedMediaTypes().stream()
                .noneMatch(t -> t != null && t.equalsIgnoreCase(providerType))) {
            throw new IllegalArgumentException("来源 " + source + " 不支持该收藏的媒体类型");
        }
        String effectiveQuery = query == null || query.isBlank() ? group.getTitle() : query;
        ScraperSearchRequest request = ScraperSearchRequest.builder()
                .query(effectiveQuery).title(group.getTitle()).build();
        // 统一走运行时门控与凭据解析；无 cookie 的受控/内置来源直接内存返回，不发生外部网络访问。
        return sourceSearch.search(provider, request);
    }

    /**
     * 采用一条刮削结果：来源一致性强校验，证据（source/externalId/url/warnings）落 sourceSnapshot，
     * 人工字段走 automatedAdopt 的锁语义；手工 key/value 补丁入口不经过本方法，不能冒充刮削。
     */
    @Transactional
    public Map<String, Object> adopt(UUID groupId, String requestSource, ScraperSearchResult result) {
        if (requestSource == null || requestSource.isBlank()) {
            throw new IllegalArgumentException("刮削来源不能为空");
        }
        if (result == null || result.getSource() == null || !requestSource.equals(result.getSource())) {
            throw new IllegalArgumentException("source 与 result.source 必须一致且非空，拒绝来源不明的采用");
        }
        if (result.getAssetDraft() == null) {
            throw new IllegalArgumentException("刮削结果缺少可采用的资料");
        }
        requireGroup(groupId);
        Map<String, Object> patch = toPatch(result);
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("scrapeSource", result.getSource());
        evidence.put("scrapeExternalId", result.getExternalId());
        evidence.put("scrapeExternalUrl", result.getExternalUrl());
        evidence.put("scrapeWarnings", result.getWarnings() == null ? List.of() : result.getWarnings());
        evidence.put("scrapedAt", LocalDateTime.now().toString());
        return metadataService.automatedAdopt(groupId, patch, evidence);
    }

    private Map<String, Object> toPatch(ScraperSearchResult result) {
        var draft = result.getAssetDraft();
        Map<String, Object> patch = new LinkedHashMap<>();
        if (notBlank(draft.getTitle())) patch.put("title", draft.getTitle().trim());
        if (notBlank(draft.getSummary())) patch.put("summary", draft.getSummary().trim());
        if (notBlank(draft.getAuthor())) patch.put("author", draft.getAuthor().trim());
        if (notBlank(draft.getTagline())) patch.put("tagline", draft.getTagline().trim());
        if (draft.getPublishYear() != null) patch.put("publishYear", draft.getPublishYear());
        if (draft.getPendingTagNames() != null && !draft.getPendingTagNames().isEmpty()) {
            patch.put("tags", List.copyOf(draft.getPendingTagNames()));
        }
        if (notBlank(draft.getCoverUrl())) patch.put("coverUrl", draft.getCoverUrl().trim());
        if (draft.getPendingExternalIds() != null && !draft.getPendingExternalIds().isEmpty()) {
            patch.put("externalIds", List.copyOf(draft.getPendingExternalIds()));
        }
        return patch;
    }

    private CollectionGroup requireGroup(UUID groupId) {
        return groups.findById(groupId)
                .orElseThrow(() -> new IllegalArgumentException("收藏版本组不存在: " + groupId));
    }

    private String currentMediaType(CollectionGroup group) {
        if (group.getAssetId() == null) return null;
        return assets.findById(group.getAssetId()).map(Asset::getMediaType).orElse(null);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
