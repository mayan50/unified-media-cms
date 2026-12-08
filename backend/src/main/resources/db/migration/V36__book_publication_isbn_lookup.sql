-- Non-unique: conflicting historical identity remains visible, never auto-merged.
CREATE INDEX ix_book_work_isbn_lookup ON book_work_metadata
    (regexp_replace(upper(isbn),'[[:space:]-]','','g'));
