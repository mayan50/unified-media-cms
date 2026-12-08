package com.unifiedmedia.cms.library.store;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;

/**
 * 资源库可重建副本的系统缓存设置。复用既有 app_settings，不新增表或迁移；
 * 与文件缓存设置同口径：先提交设置事务，成功后再由清理链路应用，失败不改变已有策略。
 */
@Service
public class LibraryMetadataCacheSettingsService {

    static final String KEY = "library_metadata_cache";

    private final AppSettingRepository settings;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);

    @Value("${cms.library.cache.enabled:true}")
    private boolean defaultEnabled;
    @Value("${cms.library.cache.max-bytes:268435456}")
    private long defaultMaxBytes;
    @Value("${cms.library.cache.retention-days:30}")
    private int defaultRetentionDays;
    @Value("${cms.library.cache.auto-cleanup-enabled:true}")
    private boolean defaultAutoCleanup;

    public LibraryMetadataCacheSettingsService(AppSettingRepository settings, TransactionTemplate transactions) {
        this.settings = settings;
        this.transactions = transactions;
    }

    public LibraryMetadataCachePolicy get() {
        return settings.findBySettingKey(KEY).map(setting -> {
            try {
                LibraryMetadataCachePolicy policy = mapper.readValue(setting.getSettingValue(),
                        LibraryMetadataCachePolicy.class);
                if (policy == null) throw new IllegalStateException("Invalid policy");
                return policy;
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("资源库资料缓存设置无法读取");
            }
        }).orElseGet(this::deploymentDefaults);
    }

    public synchronized LibraryMetadataCachePolicy save(LibraryMetadataCachePolicy policy) {
        if (policy == null) throw new IllegalArgumentException("资源库资料缓存设置不能为空");
        String json;
        try { json = mapper.writeValueAsString(policy); }
        catch (IOException e) { throw new IllegalStateException("资源库资料缓存设置保存失败"); }
        transactions.executeWithoutResult(status -> {
            AppSetting setting = settings.findBySettingKey(KEY)
                    .orElseGet(() -> AppSetting.builder().settingKey(KEY).build());
            setting.setSettingValue(json);
            settings.saveAndFlush(setting);
        });
        return policy;
    }

    /** 部署默认值：未保存过设置时回退 application.yml 的部署配置。 */
    private LibraryMetadataCachePolicy deploymentDefaults() {
        return new LibraryMetadataCachePolicy(defaultEnabled, defaultMaxBytes, defaultRetentionDays, defaultAutoCleanup);
    }
}
