CREATE TABLE audiobook_listening_progress (
    asset_id uuid PRIMARY KEY REFERENCES assets(id) ON DELETE CASCADE,
    file_id uuid NOT NULL REFERENCES asset_files(id) ON DELETE CASCADE,
    position_ms bigint NOT NULL CHECK (position_ms >= 0)
);
