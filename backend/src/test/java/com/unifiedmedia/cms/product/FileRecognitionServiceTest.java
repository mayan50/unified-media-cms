package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.payload.BookDocument;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FileRecognitionServiceTest {
 @TempDir Path directory;
 final StorageNodeRepository nodes=mock(StorageNodeRepository.class);
 final StorageAdapterRegistry adapters=mock(StorageAdapterRegistry.class);
 final StorageAdapter adapter=mock(StorageAdapter.class);
 final JobSourceScanner scanner=mock(JobSourceScanner.class);
 final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
 final NodeDefaultSettingsService defaults=mock(NodeDefaultSettingsService.class);
 final TemporaryFileService temporary=mock(TemporaryFileService.class);
 final FileRecognitionService service=new FileRecognitionService(nodes,adapters,scanner,plugins,defaults,temporary);
 StorageNode node;Path file;VfsFile input;boolean broken,preview;
 class Reader implements BookReaderPlugin {
  public Set<MediaFormat> formats(){return Set.of(MediaFormat.TXT);}
  public BookPluginSettings settings(){return new BookPluginSettings("reader",new PluginConfigurationSpec(List.of(),Set.of()));}
  public Result readBook(Input input)throws java.io.IOException {
   if(broken)throw new java.io.IOException("private failure");
   return new Result(BookDocument.utf8(MediaFormat.TXT,"book.txt",Files.readString(input.source())),"test-hash",Files.size(input.source()),null,Map.of(),null);
  }
 }
 class Extraction implements BookIdentityPlugin {
  public Set<MediaFormat> formats(){return Set.of(MediaFormat.TXT);}
  public BookPluginSettings settings(){return new BookPluginSettings("extract",new PluginConfigurationSpec(List.of(),Set.of()));}
  public Result extract(Input input){
   if(preview){assertEquals("saved-model",input.model());assertNotNull(input.execution());assertNull(input.execution().runId());assertNull(input.execution().taskId());assertNotNull(input.memo());}
   else{assertNull(input.model());assertNull(input.ai());assertNull(input.memo());assertNull(input.execution());}
   return new Result(Map.of("title",FieldValue.of("合成书名",Confidence.HIGH)),"NONE",List.of());}
 }
 @BeforeEach void setup()throws Exception{
  node=new StorageNode();node.setId(UUID.randomUUID());node.setProviderType("LOCAL");node.setIsReadonly(true);
  file=Files.writeString(directory.resolve("book.txt"),"合成文件\n第一章\n测试正文");
  input=VfsFile.builder().remotePath(file.toString()).fileName("book.txt").format(MediaFormat.TXT).build();
  when(nodes.findById(node.getId())).thenReturn(Optional.of(node));when(adapters.getAdapter("LOCAL")).thenReturn(adapter);
  when(scanner.scanFiles(node,file.toString())).thenReturn(List.of(input));when(adapter.downloadToSandbox(eq(node),same(input),anyString())).thenReturn(file);
  when(plugins.captureBookReaders()).thenReturn(new BookReaderCatalog(List.of(new BookReaderCatalog.Entry("reader","1",new Reader()))));
  when(plugins.requireBookIdentity(MediaFormat.TXT)).thenReturn(new Pf4jPluginManager.IdentityCapability("extract","1",new Extraction(),null,null));
  when(defaults.effective("reader",Map.of())).thenReturn(Map.of());
 }
 @Test void readonlyFilePreviewUsesPluginsWithoutJobsOrWrites(){var result=service.recognize(new FileRecognitionService.Request(node.getId(),file.toString()));assertEquals("合成书名",result.title());assertNull(result.author());assertEquals("test-hash",result.contentHash());assertTrue(Files.exists(file));verify(temporary).releaseWorkspace(any());verify(temporary,never()).releaseFile(file);verify(adapter,never()).delete(any(),any());verify(adapter,never()).rename(any(),any(),any());verify(defaults,never()).effective(eq("extract"),anyMap());}
 @Test void explicitRecognitionUsesSavedPluginSettingsAndReadonlyExecutionScope()throws Exception{preview=true;when(defaults.effective("extract",Map.of())).thenReturn(Map.of("aiModel","saved-model"));var result=service.preview(new FileRecognitionService.Request(node.getId(),file.toString()));assertEquals(Files.size(file),result.size());assertEquals("BOOK",result.mediaType());verify(defaults).effective("extract",Map.of());verify(adapter,never()).delete(any(),any());}
 @Test void readerFailureStillReleasesOnlyItsWorkspace(){broken=true;var failure=assertThrows(IllegalArgumentException.class,()->service.recognize(new FileRecognitionService.Request(node.getId(),file.toString())));assertFalse(failure.getMessage().contains("private"));verify(temporary).releaseWorkspace(any());assertTrue(Files.exists(file));}
 @Test void directoryCannotBeSubstitutedForExactSelectedFile(){when(scanner.scanFiles(node,file.toString())).thenReturn(List.of(VfsFile.builder().remotePath(directory.resolve("other.txt").toString()).format(MediaFormat.TXT).build()));assertThrows(IllegalArgumentException.class,()->service.recognize(new FileRecognitionService.Request(node.getId(),file.toString())));verifyNoInteractions(adapters);}
 @Test void maintenanceAndRootFailBeforeDownload(){node.setIsMaintaining(true);assertThrows(IllegalArgumentException.class,()->service.recognize(new FileRecognitionService.Request(node.getId(),file.toString())));node.setIsMaintaining(false);assertThrows(IllegalArgumentException.class,()->service.recognize(new FileRecognitionService.Request(node.getId(),"/")));verifyNoInteractions(adapters);}
}
