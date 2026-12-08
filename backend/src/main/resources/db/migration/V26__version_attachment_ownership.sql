CREATE TABLE version_attachments (
    version_id uuid NOT NULL,
    attachment_id uuid NOT NULL,
    asset_id uuid NOT NULL,
    is_primary boolean NOT NULL DEFAULT false,
    PRIMARY KEY(version_id,attachment_id),
    FOREIGN KEY(version_id,asset_id) REFERENCES asset_content_versions(id,asset_id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    FOREIGN KEY(attachment_id,asset_id) REFERENCES asset_attachments(id,asset_id)
        ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED
);
CREATE INDEX ix_version_attachment_reference ON version_attachments(attachment_id);
INSERT INTO version_attachments(version_id,attachment_id,asset_id,is_primary)
SELECT v.id,a.id,v.asset_id,COALESCE(a.is_primary,false)
FROM asset_content_versions v JOIN asset_attachments a ON a.asset_id=v.asset_id;
-- Freeze the previously effective cover. There is no runtime common-cover fallback.
UPDATE asset_content_versions v SET cover_attachment_id=(
    SELECT a.id FROM asset_attachments a WHERE a.asset_id=v.asset_id AND a.attachment_role='COVER'
    ORDER BY COALESCE(a.is_primary,false) DESC,a.created_at,a.id LIMIT 1
) WHERE v.cover_attachment_id IS NULL;
