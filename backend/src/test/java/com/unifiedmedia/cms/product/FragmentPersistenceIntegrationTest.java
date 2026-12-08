package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import java.sql.DriverManager;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Connection-owned temporary tables prove the real constraint and ownership SQL, without touching main data. */
class FragmentPersistenceIntegrationTest {
    SingleConnectionDataSource data; JdbcTemplate jdbc;
    @BeforeEach void setup() throws Exception {
        data=new SingleConnectionDataSource(DriverManager.getConnection(
                System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres"),
                System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name")),
                System.getenv().getOrDefault("IT_ADMIN_PASSWORD","")),true);
        jdbc=new JdbcTemplate(data);
        jdbc.execute("CREATE TEMP TABLE assets(id uuid PRIMARY KEY)");
        jdbc.execute("CREATE TEMP TABLE collection_groups(id uuid,asset_id uuid,version_traits jsonb,organization_mode text,CONSTRAINT cg_mode_check CHECK(organization_mode IN ('CHAPTERS','VOLUMES','OMNIBUS','SINGLE')))");
        jdbc.execute("CREATE TEMP TABLE pipeline_tasks(asset_id uuid,organization_outcome jsonb)");
    }
    @AfterEach void close(){if(data!=null)data.destroy();}
    @Test void newMigrationAcceptsPartsAndKeepsAllExistingModes() {
        assertThatThrownBy(()->jdbc.update("INSERT INTO collection_groups(organization_mode) VALUES('PARTS')"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V95__text_fragment_organization.sql")).execute(data);
        for(String mode:List.of("PARTS","CHAPTERS","VOLUMES","OMNIBUS","SINGLE"))
            assertThat(jdbc.update("INSERT INTO collection_groups(organization_mode) VALUES(?)",mode)).isEqualTo(1);
        assertThatThrownBy(()->jdbc.update("INSERT INTO collection_groups(organization_mode) VALUES('GUESS')"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    @Test void persistentGroupEstablishesOwnershipWithNoTaskHistory() {
        UUID id=UUID.randomUUID();jdbc.update("INSERT INTO assets VALUES(?)",id);
        jdbc.update("INSERT INTO collection_groups(id,asset_id,version_traits,organization_mode) VALUES(?,?,?::jsonb,'SINGLE')",UUID.randomUUID(),id,"{\"fragment\":{\"scopeHash\":\"confirmed-scope\"}}");
        var assets=mock(AssetRepository.class);var versions=mock(AssetContentVersionRepository.class);var ordinary=mock(BookInputOwnership.class);
        var asset=Asset.builder().id(id).build();when(assets.lockContentOwner(id)).thenReturn(Optional.of(asset));
        var service=new BookFragmentOwnership(jdbc,assets,versions,ordinary);
        var part=new ConfirmedFragments.Part("confirmed-scope","Confirmed","/part.txt","a".repeat(64),3,"PART",List.of(1,3));
        assertThat(service.resolve(VfsFile.builder().contentHash("a".repeat(64)).build(),part)).isSameAs(asset);
        verifyNoInteractions(ordinary);
    }
}
