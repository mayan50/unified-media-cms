package com.unifiedmedia.cms.metadata.cache;

import com.fasterxml.jackson.databind.*;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class MetadataCacheSettingsService {
    private final AppSettingRepository settings;
    private final TransactionTemplate transactions;
    private final RedisMetadataLookupCache cache;
    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
    public MetadataCacheSettingsService(AppSettingRepository settings, TransactionTemplate transactions, RedisMetadataLookupCache cache) {
        this.settings = settings; this.transactions = transactions; this.cache = cache;
    }
    public MetadataCachePolicy get() {
        return settings.findBySettingKey("metadata_cache").map(row -> {
            try { return mapper.readValue(row.getSettingValue(), MetadataCachePolicy.class); }
            catch (Exception e) { throw new IllegalStateException("元数据缓存设置无法读取"); }
        }).orElseGet(cache::policy);
    }
    public synchronized MetadataCachePolicy save(MetadataCachePolicy policy) {
        if (policy == null) throw new IllegalArgumentException("缓存设置不能为空");
        String json;
        try { json = mapper.writeValueAsString(policy); }
        catch (Exception e) { throw new IllegalStateException("缓存设置无法保存"); }
        transactions.executeWithoutResult(status -> {
            var row = settings.findBySettingKey("metadata_cache").orElseGet(() -> AppSetting.builder().settingKey("metadata_cache").build());
            row.setSettingValue(json); settings.saveAndFlush(row);
        });
        cache.configure(policy);
        return policy;
    }
    @EventListener(ApplicationReadyEvent.class) public void loadSavedSettings() { cache.configure(get()); }
}
