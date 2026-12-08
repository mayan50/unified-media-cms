-- Logical identity stays in asset_content_versions; asset_files describes stored bytes.
ALTER TABLE asset_files ADD COLUMN content_encoding varchar(32) NOT NULL DEFAULT 'IDENTITY';
ALTER TABLE asset_files ADD COLUMN logical_size bigint;
ALTER TABLE asset_files ADD COLUMN resource_root text;
ALTER TABLE asset_files ADD COLUMN resource_state varchar(24) NOT NULL DEFAULT 'UNKNOWN';
ALTER TABLE asset_files ADD COLUMN resource_checked_at timestamp;
ALTER TABLE asset_files ADD CONSTRAINT ck_content_encoding CHECK (content_encoding IN ('IDENTITY','GZIP'));
ALTER TABLE asset_files ADD CONSTRAINT ck_content_logical_size CHECK (logical_size IS NULL OR logical_size >= 0);
ALTER TABLE asset_files ADD CONSTRAINT ck_resource_state
    CHECK (resource_state IN ('UNKNOWN','AVAILABLE','MISSING','CORRUPT','UNAVAILABLE'));
UPDATE asset_files SET logical_size=file_size WHERE publication_purpose='BOOK_DOCUMENT';
CREATE INDEX ix_asset_files_resource_health ON asset_files(resource_state,id)
    WHERE resource_state IN ('MISSING','CORRUPT','UNAVAILABLE');
