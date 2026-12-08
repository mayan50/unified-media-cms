package fixture;
import com.unifiedmedia.cms.storage.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderDefinition.Capability.*;
import java.util.*;
import java.nio.file.*;
import java.io.*;

/** Independent fixture, compiled into a real PF4J JAR only by tests. No host imports. */
public final class FixtureStorageDriver implements StorageProviderPlugin {
 public StorageProviderDefinition definition(){return new StorageProviderDefinition("__TYPE__","测试云端存储","mdi-cloud-outline",new PluginConfigurationSpec(List.of(ConfigFieldDef.text("root","存储目录",""),ConfigFieldDef.secret("apiToken","访问令牌")),Set.of("root","apiToken")),Set.of("root"),Set.of(LIST,READ,WRITE,DELETE,CAPACITY));}
 public StorageAdapter createAdapter(StoragePluginServices services){return new StorageAdapter(){
  public String supports(){return "__TYPE__";}
  private Path file(StorageConnection n,String address){
   try(var secret=services.secrets().resolveSensitiveValue(n.getConfig().get("apiToken")).orElseThrow()){
    byte[] bytes=secret.copyBytes();try{if(!new String(bytes,java.nio.charset.StandardCharsets.UTF_8).equals("test-storage-token"))throw new IllegalStateException("授权无效");}finally{Arrays.fill(bytes,(byte)0);}
   }
   Path root=Path.of((String)n.getConfig().get("root")).toAbsolutePath().normalize();
   Path target=root.resolve(address.startsWith("/")?address.substring(1):address).normalize();if(!target.startsWith(root))throw new IllegalArgumentException("无效位置");return target;
  }
  public ListingSample listFiles(StorageConnection n,String directory,long maxEntries){
   try(var paths=Files.list(file(n,directory))){var all=paths.sorted().map(p->{try{return VfsFile.builder().storageNodeId(n.getId()).providerType(supports()).fileName(p.getFileName().toString()).remotePath((directory.equals("/")?"/":directory+"/")+p.getFileName()).isDirectory(Files.isDirectory(p)).size(Files.size(p)).lastModifiedTime(Files.getLastModifiedTime(p).toMillis()).build();}catch(IOException e){throw new IllegalStateException("文件无法读取");}}).toList();return ListingSample.complete(all);}catch(IOException e){throw new IllegalStateException("目录无法读取");}
  }
  public Path downloadToSandbox(StorageConnection n,VfsFile input,String task){Path copy=services.temporaryFiles().createStagingFile();try{Files.copy(file(n,input.getRemotePath()),copy,StandardCopyOption.REPLACE_EXISTING);return copy;}catch(IOException e){services.temporaryFiles().releaseFile(copy);throw new IllegalStateException("下载失败");}}
  public void uploadFromSandbox(StorageConnection n,Path input,String address){try{Path target=file(n,address);Files.createDirectories(target.getParent());Files.copy(input,target,StandardCopyOption.REPLACE_EXISTING);}catch(IOException e){throw new IllegalStateException("上传失败");}}
  public boolean exists(StorageConnection n,String address){return Files.exists(file(n,address));}
  public void delete(StorageConnection n,String address){try{Files.delete(file(n,address));}catch(IOException e){throw new IllegalStateException("删除失败");}}
  public StorageMetrics getStorageMetrics(StorageConnection n){return new StorageMetrics(100000000000L,0,100000000000L);}
  public ConnectionTestResult testConnection(StorageConnection n){return ConnectionTestResult.ok(Files.isDirectory(file(n,"/"))?"连接正常":"目录不存在");}
 };}
}
