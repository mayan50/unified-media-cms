package com.unifiedmedia.cms.security.storage;

import com.unifiedmedia.cms.pipeline.core.SecretRef;
import com.unifiedmedia.cms.pipeline.core.StorageProviderType;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Storage provider 凭据与普通连接字段的唯一权威来源（SEC-02）。
 */
@Component
public class StorageCredentialPolicy {

    private final com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry providers;
    public StorageCredentialPolicy(){this(new com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry());}
    @org.springframework.beans.factory.annotation.Autowired
    public StorageCredentialPolicy(com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry providers){this.providers=providers;}
    public com.unifiedmedia.cms.storage.spi.StorageProviderDefinition definition(String type){return providers.require(type);}
    public boolean available(String type){return providers.find(type).isPresent();}
    public void validateConfiguration(String type,Map<String,Object> ordinary,Set<String> secrets){providers.validateConfiguration(type,ordinary,secrets);}
    public ProviderSchema schema(String providerType) {
        var spec=definition(providerType).configuration();var ordinary=new java.util.LinkedHashSet<String>();var sensitive=new java.util.LinkedHashSet<String>();
        for(var field:spec.fields())(field.sensitive()?sensitive:ordinary).add(field.key());
        var required=new java.util.LinkedHashSet<>(sensitive);required.retainAll(spec.required());
        return new ProviderSchema(ordinary,sensitive,required);
    }

    /**
     * 只返回普通连接字段；任何敏感字段、未知字段或跨 provider 字段都拒绝。
     */
    public Map<String, Object> validateOrdinaryConfig(String providerType, Map<String, Object> input) {
        ProviderSchema schema = schema(providerType);
        Map<String, Object> out = new LinkedHashMap<>();
        if (input == null) return out;
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            String key = entry.getKey();
            if (!schema.ordinaryFields().contains(key)) {
                if (isKnownSensitiveField(key)) {
                    throw new IllegalArgumentException("敏感凭据必须通过 credentialUpdates 提交");
                }
                throw new IllegalArgumentException("存储连接配置包含未知字段");
            }
            out.put(key, entry.getValue());
        }
        return definition(providerType).configuration().values(out);
    }

    public void validateCredentialField(String providerType, String field) {
        if (!schema(providerType).sensitiveFields().contains(field)) {
            throw new IllegalArgumentException("凭据字段与存储类型不匹配");
        }
    }

    public boolean credentialConfigured(String providerType, String field, Object value) {
        validateCredentialField(providerType, field);
        if (!(value instanceof Map<?, ?> map)) return false;
        try {
            SecretRef ref = SecretRef.fromMap(map);
            return "managed".equals(ref.getScheme()) || "env".equals(ref.getScheme());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public Map<String, Object> publicConfig(String providerType, Map<String, Object> persistedConfig) {
        ProviderSchema schema = schema(providerType);
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : schema.ordinaryFields()) {
            if (persistedConfig != null && persistedConfig.containsKey(key)) {
                var field=definition(providerType).configuration().fields().stream().filter(f->f.key().equals(key)).findFirst().orElseThrow();
                try{out.put(key,com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec.value(field,persistedConfig.get(key),false));}
                catch(IllegalArgumentException invalid){/* Old or malformed values, especially secret references, are never projected as ordinary configuration. */}
            }
        }
        return out;
    }

    public boolean isKnownSensitiveField(String key) {
        return providers.definitions().stream().flatMap(d->d.configuration().fields().stream()).anyMatch(f->f.sensitive()&&f.key().equals(key));
    }

    public record ProviderSchema(Set<String> ordinaryFields,
                                 Set<String> sensitiveFields,
                                 Set<String> requiredCredentials) {
        public ProviderSchema {
            ordinaryFields = Set.copyOf(ordinaryFields);
            sensitiveFields = Set.copyOf(sensitiveFields);
            requiredCredentials = Set.copyOf(requiredCredentials);
        }
    }
}
