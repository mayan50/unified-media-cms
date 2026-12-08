-- Reuse source arbitration for suspension/resume. These columns only retain the
-- task-owned evidence and manual selection; they never write work metadata.
ALTER TABLE pipeline_internet_supplements ADD COLUMN input_hash VARCHAR(64);
ALTER TABLE pipeline_internet_supplements ADD COLUMN review_pending BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE pipeline_internet_supplements ADD COLUMN review_existing JSONB;
ALTER TABLE pipeline_internet_supplements ADD COLUMN review_patch JSONB;
ALTER TABLE pipeline_internet_supplements ADD CONSTRAINT ck_internet_review_completed
    CHECK (NOT review_pending OR (state='COMPLETED' AND input_hash IS NOT NULL AND review_patch IS NULL));
CREATE UNIQUE INDEX uk_internet_review_pending ON pipeline_internet_supplements(task_id) WHERE review_pending;
-- A changed title/author on resume is not permission for another paid query.
CREATE UNIQUE INDEX uk_internet_input_attempt ON pipeline_internet_supplements(task_id,input_hash) WHERE input_hash IS NOT NULL;
