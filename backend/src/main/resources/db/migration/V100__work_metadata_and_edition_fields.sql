-- Align work metadata and content version columns with the unified 3-layer sidecar schema (work.json / group.json / <item>.json).
ALTER TABLE book_work_metadata ADD COLUMN IF NOT EXISTS original_summary text;
ALTER TABLE book_work_metadata ADD COLUMN IF NOT EXISTS countries jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE book_work_metadata ADD COLUMN IF NOT EXISTS age_rating text;
ALTER TABLE book_work_metadata ADD COLUMN IF NOT EXISTS publishers jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE asset_content_versions ADD COLUMN IF NOT EXISTS edition text;
