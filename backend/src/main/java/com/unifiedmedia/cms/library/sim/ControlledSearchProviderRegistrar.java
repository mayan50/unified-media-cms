package com.unifiedmedia.cms.library.sim;

import com.unifiedmedia.cms.plugin.SearchProviderRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 受控刮削来源注册器：仅显式开启时装载，走与 PF4J 插件桥接相同的
 * {@link SearchProviderRegistry#register} 入口完成 SPI 注册。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "umc.library.controlled-scraper.enabled", havingValue = "true")
public class ControlledSearchProviderRegistrar {

    private final SearchProviderRegistry registry;

    @EventListener(ApplicationReadyEvent.class)
    public void registerControlledProvider() {
        var provider = new ControlledLibrarySearchProvider();
        registry.register(provider);
        log.warn("[LibraryScrape] 已注册受控模拟刮削来源 {}（无外部网络，仅供验证）", provider.getSource());
    }
}
