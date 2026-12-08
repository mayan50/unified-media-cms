package com.unifiedmedia.cms.resources;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.IOException;

/** 设置入口；复用 app_settings，无新表或迁移。设置和管理清理共用资源服务。 */
@Service
public class FileCacheSettingsService {
    static final String KEY = "file_cache";
    private final AppSettingRepository settings;
    private final TransactionTemplate transactions;
    private final FileResourceManagement resources;
    private final ObjectMapper mapper = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
    public FileCacheSettingsService(AppSettingRepository settings, TransactionTemplate transactions,
                                    FileResourceManagement resources) {
        this.settings = settings; this.transactions = transactions; this.resources = resources;
    }
    public FileCachePolicy get() {
        return settings.findBySettingKey(KEY).map(s -> {
            try {
                FileCachePolicy policy = mapper.readValue(s.getSettingValue(), FileCachePolicy.class);
                if (policy == null) throw new IllegalStateException("Invalid policy");
                return policy;
            }
            catch (IOException | RuntimeException e) { throw new IllegalStateException("文件缓存设置无法读取"); }
        }).orElseGet(resources::policy);
    }
    public synchronized FileCachePolicy save(FileCachePolicy policy) {
        if (policy == null) throw new IllegalArgumentException("文件缓存设置不能为空");
        String json;
        try { json = mapper.writeValueAsString(policy); }
        catch (IOException e) { throw new IllegalStateException("文件缓存设置保存失败"); }
        transactions.executeWithoutResult(status -> {
            AppSetting setting = settings.findBySettingKey(KEY)
                    .orElseGet(() -> AppSetting.builder().settingKey(KEY).build());
            setting.setSettingValue(json); settings.saveAndFlush(setting);
        });
        // 数据库事务提交成功后再应用，失败事务不能改变缓存策略或清文件。
        resources.configure(policy);
        return policy;
    }
}
