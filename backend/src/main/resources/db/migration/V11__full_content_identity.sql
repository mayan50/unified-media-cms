-- Preserve rows and historical hashes, but allow new full-byte SHA-256 identities.
-- Legacy 32-character hashes remain historical data, never valid reuse evidence.
ALTER TABLE asset_files ALTER COLUMN content_hash TYPE varchar(64);
CREATE INDEX idx_asset_files_content_hash ON asset_files(content_hash);
