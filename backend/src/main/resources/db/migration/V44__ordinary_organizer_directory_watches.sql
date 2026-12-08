CREATE TABLE organizer_directory_watches (
 id uuid PRIMARY KEY, storage_node_id uuid NOT NULL REFERENCES storage_nodes(id), path text NOT NULL,
 interval_minutes integer NOT NULL DEFAULT 5 CHECK(interval_minutes BETWEEN 1 AND 10080),
 enabled boolean NOT NULL DEFAULT false, initialized boolean NOT NULL DEFAULT false,
 next_scan_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,last_scan_at timestamptz,last_error text,
 created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE organizer_directory_observations (
 watch_id uuid NOT NULL REFERENCES organizer_directory_watches(id) ON DELETE CASCADE,
 path_hash varchar(64) NOT NULL,path text NOT NULL,size_bytes bigint NOT NULL,modified_millis bigint NOT NULL,
 state varchar(16) NOT NULL CHECK(state IN ('BASELINE','WAITING','SUBMITTED')),
 job_id uuid REFERENCES pipeline_jobs(id) ON DELETE SET NULL,run_id uuid REFERENCES pipeline_runs(id) ON DELETE SET NULL,
 PRIMARY KEY(watch_id,path_hash)
);
