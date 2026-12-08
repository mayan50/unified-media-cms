-- Legacy fingerprints are not guessed. New final attachments carry their actual byte identity.
ALTER TABLE asset_attachments ADD COLUMN content_hash varchar(64);
CREATE INDEX idx_content_source_raw_hash ON asset_source_bindings(raw_content_hash);
