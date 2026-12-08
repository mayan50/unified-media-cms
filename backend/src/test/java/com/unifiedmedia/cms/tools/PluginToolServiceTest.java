package com.unifiedmedia.cms.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.storage.spi.*;
import com.unifiedmedia.cms.tools.spi.ToolPlugin;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.awaitility.Awaitility.await;

class PluginToolServiceTest {
    @TempDir Path root;
    final Pf4jPluginManager plugins=mock(Pf4jPluginManager.class);
    final StorageNodeRepository nodes=mock(StorageNodeRepository.class);
    final StorageAdapterRegistry adapters=mock(StorageAdapterRegistry.class);
    final StorageProviderRegistry providers=mock(StorageProviderRegistry.class);
    final StorageAdapter adapter=mock(StorageAdapter.class);
    final PluginRuntimeGate gate=new PluginRuntimeGate();
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    PluginToolService service;
    final UUID nodeId=UUID.randomUUID();
    final StorageNode node=StorageNode.builder().id(nodeId).name("fixture").providerType("FIXTURE").connectionConfig("{\"accountId\":\"one\",\"cookie\":{\"$secretRef\":\"managed:fixture\"}}").isReadonly(false).isMaintaining(false).build();
    final ToolPlugin plugin=new ToolPlugin(){
        public Definition definition(){return new Definition("fixture-tool","工具","测试","HASH_IMPORT","输入","");}
        public List<Item> parse(String text){return text.lines().map(n->new Item(Integer.parseInt(n),n,"",Map.of(),null)).toList();}
        public Result execute(Item item,Storage storage){var result=storage.importByHash(new HashImport.Request(item.name(),1,"A".repeat(40),"A".repeat(40),List.of()));return new Result(Status.valueOf(result.status().name()),"safe result",result.path());}
    };
    @BeforeEach void setup()throws Exception{
        when(plugins.captureTools()).thenReturn(Map.of("fixture-tool",new Pf4jPluginManager.ToolEntry("fixture-tool","1.0",plugin,plugin.definition())));
        when(nodes.findById(nodeId)).thenReturn(Optional.of(node));when(nodes.findAll()).thenReturn(List.of(node));
        when(adapters.getAdapter("FIXTURE")).thenReturn(adapter);when(adapter.supportsHashImport()).thenReturn(true);
        var provider=mock(StorageProviderDefinition.class);when(provider.identityFields()).thenReturn(Set.of("accountId"));when(provider.capabilities()).thenReturn(Set.of(StorageProviderDefinition.Capability.HASH_IMPORT));
        when(providers.require("FIXTURE")).thenReturn(provider);when(providers.find("FIXTURE")).thenReturn(Optional.of(provider));
        when(adapter.importByHash(eq(node),eq("/"),any())).thenReturn(new HashImport.Result(HashImport.Status.IMPORTED,"/1"));
        service=create();service.restore();
    }
    PluginToolService create(){return new PluginToolService(plugins,nodes,adapters,providers,gate,json,root.toString());}
    @AfterEach void close(){service.close();}
    PluginToolService.Start input(UUID id){return new PluginToolService.Start(id,nodeId,"/","1\n2");}
    void finished(UUID id){await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100).get("state")).isEqualTo("COMPLETED"));}
    @Test void idempotentSubmitRestoresCompletedJobsWithoutCredentials()throws Exception{
        UUID id=UUID.randomUUID();service.start("fixture-tool",input(id));finished(id);service.start("fixture-tool",input(id));
        verify(adapter,times(2)).importByHash(eq(node),eq("/"),any());
        service.close();service=create();service.restore();assertThat(service.get(id,0,100).get("processed")).isEqualTo(2);
        String persisted=java.nio.file.Files.readString(root.resolve(id+".json"));assertThat(persisted).doesNotContain("managed:fixture","$secretRef","cookie");
        assertThat(json.writeValueAsString(service.tools())).doesNotContain("managed:","$secretRef","cookie");
    }
    @Test void uncertainItemContinuesWithoutReplayingItAfterRestart()throws Exception{
        var calls=new AtomicInteger();
        when(adapter.importByHash(eq(node),eq("/"),any())).thenAnswer(invocation->{
            if(calls.incrementAndGet()==1)throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
            return new HashImport.Result(HashImport.Status.IMPORTED,"/2");
        });
        UUID id=UUID.randomUUID();service.start("fixture-tool",input(id));finished(id);
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",1L,"IMPORTED",1L));
        assertThat(service.remaining(id)).isEqualTo("1\n");assertThat(calls.get()).isEqualTo(2);
        service.close();service=create();service.restore();service.resume(id);
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",1L,"IMPORTED",1L));
        assertThat(calls.get()).isEqualTo(2);
        when(adapter.importByHash(any(),anyString(),any())).thenReturn(new HashImport.Result(HashImport.Status.EXISTS,"/1"));
        UUID retry=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(retry,nodeId,"/",service.remaining(id)));finished(retry);
        assertThat(service.get(retry,0,100).get("counts")).isEqualTo(Map.of("EXISTS",1L));
    }
    @Test void identicalBatchWithNewSubmissionIdReopensPausedJobEvenAfterRestart()throws Exception{
        when(adapter.importByHash(any(),anyString(),any())).thenThrow(new StorageProviderException(StorageProviderException.Code.AUTH_REQUIRED));
        UUID original=UUID.randomUUID();service.start("fixture-tool",input(original));
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(original,0,100).get("state")).isEqualTo("PAUSED"));
        var repeated=service.start("fixture-tool",input(UUID.randomUUID()));
        assertThat(repeated).containsEntry("id",original).containsEntry("reused",true).containsEntry("state","PAUSED");
        assertThat(service.list()).hasSize(1);verify(adapter,times(1)).importByHash(any(),anyString(),any());
        service.close();service=create();service.restore();
        assertThat(service.start("fixture-tool",input(UUID.randomUUID()))).containsEntry("id",original).containsEntry("reused",true);
        assertThat(service.list()).hasSize(1);verify(adapter,times(1)).importByHash(any(),anyString(),any());
        // A completed batch is deliberately rechecked against the current cloud contents on a new submission.
        doReturn(new HashImport.Result(HashImport.Status.EXISTS,"/1")).when(adapter).importByHash(any(),anyString(),any());
        service.resume(original);finished(original);
        UUID fresh=UUID.randomUUID();assertThat(service.start("fixture-tool",input(fresh))).containsEntry("id",fresh);finished(fresh);
        assertThat(service.list()).hasSize(2);
    }
    @Test void restored45774EntryBatchReusesOriginalWithoutSchedulingAnyCloudWrite()throws Exception{
        String text=java.util.stream.IntStream.rangeClosed(1,45774).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining("\n"));
        UUID original=UUID.randomUUID();
        var saved=new PluginToolService.Saved(original,"fixture-tool","1.0",nodeId,"/",Map.of("providerType","FIXTURE","accountId","one"),plugin.parse(text),text,"PAUSED","已暂停",java.time.Instant.now(),"测试目录");
        json.writeValue(root.resolve(original+".json").toFile(),saved);
        service.close();service=create();service.restore();
        var result=service.start("fixture-tool",new PluginToolService.Start(UUID.randomUUID(),nodeId,"/",text));
        assertThat(result).containsEntry("id",original).containsEntry("total",45774).containsEntry("state","PAUSED").containsEntry("reused",true);
        assertThat(service.list()).hasSize(1);verify(adapter,never()).importByHash(any(),anyString(),any());
    }
    @Test void interruptedFinalJournalAppendKeepsCompletedItemsAndCanContinue()throws Exception{
        UUID id=UUID.randomUUID();service.start("fixture-tool",input(id));finished(id);service.close();
        Path metadata=root.resolve(id+".json"),journal=root.resolve(id+".jsonl");
        var s=json.readValue(metadata.toFile(),PluginToolService.Saved.class);
        json.writeValue(metadata.toFile(),new PluginToolService.Saved(s.id(),s.toolId(),s.version(),s.nodeId(),s.directory(),s.identity(),s.items(),s.text(),"RUNNING",s.message(),s.created(),s.directoryLabel()));
        String first=java.nio.file.Files.readAllLines(journal).get(0);
        java.nio.file.Files.writeString(journal,first+"\n{\"index\":1");
        service=create();service.restore();assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",1);
        service.resume(id);finished(id);verify(adapter,times(3)).importByHash(any(),anyString(),any());
        service.close();service=create();service.restore();assertThat(service.get(id,0,100)).containsEntry("processed",2);
    }
    @Test void readonlyAndDifferentAccountNeverResumeWrites(){
        node.setIsReadonly(true);assertThatIllegalArgumentException().isThrownBy(()->service.start("fixture-tool",input(UUID.randomUUID())));verify(adapter,never()).importByHash(any(),anyString(),any());
        node.setIsReadonly(false);when(adapter.importByHash(any(),anyString(),any())).thenThrow(new StorageProviderException(StorageProviderException.Code.AUTH_REQUIRED));
        UUID id=UUID.randomUUID();service.start("fixture-tool",input(id));
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100).get("state")).isEqualTo("PAUSED"));
        node.setConnectionConfig("{\"accountId\":\"another\"}");service.resume(id);
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100).get("message")).asString().contains("账号已变化"));
        verify(adapter,times(1)).importByHash(any(),anyString(),any());
    }
    @Test void pauseCompletesCurrentItemAndReloadCannotInterruptIt()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(adapter.importByHash(any(),anyString(),any())).thenAnswer(i->{entered.countDown();assertThat(release.await(5,TimeUnit.SECONDS)).isTrue();return new HashImport.Result(HashImport.Status.IMPORTED,"/1");});
        UUID id=UUID.randomUUID();service.start("fixture-tool",input(id));assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(()->gate.reload(()->true)).isInstanceOf(PluginOperationException.class);
        service.pause(id);release.countDown();
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100).get("state")).isEqualTo("PAUSED"));
        assertThat(service.get(id,0,100).get("processed")).isEqualTo(1);service.resume(id);finished(id);
        verify(adapter,times(2)).importByHash(any(),anyString(),any());
    }
    @Test void acceleratedBatchesConfirmBeforeCountingAndPauseAtTenThenKeepModeOnRestart()throws Exception{
        when(adapter.supportsHashImportBatch()).thenReturn(true);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var batches=new AtomicInteger();
        when(adapter.openHashImportBatch(any(),anyString())).thenAnswer(call->{int number=batches.incrementAndGet();return new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){return new HashImport.Result(HashImport.Status.IMPORTED,"/"+request.name());}
            public void verify(){if(number==1){entered.countDown();try{assertThat(release.await(5,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException failure){throw new AssertionError(failure);}}}
        };});
        UUID id=UUID.randomUUID();String text=java.util.stream.IntStream.rangeClosed(1,11).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining("\n"));
        service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/",text,"目录",true));assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
        assertThat(service.get(id,0,100)).containsEntry("processed",0).containsEntry("batchAcceleration",true);service.pause(id);release.countDown();
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",10));
        assertThat(batches.get()).isEqualTo(1);service.resume(id);finished(id);assertThat(batches.get()).isEqualTo(2);
        verify(adapter,never()).importByHash(any(),anyString(),any());
        service.close();service=create();service.restore();assertThat(service.get(id,0,100)).containsEntry("batchAcceleration",true).containsEntry("processed",11);
    }
    @Test void failedBatchVerificationStaysUnknownWhileNextBatchCompletes(){
        when(adapter.supportsHashImportBatch()).thenReturn(true);var batches=new AtomicInteger();
        when(adapter.openHashImportBatch(any(),anyString())).thenAnswer(call->{int number=batches.incrementAndGet();return new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){return new HashImport.Result(HashImport.Status.IMPORTED,"/"+request.name());}
            public void verify(){if(number==1)throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);}
        };});
        String text=java.util.stream.IntStream.rangeClosed(1,11).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining("\n"));
        UUID id=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/",text,"目录",true));finished(id);
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",10L,"IMPORTED",1L));
        assertThat(service.remaining(id).lines()).hasSize(10);assertThat(batches.get()).isEqualTo(2);
    }
    @Test void partialBatchFailureRecordsUnverifiedWritesAndContinuesAtNextItem(){
        when(adapter.supportsHashImportBatch()).thenReturn(true);var attempted=new ArrayList<String>();
        when(adapter.openHashImportBatch(any(),anyString())).thenAnswer(call->new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){
                attempted.add(request.name());if(request.name().equals("3"))throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
                return new HashImport.Result(HashImport.Status.IMPORTED,"/"+request.name());
            }
            public void verify(){}
        });
        UUID id=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/","1\n2\n3\n4\n5","目录",true));finished(id);
        assertThat(attempted).containsExactly("1","2","3","4","5");
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",3L,"IMPORTED",2L));
        assertThat(service.remaining(id)).isEqualTo("1\n2\n3\n");
    }
    @Test void globalFailuresPauseWithoutConsumingTheCurrentItem(){
        for(var code:List.of(StorageProviderException.Code.AUTH_REQUIRED,StorageProviderException.Code.RATE_LIMITED)){
            doThrow(new StorageProviderException(code)).when(adapter).importByHash(any(),anyString(),any());
            UUID id=UUID.randomUUID();service.start("fixture-tool",input(id));
            await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",0));
            doReturn(new HashImport.Result(HashImport.Status.EXISTS,"/1")).when(adapter).importByHash(any(),anyString(),any());
            service.resume(id);finished(id);assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("EXISTS",2L));
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value=StorageProviderException.Code.class,names={"AUTH_REQUIRED","RATE_LIMITED"})
    void acceleratedGlobalFailureKeepsEarlierUnverifiedWritesAndRestartsAtTheFailedItem(StorageProviderException.Code code)throws Exception{
        when(adapter.supportsHashImportBatch()).thenReturn(true);
        var attempted=new ArrayList<String>();var remote=new HashSet<String>();var fail=new java.util.concurrent.atomic.AtomicBoolean(true);
        when(adapter.openHashImportBatch(any(),anyString())).thenAnswer(call->new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){
                attempted.add(request.name());
                if(request.name().equals("3")&&fail.getAndSet(false))throw new StorageProviderException(code);
                return new HashImport.Result(remote.add(request.name())?HashImport.Status.IMPORTED:HashImport.Status.EXISTS,"/"+request.name());
            }
            public void verify(){}
        });
        String text=java.util.stream.IntStream.rangeClosed(1,12).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining("\n"));
        UUID id=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/",text,"目录",true));
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",2));
        assertThat(attempted).containsExactly("1","2","3");assertThat(remote).containsExactlyInAnyOrder("1","2");
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",2L));
        assertThat(service.remaining(id).lines()).hasSize(12);
        service.close();service=create();service.restore();service.resume(id);finished(id);
        assertThat(attempted).containsExactly("1","2","3","3","4","5","6","7","8","9","10","11","12");
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",2L,"IMPORTED",10L));
        assertThat(service.remaining(id)).isEqualTo("1\n2\n");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value=StorageProviderException.Code.class,names={"AUTH_REQUIRED","RATE_LIMITED"})
    void acceleratedGlobalFailureAtVerificationPersistsTheBatchBeforePausing(StorageProviderException.Code code)throws Exception{
        when(adapter.supportsHashImportBatch()).thenReturn(true);
        var attempted=new ArrayList<String>();var fail=new java.util.concurrent.atomic.AtomicBoolean(true);
        when(adapter.openHashImportBatch(any(),anyString())).thenAnswer(call->new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){attempted.add(request.name());return new HashImport.Result(HashImport.Status.IMPORTED,"/"+request.name());}
            public void verify(){if(fail.getAndSet(false))throw new StorageProviderException(code);}
        });
        String text=java.util.stream.IntStream.rangeClosed(1,12).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining("\n"));
        UUID id=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/",text,"目录",true));
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",10));
        assertThat(attempted).hasSize(10);assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",10L));
        service.close();service=create();service.restore();service.resume(id);finished(id);
        assertThat(attempted).containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1,12).mapToObj(Integer::toString).toList());
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",10L,"IMPORTED",2L));
        assertThat(service.remaining(id).lines()).hasSize(10);
    }
    @Test void acceleratedAccountChangeKeepsUnverifiedWritesAndDoesNotUseTheNewAccount()throws Exception{
        when(adapter.supportsHashImportBatch()).thenReturn(true);
        var attempted=new ArrayList<String>();String original=node.getConnectionConfig();
        when(adapter.openHashImportBatch(any(),anyString())).thenAnswer(call->new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){
                attempted.add(request.name());
                if(request.name().equals("2"))node.setConnectionConfig("{\"accountId\":\"another\"}");
                return new HashImport.Result(HashImport.Status.IMPORTED,"/"+request.name());
            }
            public void verify(){}
        });
        UUID id=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/","1\n2\n3","目录",true));
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",2));
        assertThat(service.get(id,0,100).get("message")).asString().contains("账号已变化");
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",2L));assertThat(attempted).containsExactly("1","2");
        node.setConnectionConfig(original);service.close();service=create();service.restore();service.resume(id);finished(id);
        assertThat(attempted).containsExactly("1","2","3");
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("UNKNOWN",2L,"IMPORTED",1L));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"DNS_FAILURE,false","DNS_FAILURE,true","CONNECT_FAILED,false","CONNECT_FAILED,true","CONNECT_TIMEOUT,false","CONNECT_TIMEOUT,true"})
    void connectionFailurePausesLaterRowsAndResumeChecksUnconfirmedCurrentFile(StorageProviderException.ConnectionFailure reason,boolean accelerated)throws Exception{
        when(adapter.supportsHashImportBatch()).thenReturn(true);
        var attempted=new ArrayList<String>();var remote=new HashSet<String>();var fail=new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.function.Function<HashImport.Request,HashImport.Result> importFile=request->{
            attempted.add(request.name());
            if(request.name().equals("3")&&fail.getAndSet(false)){
                // The earlier write may have committed; failure is from the subsequent read-only check.
                remote.add(request.name());throw StorageProviderException.connectionUnavailable(reason);
            }
            boolean created=remote.add(request.name());
            return new HashImport.Result(created?HashImport.Status.IMPORTED:HashImport.Status.EXISTS,"/"+request.name());
        };
        when(adapter.importByHash(any(),anyString(),any())).thenAnswer(call->importFile.apply(call.getArgument(2)));
        when(adapter.openHashImportBatch(any(),anyString())).thenAnswer(call->new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){return importFile.apply(request);}
            public void verify(){}
        });
        UUID id=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/","1\n2\n3\n4\n5\n6","目录",accelerated));
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",2));
        assertThat(attempted).containsExactly("1","2","3");
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of(accelerated?"UNKNOWN":"IMPORTED",2L));
        assertThat(json.valueToTree(service.get(id,0,100).get("items")).get(2).path("status").asText()).isEqualTo("PENDING");
        assertThat(service.get(id,0,100).get("message")).asString().contains("无法连接存储服务");
        service.close();service=create();service.restore();service.resume(id);finished(id);
        assertThat(attempted).containsExactly("1","2","3","3","4","5","6");
        assertThat(service.get(id,0,100).get("counts")).isEqualTo(accelerated?Map.of("UNKNOWN",2L,"EXISTS",1L,"IMPORTED",3L):Map.of("EXISTS",1L,"IMPORTED",5L));
        assertThat(remote).hasSize(6);
        assertThat(service.remaining(id)).isEqualTo(accelerated?"1\n2\n":"");
    }
    @Test void unsuccessfulFilterIncludesLaterPagesAndKeepsGlobalTotals(){
        when(adapter.importByHash(any(),anyString(),any())).thenAnswer(call->{
            var request=call.getArgument(2,HashImport.Request.class);
            if(Integer.parseInt(request.name())%2==0)throw new StorageProviderException(StorageProviderException.Code.CONFLICT);
            return new HashImport.Result(HashImport.Status.IMPORTED,"/"+request.name());
        });
        String text=java.util.stream.IntStream.rangeClosed(1,204).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining("\n"));
        UUID id=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/",text));finished(id);
        var filtered=service.get(id,100,100,true);
        assertThat(filtered).containsEntry("total",204).containsEntry("processed",204).containsEntry("matchingTotal",102);
        assertThat((List<?>)filtered.get("items")).hasSize(2);
        assertThat(json.valueToTree(filtered.get("items")).get(0).get("line").asInt()).isEqualTo(202);
        assertThat(service.get(id,0,100,false).get("matchingTotal")).isEqualTo(204);
    }
    @Test void legacyJobsDefaultOffAndPausedModeChangesOnlyOnExplicitResume()throws Exception{
        when(adapter.importByHash(any(),anyString(),any())).thenThrow(new StorageProviderException(StorageProviderException.Code.AUTH_REQUIRED));
        UUID id=UUID.randomUUID();service.start("fixture-tool",input(id));
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100).get("state")).isEqualTo("PAUSED"));
        service.close();Path file=root.resolve(id+".json");var saved=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(file.toFile());saved.remove("batchAcceleration");json.writeValue(file.toFile(),saved);
        service=create();service.restore();assertThat(service.get(id,0,100)).containsEntry("batchAcceleration",false);
        when(adapter.supportsHashImportBatch()).thenReturn(true);when(adapter.openHashImportBatch(any(),anyString())).thenReturn(new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){return new HashImport.Result(HashImport.Status.EXISTS,"/"+request.name());}public void verify(){}
        });
        assertThat(service.start("fixture-tool",new PluginToolService.Start(UUID.randomUUID(),nodeId,"/","1\n2","目录",true)))
                .containsEntry("id",id).containsEntry("reused",true).containsEntry("batchAcceleration",false);
        service.resume(id,true);finished(id);assertThat(service.get(id,0,100)).containsEntry("batchAcceleration",true);
    }
    @Test void accelerationRequiresAnExplicitlySupportedConnection(){
        assertThatIllegalArgumentException().isThrownBy(()->service.start("fixture-tool",new PluginToolService.Start(UUID.randomUUID(),nodeId,"/","1","目录",true)));
        verify(adapter,never()).openHashImportBatch(any(),anyString());assertThat(service.list()).isEmpty();
    }
    @Test void unavailableTargetIndexPausesRatherThanLoopingOrFailingEveryItem(){
        when(adapter.supportsHashImportBatch()).thenReturn(true);
        when(adapter.openHashImportBatch(any(),anyString())).thenThrow(new StorageProviderException(StorageProviderException.Code.UNAVAILABLE));
        UUID id=UUID.randomUUID();service.start("fixture-tool",new PluginToolService.Start(id,nodeId,"/","1\n2","目录",true));
        await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(()->assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("processed",0));
        verify(adapter,times(1)).openHashImportBatch(any(),anyString());
        verify(adapter,never()).importByHash(any(),anyString(),any());
    }
    @Test void restartDuringAcceleratedBatchKeepsModeAndReconcilesUnjournaledFiles()throws Exception{
        UUID id=UUID.randomUUID();var saved=new PluginToolService.Saved(id,"fixture-tool","1.0",nodeId,"/",Map.of("providerType","FIXTURE","accountId","one"),plugin.parse("1\n2"),"1\n2","RUNNING","正在执行",java.time.Instant.now(),"目录",true);
        service.close();json.writeValue(root.resolve(id+".json").toFile(),saved);service=create();service.restore();
        assertThat(service.get(id,0,100)).containsEntry("state","PAUSED").containsEntry("batchAcceleration",true).containsEntry("processed",0);
        when(adapter.supportsHashImportBatch()).thenReturn(true);when(adapter.openHashImportBatch(any(),anyString())).thenReturn(new HashImport.Batch(){
            public HashImport.Result importByHash(HashImport.Request request){return new HashImport.Result(HashImport.Status.EXISTS,"/"+request.name());}public void verify(){}
        });
        service.resume(id);finished(id);assertThat(service.get(id,0,100).get("counts")).isEqualTo(Map.of("EXISTS",2L));
        verify(adapter,never()).importByHash(any(),anyString(),any());
    }
}
