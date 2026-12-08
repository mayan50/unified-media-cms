package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Component
public class SearchProviderRegistry {

    private final AtomicReference<Map<String, ScraperSearchProvider>> providers =
            new AtomicReference<>(Map.of());

    public synchronized void register(ScraperSearchProvider provider) {
        Map<String, ScraperSearchProvider> next = new LinkedHashMap<>(providers.get());
        next.put(provider.getSource(), provider);
        providers.set(Map.copyOf(next));
        log.info("[SearchProviderRegistry] Registered search provider: {} ({})",
                provider.getSource(), provider.getSupportedMediaTypes());
    }

    public synchronized void unregister(String source) {
        Map<String, ScraperSearchProvider> next = new LinkedHashMap<>(providers.get());
        next.remove(source);
        providers.set(Map.copyOf(next));
        log.info("[SearchProviderRegistry] Unregistered search provider: {}", source);
    }

    /** 原子替换全部 provider；读者只会看到旧完整集合或新完整集合。 */
    public synchronized void replaceAll(Collection<ScraperSearchProvider> newProviders) {
        Map<String, ScraperSearchProvider> next = new LinkedHashMap<>();
        if (newProviders != null) {
            for (ScraperSearchProvider provider : newProviders) {
                ScraperSearchProvider previous = next.putIfAbsent(provider.getSource(), provider);
                if (previous != null) {
                    throw new IllegalArgumentException("搜索提供者 source 冲突: " + provider.getSource());
                }
            }
        }
        providers.set(Map.copyOf(next));
    }

    public Optional<ScraperSearchProvider> getProvider(String source) {
        return Optional.ofNullable(providers.get().get(source));
    }

    public List<ScraperSearchProvider> getProvidersByMediaType(String mediaType) {
        List<ScraperSearchProvider> result = new ArrayList<>();
        if (mediaType == null) return result;
        String normalized = mediaType.toUpperCase(Locale.ROOT);
        for (ScraperSearchProvider p : providers.get().values()) {
            boolean matches = p.getSupportedMediaTypes().stream()
                    .anyMatch(t -> t != null && t.toUpperCase(Locale.ROOT).equals(normalized));
            if (matches) result.add(p);
        }
        return result;
    }

    public Collection<ScraperSearchProvider> getAllProviders() {
        return providers.get().values();
    }
}
