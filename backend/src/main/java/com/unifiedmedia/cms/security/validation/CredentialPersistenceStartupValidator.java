package com.unifiedmedia.cms.security.validation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.AppSetting;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.repository.AppSettingRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.security.resolve.SecretConfigErrorCode;
import com.unifiedmedia.cms.security.resolve.SecretConfigReferenceValidator;
import com.unifiedmedia.cms.security.resolve.SecretConfigWriteException;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import com.unifiedmedia.cms.security.store.ManagedSecretStoreException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * LLM / StorageNode / 来源插件持久化凭据启动只读审计。
 * 只报告计数与有限分类，不输出值、secretRef、UUID、节点名称或原始 JSON。
 */
@Slf4j
@Component
public class CredentialPersistenceStartupValidator implements ApplicationRunner, Ordered {

    static final int PAGE_SIZE = 100;
    static final String FAILED_MESSAGE =
            "凭据持久化启动审计失败：业务配置包含明文或非法密钥引用";

    private final AppSettingRepository appSettingRepository;
    private final StorageNodeRepository storageNodeRepository;
    private final SecretConfigReferenceValidator referenceValidator;
    private final StorageCredentialPolicy storageCredentialPolicy;
    private final ObjectMapper objectMapper;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate aiJdbc;

    public CredentialPersistenceStartupValidator(
            AppSettingRepository appSettingRepository,
            StorageNodeRepository storageNodeRepository,
            SecretConfigReferenceValidator referenceValidator,
            StorageCredentialPolicy storageCredentialPolicy,
            ObjectMapper objectMapper) {
        this.appSettingRepository = appSettingRepository;
        this.storageNodeRepository = storageNodeRepository;
        this.referenceValidator = referenceValidator;
        this.storageCredentialPolicy = storageCredentialPolicy;
        this.objectMapper = objectMapper;
    }

    @Override
    public int getOrder() {
        // Flyway → ManagedSecret (+200) → credentials (+250) → retired configuration guard (+300).
        return Ordered.HIGHEST_PRECEDENCE + 250;
    }

    @Override
    public void run(ApplicationArguments args) {
        Report report = auditAll();
        if (!report.clean()) {
            log.error("[CredentialPersistenceAudit] failed: {}", report);
            throw new ManagedSecretStoreException(FAILED_MESSAGE);
        }
        log.info("[CredentialPersistenceAudit] passed: scanned={} credentialFields={}",
                report.scannedRecords(), report.scannedCredentialFields());
    }

    public Report auditAll() {
        MutableReport report = new MutableReport();
        auditAiServices(report);
        auditPluginCookies(report);
        auditWebSearchCredentials(report);
        auditStorage(report);
        return report.freeze();
    }

    private void auditPluginCookies(MutableReport report) {
        // Inspect persisted credentials even when their plugin is currently removed.
        java.util.Set<String> seen=new java.util.HashSet<>();
        for(String key:com.unifiedmedia.cms.plugin.NodeDefaultSettingsService.COOKIE_SETTING_KEYS) {
            appSettingRepository.findBySettingKey(key).ifPresent(setting->{
                seen.add(key);
                auditPluginCookie(setting,report);
            });
        }
        int pageNo=0;
        while(true) {
            var page=appSettingRepository.findBySettingKeyStartingWith("plugin.node.",PageRequest.of(pageNo,PAGE_SIZE));
            for(var setting:page.getContent())
                if(setting.getSettingKey().endsWith(".secrets")&&seen.add(setting.getSettingKey())) auditPluginCookie(setting,report);
            if(!page.hasNext()) break;
            pageNo++;
        }
    }
    private void auditWebSearchCredentials(MutableReport report) {
        int pageNo=0;
        while(true) {
            var page=appSettingRepository.findBySettingKeyStartingWith("plugin.web-search.",PageRequest.of(pageNo,PAGE_SIZE));
            for(var setting:page.getContent()) if(setting.getSettingKey().endsWith(".secrets")) {
                report.scannedRecords++;
                var config=parseObject(setting.getSettingValue(),report);
                if(config==null) {report.invalidValue++;continue;}
                for(String key:config.keySet()) {
                    if(!key.matches("[A-Za-z][A-Za-z0-9_-]{0,63}"))report.invalidValue++;
                    report.scannedCredentialFields++;
                    if(config.get(key)==null) report.invalidValue++;
                    else auditSecret(config.get(key),report);
                }
            }
            if(!page.hasNext())break;
            pageNo++;
        }
    }
    private void auditPluginCookie(AppSetting setting,MutableReport report) {
                report.scannedRecords++;
                Map<String,Object> config=parseObject(setting.getSettingValue(),report);
                if(config==null) { report.invalidValue++;return; }
                for(String key:config.keySet()) {
                    if(!key.matches("[A-Za-z][A-Za-z0-9_-]{0,63}"))report.invalidValue++;
                    report.scannedCredentialFields++;
                    if(config.get(key)==null) report.invalidValue++;
                    else auditSecret(config.get(key),report);
                }
    }

