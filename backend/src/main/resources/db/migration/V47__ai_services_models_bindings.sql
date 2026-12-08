CREATE TABLE ai_service_connections (
    id uuid PRIMARY KEY,
    name varchar(120) NOT NULL,
    protocol varchar(24) NOT NULL CHECK (protocol IN ('ollama','openai')),
    base_url varchar(2048) NOT NULL,
    api_key jsonb,
    revision integer NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE ai_models (
    id uuid PRIMARY KEY,
    service_id uuid NOT NULL REFERENCES ai_service_connections(id) ON DELETE CASCADE,
    model_key varchar(250) NOT NULL,
    name varchar(120) NOT NULL,
    thinking varchar(12) NOT NULL DEFAULT 'auto' CHECK (thinking IN ('auto','on','off')),
    timeout_seconds integer NOT NULL DEFAULT 120 CHECK (timeout_seconds BETWEEN 5 AND 900),
    UNIQUE(service_id,model_key)
);
CREATE TABLE ai_model_bindings (
    purpose varchar(40) PRIMARY KEY CHECK (purpose IN ('default','book_analysis','web_metadata','text_extraction')),
    model_id uuid NOT NULL REFERENCES ai_models(id) ON DELETE RESTRICT
);
