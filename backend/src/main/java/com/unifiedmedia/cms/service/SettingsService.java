package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Optional;

/** Ordinary application settings only. AI services have their own catalog and credential API. */
@Service
@RequiredArgsConstructor
public class SettingsService {
    private final AppSettingRepository repository;
    private final ObjectMapper mapper;
    @Transactional(readOnly=true)
    public Optional<AppSetting> getSetting(String key){return repository.findBySettingKey(key);}
    @Transactional
    public AppSetting saveSetting(String key,Object value){
        if("llm_config".equals(key))throw new IllegalArgumentException("旧AI配置已移除，请使用模型服务设置");
        var setting=repository.findBySettingKey(key).orElse(AppSetting.builder().settingKey(key).build());
        try{setting.setSettingValue(mapper.writeValueAsString(value));}
        catch(Exception invalid){throw new IllegalArgumentException("设置值无法安全序列化");}
        return repository.save(setting);
    }
}
