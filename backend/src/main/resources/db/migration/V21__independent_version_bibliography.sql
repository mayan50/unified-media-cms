-- Freeze previously effective values once. Runtime reads must not inherit mutable work values.
ALTER TABLE asset_content_versions
    ADD COLUMN original_title text,
    ADD COLUMN tagline text,
    ADD COLUMN publish_year integer,
    ADD COLUMN authors jsonb NOT NULL DEFAULT '[]'::jsonb;

UPDATE asset_content_versions v SET
    title_override = COALESCE(v.title_override, a.title),
    summary_override = COALESCE(v.summary_override, a.summary),
    original_title = a.original_title,
    tagline = a.tagline,
    publish_year = a.publish_year,
    authors = COALESCE((SELECT jsonb_agg(names.name ORDER BY names.name)
        FROM (SELECT DISTINCT c.name FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id
              WHERE ac.asset_id=a.id AND ac.role='AUTHOR') names), '[]'::jsonb),
    publisher = COALESCE(v.publisher, b.publisher),
    language = COALESCE(v.language, b.language),
    published_date = COALESCE(v.published_date, b.published_date::text),
    pages = COALESCE(v.pages, b.pages),
    completion_status = COALESCE(v.completion_status, b.completion_status),
    translator = COALESCE(v.translator, b.extra_data->>'translator',
        (SELECT string_agg(names.name, '、' ORDER BY names.name)
         FROM (SELECT DISTINCT c.name FROM asset_creators ac JOIN creators c ON c.id=ac.creator_id
               WHERE ac.asset_id=a.id AND ac.role='TRANSLATOR') names)),
    isbn = COALESCE(v.isbn, b.extra_data->>'isbn',
        (SELECT string_agg(e.identifier, '、' ORDER BY e.identifier) FROM external_ids e
         WHERE e.asset_id=a.id AND lower(e.source) IN ('isbn','isbn10','isbn13')))
FROM assets a LEFT JOIN book_details b ON b.asset_id=a.id
WHERE v.asset_id=a.id;

ALTER TABLE asset_content_versions ADD CONSTRAINT ck_version_authors_array
    CHECK (jsonb_typeof(authors)='array');
