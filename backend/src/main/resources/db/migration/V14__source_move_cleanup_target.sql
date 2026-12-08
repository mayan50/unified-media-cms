-- A deferred MOVE deletion must verify its committed destination before deleting its source.
ALTER TABLE trash_files ADD COLUMN move_target_node_id uuid REFERENCES storage_nodes(id);
ALTER TABLE trash_files ADD COLUMN move_target_path text;
ALTER TABLE trash_files ADD CONSTRAINT ck_source_move_target CHECK
    (source <> 'SOURCE_MOVE' OR
        (move_target_node_id IS NOT NULL AND move_target_path IS NOT NULL AND expected_content_hash IS NOT NULL));
