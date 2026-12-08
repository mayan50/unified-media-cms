ALTER TABLE asset_attachments ADD COLUMN generated_cover_background_id uuid
    REFERENCES cover_background_resources(id);
CREATE INDEX idx_attachment_generated_background ON asset_attachments(generated_cover_background_id)
    WHERE generated_cover_background_id IS NOT NULL;
