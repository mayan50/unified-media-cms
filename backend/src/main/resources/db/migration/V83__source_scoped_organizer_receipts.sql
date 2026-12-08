-- A rule may change source connections. Keep old submitted receipts/history without
-- confusing identically named paths on two different sources.
UPDATE organizer_directory_observations o
SET path_hash=encode(sha256(convert_to(w.storage_node_id::text || ':' || o.path,'UTF8')),'hex')
FROM organizer_directory_watches w WHERE w.id=o.watch_id;
UPDATE organizer_manual_inputs i
SET path_hash=encode(sha256(convert_to(w.storage_node_id::text || ':' || i.path,'UTF8')),'hex')
FROM organizer_directory_watches w WHERE w.id=i.watch_id;
