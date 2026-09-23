package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Locale;

@Slf4j
@Component
public class SearchProviderRegistry {

    private final Map<String, ScraperSearchProvider> providers = new ConcurrentHashMap<>();

    public void register(ScraperSearchProvider provider) {
        providers.put(provider.getSource(), provider);
        log.info("[SearchProviderRegistry] Registered search provider: {} ({})",
                provider.getSource(), provider.getSupportedMediaTypes());
    }

    public void unregister(String source) {
        providers.remove(source);
        log.info("[SearchProviderRegistry] Unregistered search provider: {}", source);
    }

    public Optional<ScraperSearchProvider> getProvider(String source) {
        return Optional.ofNullable(providers.get(source));
    }

    public List<ScraperSearchProvider> getProvidersByMediaType(String mediaType) {
        List<ScraperSearchProvider> result = new ArrayList<>();
        if (mediaType == null) return result;
        String normalized = mediaType.toUpperCase(Locale.ROOT);
        for (ScraperSearchProvider p : providers.values()) {
            // 忽略大小写匹配：BOOK 匹配 Book
            boolean matches = p.getSupportedMediaTypes().stream()
                    .anyMatch(t -> t != null && t.toUpperCase(Locale.ROOT).equals(normalized));
            if (matches) {
                result.add(p);
            }
        }
        return result;
    }

    public Collection<ScraperSearchProvider> getAllProviders() {
        return Collections.unmodifiableCollection(providers.values());
    }
}
