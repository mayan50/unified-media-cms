ALTER TABLE book_work_metadata ADD COLUMN aliases jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE book_work_metadata ADD CONSTRAINT book_work_aliases_array CHECK (jsonb_typeof(aliases)='array');
