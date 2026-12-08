-- No credential migration: search providers continue to own their existing managed references.
CREATE TABLE internet_metadata_settings (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    revision INTEGER NOT NULL DEFAULT 0 CHECK (revision >= 0),
    model_id UUID REFERENCES ai_models(id) ON DELETE RESTRICT,
    search_mode VARCHAR(16) NOT NULL DEFAULT 'SEQUENTIAL' CHECK (search_mode IN ('SEQUENTIAL','ALL')),
    providers JSONB NOT NULL DEFAULT '[]'::jsonb CHECK (jsonb_typeof(providers) = 'array')
);
INSERT INTO internet_metadata_settings(singleton) VALUES (TRUE);
