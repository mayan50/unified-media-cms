-- Preserve the previous effective detail once, never read mutable work details at runtime.
ALTER TABLE asset_content_versions
    ADD COLUMN subtitle text,
    ADD COLUMN series_name text,
    ADD COLUMN series_number numeric,
    ADD COLUMN total_books integer,
    ADD COLUMN rating numeric,
    ADD COLUMN extra_data jsonb NOT NULL DEFAULT '{}'::jsonb;

UPDATE asset_content_versions v SET
    subtitle=b.subtitle,
    series_name=b.series_name,
    series_number=b.series_number,
    total_books=b.total_books,
    rating=b.rating,
    extra_data=COALESCE(b.extra_data, '{}'::jsonb) - 'translator' - 'isbn' - 'publishedDateText'
FROM book_details b WHERE b.asset_id=v.asset_id;

ALTER TABLE asset_content_versions ADD CONSTRAINT ck_version_extra_data_object
    CHECK (jsonb_typeof(extra_data)='object');
