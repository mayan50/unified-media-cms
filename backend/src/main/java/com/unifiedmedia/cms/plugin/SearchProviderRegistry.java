package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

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
        for (ScraperSearchProvider p : providers.values()) {
            if (p.getSupportedMediaTypes().contains(mediaType)) {
                result.add(p);
            }
        }
        return result;
    }

    public Collection<ScraperSearchProvider> getAllProviders() {
        return Collections.unmodifiableCollection(providers.values());
    }
}
