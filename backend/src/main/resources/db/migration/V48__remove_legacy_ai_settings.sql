-- User approved a clean AI rebuild, without importing old single-provider settings.
-- History and managed secrets are intentionally retained: old snapshots may reference them.
DELETE FROM app_settings WHERE setting_key IN (
    'llm_config', 'plugin.node.BookTextAnalyzerNode', 'plugin.node.BookTextAnalyzerNode.secrets'
);
