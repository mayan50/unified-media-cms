-- Work-level observations and bounded durable scheduling; no business records are removed.
CREATE TABLE work_maintenance (
    asset_id uuid PRIMARY KEY REFERENCES assets(id) ON DELETE CASCADE,
    state varchar(24),
    message text NOT NULL DEFAULT '',
    cleanup_eligible boolean NOT NULL DEFAULT false,
    checked_at timestamp,
    next_check_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    repair_after timestamp,
    requested boolean NOT NULL DEFAULT true,
    repair_requested boolean NOT NULL DEFAULT false,
    lease_id uuid,
    lease_until timestamp,
    CHECK (state IS NULL OR state IN ('NORMAL','INCOMPLETE','UNUSABLE','UNCONFIRMED'))
);
CREATE INDEX work_maintenance_due ON work_maintenance(next_check_at,asset_id);

-- URL paths and query parameters may contain credentials: never keep these in source_url.
CREATE TABLE attachment_recovery_sources (
    attachment_id uuid PRIMARY KEY REFERENCES asset_attachments(id) ON DELETE CASCADE,
    content_hash varchar(64) NOT NULL,
    key_version integer NOT NULL,
    nonce bytea NOT NULL,
    ciphertext bytea NOT NULL
);
