package com.unifiedmedia.cms.plugins.quark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.UnifiedMediaCmsApplication;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/** Explicit opt-in: only new test folders are written; source credentials remain encrypted in memory. */
@EnabledIfEnvironmentVariable(named="CMS_CLOUD_REAL_LARGE_TRANSFER",matches="1")
class CloudCrossTransferRealAccountIntegrationTest {
    @TempDir Path root;

    @Test void oneGiBFileCanBeUploadedToQuarkCopiedTo115AndReadBack()throws Exception {
        var json=new ObjectMapper();
        var pointer=json.readTree(Path.of(System.getProperty("user.dir")).getParent().resolve("data/local-preview/current.json").toFile());
        String admin=System.getenv().getOrDefault("IT_ADMIN_URL","jdbc:postgresql://localhost:5432/postgres");
        String user=System.getenv().getOrDefault("IT_ADMIN_USERNAME",System.getProperty("user.name"));
        String password=System.getenv().getOrDefault("IT_ADMIN_PASSWORD","");
        String prefix=admin.substring(0,admin.lastIndexOf('/')+1),database="cloud_transfer_it_"+UUID.randomUUID().toString().replace("-","").substring(0,10);
        var nodeRows=new LinkedHashMap<String,String>();var secretRows=new LinkedHashMap<UUID,String>();
        try(var source=DriverManager.getConnection(prefix+pointer.path("database").asText(),user,password)){
            source.setReadOnly(true);
            try(var query=source.prepareStatement("SELECT provider_type,to_jsonb(n)::text FROM storage_nodes n WHERE provider_type IN ('QUARK','CLOUD115')");var rows=query.executeQuery()){
                while(rows.next())assertThat(nodeRows.put(rows.getString(1),rows.getString(2))).isNull();
            }
            assertThat(nodeRows.keySet()).containsExactlyInAnyOrder("QUARK","CLOUD115");
            for(String row:nodeRows.values()){
                var node=json.readTree(row);var config=node.path("connection_config");if(config.isTextual())config=json.readTree(config.asText());
                UUID secret=UUID.fromString(config.path("cookie").path("$secretRef").asText().substring("managed:".length()));
                try(var query=source.prepareStatement("SELECT to_jsonb(s)::text FROM managed_secrets s WHERE id=?")){
                    query.setObject(1,secret);try(var rows=query.executeQuery()){assertThat(rows.next()).isTrue();secretRows.put(secret,rows.getString(1));}
                }
            }
        }
        var plugins=com.unifiedmedia.cms.plugin.PluginTestCatalog.stageBuiltPlugins(root.resolve("plugins"));
        // Exercise the exact installed 115 driver without changing the running import's package.
        Files.copy(Path.of(pointer.path("release").asText()).resolve("plugins/storage-115-1.0.0.jar"),plugins.resolve("storage-115.jar"),StandardCopyOption.REPLACE_EXISTING);
        try(var connection=DriverManager.getConnection(admin,user,password);var statement=connection.createStatement()){statement.execute("CREATE DATABASE "+database);}
        try(var context=new SpringApplicationBuilder(UnifiedMediaCmsApplication.class).run(
                "--spring.datasource.url="+prefix+database,"--spring.datasource.username="+user,"--spring.datasource.password="+password,
                "--server.address=127.0.0.1","--server.port=0","--spring.config.import=","--cms.plugin.dir="+plugins,
                "--cms.security.secrets.master-key=","--cms.security.secrets.key-file="+pointer.path("keyFile").asText(),
                "--cms.content.root="+root.resolve("content"),"--cms.resources.temporary-root="+root.resolve("resources"),
                "--cms.metadata-cache.redis-host=","--cms.organizer.automation-enabled=false","--cms.maintenance.enabled=false",
                "--cms.conversions.refresh.enabled=false","--cms.covers.refresh.enabled=false")){
            var jdbc=context.getBean(JdbcTemplate.class);
            for(String row:secretRows.values())jdbc.update("INSERT INTO managed_secrets SELECT * FROM json_populate_record(NULL::managed_secrets,?::json)",row);
            var nodes=context.getBean(StorageNodeRepository.class);var selected=new LinkedHashMap<String,StorageNode>();
            for(var row:nodeRows.entrySet()){
                jdbc.update("INSERT INTO storage_nodes SELECT * FROM json_populate_record(NULL::storage_nodes,?::json)",row.getValue());
                selected.put(row.getKey(),nodes.findById(UUID.fromString(json.readTree(row.getValue()).path("id").asText())).orElseThrow());
            }
            var registry=context.getBean(StorageAdapterRegistry.class);var temporary=context.getBean(TemporaryFileService.class);
            String reuse=System.getenv().getOrDefault("CMS_CLOUD_REAL_EXISTING_PROBE","");
            if(!reuse.isBlank())assertThat(reuse).matches("/__umc_large_transfer_[a-f0-9]{32}");
            String folder=reuse.isBlank()?"/__umc_large_transfer_"+UUID.randomUUID().toString().replace("-",""):reuse;
            System.out.println("CLOUD_LARGE own folder="+folder);
            long size=1024L*1024*1024+12345;Path original=reuse.isBlank()?root.resolve("large-probe.bin"):Path.of(System.getenv("CMS_CLOUD_REAL_EXISTING_LOCAL"));
            var random=new SplittableRandom(UUID.randomUUID().getMostSignificantBits());var digest=MessageDigest.getInstance("SHA-256");
            if(reuse.isBlank())try(var output=Files.newOutputStream(original)){
                byte[] chunk=new byte[1024*1024];var buffer=ByteBuffer.wrap(chunk);
                for(long written=0;written<size;){buffer.clear();while(buffer.remaining()>=Long.BYTES)buffer.putLong(random.nextLong());int length=(int)Math.min(chunk.length,size-written);output.write(chunk,0,length);digest.update(chunk,0,length);written+=length;}
            }
            assertThat(Files.size(original)).isEqualTo(size);
            if(!reuse.isBlank())try(var input=Files.newInputStream(original)){byte[] chunk=new byte[1024*1024];for(int read;(read=input.read(chunk))>=0;)digest.update(chunk,0,read);}
            String expected=HexFormat.of().formatHex(digest.digest());
            var paths=new LinkedHashMap<String,String>();String limitedType=null;long cleanupDelay=0;
            try{
                long started=System.nanoTime();var quark=registry.getAdapter("QUARK");var sourceNode=selected.get("QUARK");
                String source=reuse.isBlank()?quark.publishFromSandbox(sourceNode,original,folder+"/large-probe.bin"):quark.canonicalPath(sourceNode,folder+"/large-probe.bin");paths.put("QUARK",source);
                System.out.println("CLOUD_LARGE QUARK "+(reuse.isBlank()?"upload verified":"existing own upload resumed")+" bytes="+size+" seconds="+(System.nanoTime()-started)/1e9);
                Path downloaded=quark.downloadToSandbox(sourceNode,VfsFile.builder().storageNodeId(sourceNode.getId()).providerType("QUARK").remotePath(source).build(),"large-cross-source");
                try{
                    assertThat(Files.size(downloaded)).isEqualTo(size);assertThat(Files.mismatch(original,downloaded)).isEqualTo(-1);
                    System.out.println("CLOUD_LARGE QUARK download verified");
                    var target=registry.getAdapter("CLOUD115");var targetNode=selected.get("CLOUD115");
                    String copied=target.publishFromSandbox(targetNode,downloaded,folder+"/large-probe.bin");paths.put("CLOUD115",copied);
                    System.out.println("CLOUD_LARGE QUARK to 115 publish verified");
                    Path finalRead=target.downloadToSandbox(targetNode,VfsFile.builder().storageNodeId(targetNode.getId()).providerType("CLOUD115").remotePath(copied).build(),"large-cross-final");
                    try{assertThat(Files.size(finalRead)).isEqualTo(size);assertThat(Files.mismatch(original,finalRead)).isEqualTo(-1);}
                    finally{temporary.releaseFile(finalRead);}
                    System.out.println("CLOUD_LARGE complete bytes="+size+" sha256="+expected+" PASS");
                }finally{temporary.releaseFile(downloaded);}
            }catch(StorageProviderException failure){
                if(failure.code()==StorageProviderException.Code.RATE_LIMITED){cleanupDelay=Math.max(60,failure.retryAfterSeconds());limitedType=paths.containsKey("QUARK")?"CLOUD115":"QUARK";}
                throw failure;
            }finally{
                if(cleanupDelay>0)java.util.concurrent.TimeUnit.SECONDS.sleep(cleanupDelay);
                for(String type:List.of("CLOUD115","QUARK")){
                    var adapter=registry.getAdapter(type);var node=selected.get(type);adapter.refreshDirectory(node,"/");
                    if(adapter.exists(node,folder)){adapter.delete(node,adapter.canonicalPath(node,folder));assertThat(adapter.exists(node,folder)).isFalse();}
                }
                System.out.println("CLOUD_LARGE own folders removed");
            }
        }finally{try(var connection=DriverManager.getConnection(admin,user,password);var statement=connection.createStatement()){statement.execute("DROP DATABASE IF EXISTS "+database+" WITH (FORCE)");}}
    }
}
