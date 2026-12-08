-- A requested name is not evidence that this publication created the returned object.
ALTER TABLE trash_files ADD COLUMN publication_locator_confirmed boolean NOT NULL DEFAULT false;
