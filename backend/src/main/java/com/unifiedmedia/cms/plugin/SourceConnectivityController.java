package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolutionException;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.Objects;

/** A point-in-time observation of a saved or unsaved configuration; never persists a draft. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/plugins/{plugin}/nodes/{type}/configuration")
public class SourceConnectivityController {
    private final NodeDefaultSettingsService defaults;
    private final SearchProviderRegistry registry;
    private final SourceSearchService sources;

    public record Result(boolean succeeded, String code, String checkLevel, Instant checkedAt,
                         com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus cookieStatus) {}

    public Result check(@PathVariable String plugin,@PathVariable String type) {
        return check(plugin,type,null);
    }
    @PostMapping("/check")
    public Result check(@PathVariable String plugin,@PathVariable String type,@RequestBody(required=false) NodeDefaultSettingsController.ConfigurationUpdate draft) {
        // Existing ownership/schema checks run before resolving a provider or touching the network.
        defaults.view(plugin,type);
        if(draft==null)defaults.effective(type,java.util.Map.of());
        var matches=registry.getAllProviders().stream()
                .filter(provider->Objects.equals(type,provider.getConfigurationNodeTypeId())).toList();
        if(matches.size()!=1) return result(false,"CHECK_UNSUPPORTED");
        try {
            var status=draft==null?sources.checkConnectivity(matches.get(0)):sources.checkConnectivity(matches.get(0),plugin,draft);
            if(status==com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus.INVALID)
                return new Result(false,"COOKIE_INVALID","SEARCH_AND_LOGIN",Instant.now(),status);
            if(status==com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus.UNKNOWN)
                return new Result(false,"COOKIE_UNVERIFIED","SEARCH_AND_LOGIN",Instant.now(),status);
            return new Result(true,"SEARCH_RESPONDED",status==com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus.VALID?
                    "SEARCH_AND_LOGIN":"SEARCH_INTERFACE",Instant.now(),status==null?
                    com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus.UNKNOWN:status);
        } catch(MetadataSourceException failure) {
            return result(false,"METADATA_SOURCE_"+failure.getReason().name());
        } catch(PipelineSecretResolutionException failure) {
            return result(false,"CONFIGURATION_ERROR");
        } catch(com.unifiedmedia.cms.security.resolve.SecretResolutionException | IllegalArgumentException failure) {
            return result(false,"CONFIGURATION_ERROR");
        } catch(UnsupportedOperationException failure) {
            return result(false,"CHECK_UNSUPPORTED");
        } catch(RuntimeException failure) {
            return result(false,"CHECK_FAILED");
        }
    }

    private static Result result(boolean succeeded,String code) {
        return new Result(succeeded,code,"SEARCH_INTERFACE",Instant.now(),
                com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus.UNKNOWN);
    }
}
