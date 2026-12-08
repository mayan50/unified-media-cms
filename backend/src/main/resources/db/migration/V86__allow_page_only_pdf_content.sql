-- A managed PDF may contain only original pages. Other formats still require text.
ALTER TABLE asset_content_versions
    DROP CONSTRAINT asset_content_versions_non_whitespace_char_count_check;
ALTER TABLE asset_content_versions
    ADD CONSTRAINT asset_content_versions_non_whitespace_char_count_check
    CHECK (non_whitespace_char_count > 0 OR
           (non_whitespace_char_count = 0 AND source_format = 'PDF'));
