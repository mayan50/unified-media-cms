ALTER TABLE asset_attachments ADD COLUMN generated_cover_layout varchar(64);
ALTER TABLE asset_attachments ADD COLUMN generated_cover_palette varchar(64);
ALTER TABLE asset_attachments ADD CONSTRAINT ck_generated_cover_style_pair
    CHECK ((generated_cover_layout IS NULL) = (generated_cover_palette IS NULL));

CREATE TABLE book_cover_refresh (
    version_id uuid PRIMARY KEY REFERENCES asset_content_versions(id) ON DELETE CASCADE,
    requested bigint NOT NULL DEFAULT 1,
    handled bigint NOT NULL DEFAULT 0,
    run_id uuid REFERENCES pipeline_runs(id) ON DELETE SET NULL,
    run_generation bigint,
    failure_code varchar(128),
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (requested >= handled AND handled >= 0)
);
