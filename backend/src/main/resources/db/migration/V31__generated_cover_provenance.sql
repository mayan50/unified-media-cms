-- Generated fallback covers must not masquerade as an explicit source/manual image.
ALTER TABLE asset_attachments ADD COLUMN generated_cover boolean NOT NULL DEFAULT false;
