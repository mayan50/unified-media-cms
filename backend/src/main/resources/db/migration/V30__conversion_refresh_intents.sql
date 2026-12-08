-- An edit requests a refresh of an EXISTING generated EPUB. Jobs remain the
-- execution authority; this row only survives commit/restart and coalesces edits.
CREATE TABLE book_conversion_refresh (
    version_id uuid PRIMARY KEY REFERENCES asset_content_versions(id) ON DELETE CASCADE,
    requested bigint NOT NULL DEFAULT 1 CHECK (requested > 0),
    handled bigint NOT NULL DEFAULT 0 CHECK (handled >= 0 AND handled <= requested),
    run_id uuid REFERENCES pipeline_runs(id) ON DELETE SET NULL,
    run_generation bigint,
    failure_code varchar(64),
    updated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX ix_book_conversion_refresh_pending ON book_conversion_refresh(updated_at)
    WHERE handled < requested;
