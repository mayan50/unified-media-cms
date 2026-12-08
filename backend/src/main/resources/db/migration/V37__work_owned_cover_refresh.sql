-- Cover refresh belongs to bibliographic data, not to a movable body.
CREATE TABLE book_cover_refresh_work (
    asset_id uuid PRIMARY KEY REFERENCES assets(id) ON DELETE CASCADE,
    requested bigint NOT NULL DEFAULT 1,
    handled bigint NOT NULL DEFAULT 0,
    run_id uuid REFERENCES pipeline_runs(id) ON DELETE SET NULL,
    run_generation bigint,
    failure_code varchar(128),
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (requested >= handled AND handled >= 0)
);
WITH totals AS (
    SELECT v.asset_id,sum(q.requested)::bigint requested,sum(q.handled)::bigint handled
    FROM book_cover_refresh q JOIN asset_content_versions v ON v.id=q.version_id GROUP BY v.asset_id
), latest AS (
    SELECT DISTINCT ON (v.asset_id) v.asset_id,q.*
    FROM book_cover_refresh q JOIN asset_content_versions v ON v.id=q.version_id
    ORDER BY v.asset_id,q.updated_at DESC,q.version_id
)
INSERT INTO book_cover_refresh_work(asset_id,requested,handled,run_id,run_generation,failure_code,updated_at)
SELECT t.asset_id,t.requested,t.handled,l.run_id,
    CASE WHEN l.run_generation IS NULL THEN NULL ELSE LEAST(t.requested,t.handled+GREATEST(0,l.run_generation-l.handled)) END,
    l.failure_code,l.updated_at FROM totals t JOIN latest l ON l.asset_id=t.asset_id;
DROP TABLE book_cover_refresh;
ALTER TABLE book_cover_refresh_work RENAME TO book_cover_refresh;
