-- Reusable public evidence, independent of disposable works and task histories.
CREATE TABLE internet_evidence_cache (
    cache_key varchar(64) PRIMARY KEY,
    payload text NOT NULL,
    expires_at timestamptz NOT NULL
);
CREATE INDEX internet_evidence_cache_expiry ON internet_evidence_cache(expires_at);
