package com.unifiedmedia.cms.product;

import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import static org.assertj.core.api.Assertions.assertThat;

/** Production count query on connection-local PostgreSQL fixtures; no services or paid providers. */
class OrganizerOutcomeCountsIntegrationTest {
    @Test void completedIncludesWarningsAndNeverPendingOrFailed() throws Exception {
        var url=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
        var user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
        try(var connection=DriverManager.getConnection(url,user,System.getenv().getOrDefault("IT_ADMIN_PASSWORD",""));var sql=connection.createStatement()){
            // TEMP relations shadow any same-named real tables only in this connection.
            sql.execute("CREATE TEMP TABLE organizer_directory_watches(id int,manual_due_at timestamp)");
            sql.execute("CREATE TEMP TABLE pipeline_runs(id int,status text)");
            sql.execute("CREATE TEMP TABLE pipeline_tasks(run_id int,file_path text,created_at timestamp,status text)");
            sql.execute("CREATE TEMP TABLE organizer_directory_observations(watch_id int,run_id int,path text,path_hash text,state text)");
            sql.execute("CREATE TEMP TABLE organizer_manual_inputs(watch_id int,path_hash text)");
            sql.execute("INSERT INTO organizer_directory_watches VALUES(1,NULL)");
            sql.execute("INSERT INTO pipeline_runs VALUES(1,'PENDING_ARBITRATION')");
            sql.execute("INSERT INTO pipeline_tasks VALUES(1,'success',now(),'SUCCESS'),(1,'warn',now(),'WARN'),(1,'pending',now(),'PENDING_ARBITRATION'),(1,'failed',now(),'FAILED')");
            sql.execute("INSERT INTO organizer_directory_observations SELECT 1,1,file_path,file_path,'SUBMITTED' FROM pipeline_tasks");
            sql.execute("INSERT INTO organizer_directory_observations VALUES(1,1,'queued','queued','SUBMITTED')");
            var field=OrganizerDirectoryWatchService.class.getDeclaredField("COUNTS");field.setAccessible(true);
            try(var result=sql.executeQuery((String)field.get(null))){
                assertThat(result.next()).isTrue();
                assertThat(result.getLong("completed")).isEqualTo(2);
                assertThat(result.getLong("attention")).isEqualTo(2);
                assertThat(result.getLong("processing")).isEqualTo(1);
                assertThat(result.getLong("submitted")).isEqualTo(5);
            }
        }
    }
}
