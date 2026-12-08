-- SEC-02：清除旧开发配置中的明文凭据。
-- 不自动加密、不双读、不删除业务行；已是 JSON object 的 secretRef 保持原样，
-- 由启动只读审计继续验证其严格结构与存在性。

UPDATE app_settings
SET setting_value = setting_value - 'apiKey',
    updated_at = CURRENT_TIMESTAMP
WHERE setting_key = 'llm_config'
  AND setting_value ? 'apiKey'
  AND jsonb_typeof(setting_value -> 'apiKey') = 'string';

UPDATE storage_nodes
SET connection_config = connection_config - 'password'
WHERE provider_type = 'WEBDAV'
  AND connection_config ? 'password'
  AND jsonb_typeof(connection_config -> 'password') = 'string';

UPDATE storage_nodes
SET connection_config = connection_config - 'accessKey'
WHERE provider_type IN ('S3', 'MINIO')
  AND connection_config ? 'accessKey'
  AND jsonb_typeof(connection_config -> 'accessKey') = 'string';

UPDATE storage_nodes
SET connection_config = connection_config - 'secretKey'
WHERE provider_type IN ('S3', 'MINIO')
  AND connection_config ? 'secretKey'
  AND jsonb_typeof(connection_config -> 'secretKey') = 'string';
