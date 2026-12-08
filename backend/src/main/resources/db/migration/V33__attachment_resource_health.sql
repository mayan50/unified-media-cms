ALTER TABLE asset_attachments ADD COLUMN resource_state varchar(24) NOT NULL DEFAULT 'UNKNOWN';
ALTER TABLE asset_attachments ADD COLUMN resource_checked_at timestamp;
ALTER TABLE asset_attachments ADD CONSTRAINT ck_attachment_resource_state
    CHECK (resource_state IN ('UNKNOWN','AVAILABLE','MISSING','CORRUPT','UNAVAILABLE'));
CREATE INDEX ix_attachment_resource_health ON asset_attachments(resource_state,id);
