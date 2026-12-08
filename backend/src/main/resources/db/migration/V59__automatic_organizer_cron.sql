ALTER TABLE organizer_directory_watches
 ADD COLUMN cron_expression varchar(200) NOT NULL DEFAULT '0 */5 * * * *';
ALTER TABLE organizer_directory_watches DROP CONSTRAINT organizer_directory_watches_trigger_mode_check;
ALTER TABLE organizer_directory_watches ADD CONSTRAINT organizer_directory_watches_trigger_mode_check
 CHECK(trigger_mode IN ('INTERVAL','DAILY','WATCH','CRON'));
