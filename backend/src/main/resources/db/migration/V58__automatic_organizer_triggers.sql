ALTER TABLE organizer_directory_watches
 ADD COLUMN trigger_mode varchar(16) NOT NULL DEFAULT 'INTERVAL' CHECK(trigger_mode IN ('INTERVAL','DAILY','WATCH')),
 ADD COLUMN daily_time varchar(5) NOT NULL DEFAULT '02:00',
 ADD COLUMN time_zone varchar(80) NOT NULL DEFAULT 'Asia/Shanghai',
 ADD COLUMN next_check_at timestamptz;
ALTER TABLE organizer_directory_observations ADD COLUMN stable_since timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP;
CREATE UNIQUE INDEX uq_organizer_directory_rule ON organizer_directory_watches(storage_node_id,path);
