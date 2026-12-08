ALTER TABLE assets ADD COLUMN reading_status varchar(16) NOT NULL DEFAULT 'none';
ALTER TABLE assets ADD CONSTRAINT ck_assets_reading_status CHECK (reading_status IN ('none','want','reading','done'));
