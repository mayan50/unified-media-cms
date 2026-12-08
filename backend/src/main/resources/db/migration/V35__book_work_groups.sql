-- Flat display association only. Every member remains an independently managed work.
CREATE TABLE book_work_groups (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    row_version bigint NOT NULL DEFAULT 0,
    selected_asset_id uuid NOT NULL,
    selection_manual boolean NOT NULL DEFAULT false,
    created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE book_work_group_members (
    asset_id uuid PRIMARY KEY REFERENCES assets(id) ON DELETE CASCADE,
    group_id uuid NOT NULL REFERENCES book_work_groups(id) ON DELETE CASCADE,
    UNIQUE(asset_id,group_id)
);
CREATE INDEX ix_work_group_members_group ON book_work_group_members(group_id);
ALTER TABLE book_work_groups ADD CONSTRAINT fk_group_selection_member
    FOREIGN KEY(selected_asset_id,id) REFERENCES book_work_group_members(asset_id,group_id)
    DEFERRABLE INITIALLY DEFERRED;
