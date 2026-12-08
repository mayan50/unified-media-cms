CREATE TABLE reading_progress (
    file_id uuid PRIMARY KEY REFERENCES asset_files(id) ON DELETE CASCADE,
    version_id uuid,
    rendition_fingerprint varchar(128) NOT NULL,
    location jsonb NOT NULL,
    updated_at timestamptz NOT NULL
);
