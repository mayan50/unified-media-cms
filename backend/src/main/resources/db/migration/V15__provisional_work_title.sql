-- Only new ingestion placeholders are marked. Never guess provenance of existing titles.
ALTER TABLE assets ADD COLUMN title_provisional boolean NOT NULL DEFAULT false;
