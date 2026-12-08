-- Rich EPUB is a formal managed content representation, not an additional original backup.
-- Existing TXT representations and file rows remain unchanged.
ALTER TABLE asset_files DROP CONSTRAINT ck_content_encoding;
ALTER TABLE asset_files ADD CONSTRAINT ck_content_encoding
    CHECK (content_encoding IN ('IDENTITY','GZIP','EPUB_PACKAGE_V1'));