    private void auditAiServices(MutableReport report) {
        if(aiJdbc==null)return; // Direct unit fixtures omit JDBC; Spring injection is mandatory.
        aiJdbc.query("SELECT api_key FROM ai_service_connections WHERE api_key IS NOT NULL",rs->{
            report.scannedRecords++;report.scannedCredentialFields++;
            Object value;
            try{value=objectMapper.readValue(rs.getString(1),Object.class);}
            catch(Exception invalid){report.invalidValue++;return;}
            auditSecret(value,report);
        });
    }

    private void auditStorage(MutableReport report) {
        int pageNo = 0;
        while (true) {
            Page<StorageNode> page = storageNodeRepository.findAll(PageRequest.of(pageNo, PAGE_SIZE));
            for (StorageNode node : page.getContent()) {
                report.scannedRecords++;
                Map<String, Object> config = parseObject(node.getConnectionConfig(), report);
                if (config == null) continue;
                StorageCredentialPolicy.ProviderSchema schema;
                try {
                    schema = storageCredentialPolicy.schema(node.getProviderType());
                } catch (IllegalArgumentException e) {
                    report.invalidValue++;
                    continue;
                }

                for (String key : config.keySet()) {
                    if (storageCredentialPolicy.isKnownSensitiveField(key)
                            && !schema.sensitiveFields().contains(key)) {
                        report.invalidValue++;
                    }
                }
                for (String field : schema.sensitiveFields()) {
                    if (!config.containsKey(field)) continue;
                    report.scannedCredentialFields++;
                    auditSecret(config.get(field), report);
                }
            }
            if (!page.hasNext()) break;
            pageNo++;
        }
    }

    private Map<String, Object> parseObject(String raw, MutableReport report) {
        if (raw == null || raw.isBlank()) {
            report.invalidValue++;
            return null;
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<>() {});
        } catch (Exception e) {
            report.invalidValue++;
            return null;
        }
    }

    private void auditSecret(Object value, MutableReport report) {
        if (value == null) return;
        if (value instanceof String) {
            report.plaintext++;
            return;
        }
        if (!(value instanceof Map<?, ?> map)) {
            report.invalidValue++;
            return;
        }
        try {
            referenceValidator.validate(map);
        } catch (SecretConfigWriteException e) {
            if (e.getErrorCode() == SecretConfigErrorCode.MISSING_MANAGED_SECRET) {
                report.missingManaged++;
            } else if (e.getErrorCode() == SecretConfigErrorCode.PERSISTENCE_FAILURE) {
                report.persistenceFailure++;
            } else {
                report.invalidReference++;
            }
        }
    }

    public record Report(long scannedRecords, long scannedCredentialFields, long plaintext,
                         long invalidValue, long invalidReference, long missingManaged,
                         long persistenceFailure) {
        public boolean clean() {
            return plaintext == 0 && invalidValue == 0 && invalidReference == 0
                    && missingManaged == 0 && persistenceFailure == 0;
        }

        @Override
        public String toString() {
            return "Report{scanned=" + scannedRecords
                    + ", credentialFields=" + scannedCredentialFields
                    + ", plaintext=" + plaintext
                    + ", invalidValue=" + invalidValue
                    + ", invalidReference=" + invalidReference
                    + ", missingManaged=" + missingManaged
                    + ", persistenceFailure=" + persistenceFailure + "}";
        }
    }

    private static final class MutableReport {
        long scannedRecords;
        long scannedCredentialFields;
        long plaintext;
        long invalidValue;
        long invalidReference;
        long missingManaged;
        long persistenceFailure;

        Report freeze() {
            return new Report(scannedRecords, scannedCredentialFields, plaintext, invalidValue,
                    invalidReference, missingManaged, persistenceFailure);
        }
    }
}
