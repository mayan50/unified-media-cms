package com.unifiedmedia.cms.content.cover;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.service.SettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Map;

/** Compatibility for the host-supported cover-style editor; drawing belongs to the selected plugin. */
@Service
@RequiredArgsConstructor
public class CoverStyleSettingsService {
    // Internal historical key preserves the defaults already saved during local review.
    // It does not define the UI/provider ownership or introduce a second settings source.
    static final String KEY = "plugin.core.cover-generation.v1";
    static final String EPUB_KEY = "plugin.format-converter.epub-cover.v1";
    private final AppSettingRepository repository;
    private final SettingsService settings;
    private final ObjectMapper mapper;
    private final CoverBackgroundService backgrounds;

    public void validateResource(CoverStyleSettings value) {
        backgrounds.require(java.util.Objects.requireNonNull(value).backgroundId());
    }

    @Transactional(readOnly = true)
    public CoverStyleSettings current() {
        return currentFor("TextCoverNode");
    }
    @Transactional(readOnly=true)
    public CoverStyleSettings currentFor(String nodeType) {
        var plugin=repository.findBySettingKey("plugin.node."+nodeType);
        if(plugin.isPresent())try{
            Map<String,Object> values=mapper.readValue(plugin.get().getSettingValue(),new com.fasterxml.jackson.core.type.TypeReference<>(){});
            return CoverStyleSettings.fromParameters(values);
        }catch(Exception invalid){throw new IllegalStateException("文字封面插件配置不可读取，请重新保存配置");}
        return ("TextCoverNode".equals(nodeType)?read(KEY):java.util.Optional.<CoverStyleSettings>empty()).orElseGet(CoverStyleSettings::defaults);
    }

    private java.util.Optional<CoverStyleSettings> read(String key) {
        return repository.findBySettingKey(key).map(row -> {
            try {
                CoverStyleSettings parsed = mapper.readerFor(CoverStyleSettings.class)
                        .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .readValue(row.getSettingValue());
                return java.util.Objects.requireNonNull(parsed);
            } catch (Exception failure) {
                // Do not silently replace broken persisted settings with a different style.
                throw new IllegalStateException("封面默认配置不可读取，请重新保存配置");
            }
        });
    }

    public record Configuration(CoverStyleSettings common, CoverStyleSettings epubOverride) {
        public Configuration { if (common == null) throw new IllegalArgumentException("通用配置不能为空"); }
    }

    @Transactional(readOnly = true)
    public Configuration configuration() {
        return configurationFor("TextCoverNode");
    }
    public static String epubKey(String nodeType){return "plugin.node."+nodeType+".epub-cover";}
    @Transactional(readOnly=true)
    public Configuration configurationFor(String nodeType){
        return new Configuration(currentFor(nodeType),read(epubKey(nodeType)).or(()->"TextCoverNode".equals(nodeType)?read(EPUB_KEY):java.util.Optional.empty()).orElse(null));
    }

    @Transactional(readOnly = true)
    public CoverStyleSettings effectiveEpub() {
        return current();
    }

    @Transactional
    public Configuration saveConfiguration(Configuration value) {
        return saveConfigurationFor("TextCoverNode",value);
    }
    @Transactional
    public Configuration saveConfigurationFor(String nodeType,Configuration value){
        if (value == null) throw new IllegalArgumentException("转换配置不能为空");
        validateResource(value.common());
        settings.saveSetting("plugin.node."+nodeType,BookCoverRenderer.legacyParameters(value.common()));
        // Retired format preferences are retained, but neither changed nor used by new runs.
        if("TextCoverNode".equals(nodeType)) retireLegacyCommon();
        repository.flush();
        return value;
    }

    @Transactional
    public CoverStyleSettings save(CoverStyleSettings value) {
        java.util.Objects.requireNonNull(value, "封面配置不能为空");
        validateResource(value);
        settings.saveSetting("plugin.node.TextCoverNode",BookCoverRenderer.legacyParameters(value));
        retireLegacyCommon();
        repository.flush();
        return value;
    }
    /** Only after an explicit successful replacement; reads never mutate saved preferences. */
    @Transactional
    public void retireLegacyCommon(){repository.findBySettingKey(KEY).ifPresent(repository::delete);}
}
