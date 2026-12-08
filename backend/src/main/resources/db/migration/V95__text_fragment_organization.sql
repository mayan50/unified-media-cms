-- Split text files are parts of one body, not numbered published volumes.
ALTER TABLE collection_groups DROP CONSTRAINT cg_mode_check;
ALTER TABLE collection_groups ADD CONSTRAINT cg_mode_check
    CHECK (organization_mode IN ('CHAPTERS','VOLUMES','OMNIBUS','SINGLE','PARTS'));
