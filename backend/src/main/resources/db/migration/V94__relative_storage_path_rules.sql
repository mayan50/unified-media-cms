-- A path rule is relative to the output selected for this run. Existing destinations
-- are retained for already-configured legacy automatic publishers, never rewritten.
ALTER TABLE storage_routings ADD COLUMN library_id uuid REFERENCES media_libraries(id) ON DELETE CASCADE;
ALTER TABLE storage_routings ALTER COLUMN primary_node_id DROP NOT NULL;
ALTER TABLE storage_routings ALTER COLUMN output_directory DROP NOT NULL;
ALTER TABLE storage_routings DROP CONSTRAINT IF EXISTS uk_routing_category_role;
CREATE UNIQUE INDEX uk_routing_global_category_role ON storage_routings(media_category, attachment_role) WHERE library_id IS NULL;
CREATE UNIQUE INDEX uk_routing_library_category_role ON storage_routings(library_id, media_category, attachment_role) WHERE library_id IS NOT NULL;
ALTER TABLE library_scan_jobs ADD COLUMN path_rules jsonb;
