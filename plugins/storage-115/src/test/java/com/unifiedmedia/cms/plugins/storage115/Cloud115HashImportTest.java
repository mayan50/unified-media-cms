package com.unifiedmedia.cms.plugins.storage115;
import com.unifiedmedia.cms.storage.spi.HashImport;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class Cloud115HashImportTest {
    @TempDir Path root;
    static final Map<String,String> UPLOAD_FIELDS=Map.of("userid","12345","userkey","fixture-key","filename","file.txt","filesize","1","fileid","A".repeat(40),"target","U_1_0");
    @Test void connectionFailureBeforeUploadDoesNotAttemptACompensatingRead()throws Exception{
        for(boolean accelerated:List.of(false,true)){
            var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();var uploads=new java.util.concurrent.atomic.AtomicInteger();
            var transport=new Cloud115Client.Transport(){
                public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){
                    if(uri.getPath().equals("/app/uploadinfo"))return Cloud115StorageTest.Fake.reply(Map.of("state",true,"user_id","12345","userkey","fixture-key"));
                    return api.send(method,uri,headers,body);
                }
                public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){uploads.incrementAndGet();throw StorageProviderException.connectionUnavailable(StorageProviderException.ConnectionFailure.CONNECT_FAILED);}
            };
            var context=new Cloud115StorageTest();context.root=root;
            var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(java.time.Clock.systemUTC(),java.time.Duration.ZERO)),(u,c,p,s,a)->{throw new AssertionError("Unexpected download");}).createAdapter(context.services());
            var node=Cloud115StorageTest.node();var request=new HashImport.Request("file.txt",1,"A".repeat(40),"A".repeat(40),List.of());
            try(var batch=accelerated?adapter.openHashImportBatch(node,"/"):null){
                var error=assertThrows(StorageProviderException.class,()->{if(batch==null)adapter.importByHash(node,"/",request);else batch.importByHash(request);});
                assertEquals(StorageProviderException.ConnectionFailure.CONNECT_FAILED,error.connectionFailure());
            }
            assertEquals(1,api.lists);assertEquals(1,uploads.get());assertEquals(0,api.uploads);assertEquals(0,api.deletes);
        }
    }
    @Test void connectionFailureDuringReconciliationKeepsTheWriteUnconfirmedUntilFreshRead()throws Exception{
        for(boolean accelerated:List.of(false,true)){
            var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();var uploads=new java.util.concurrent.atomic.AtomicInteger();
            var disconnected=new java.util.concurrent.atomic.AtomicBoolean();byte[] content={1};
            var transport=new Cloud115Client.Transport(){
                public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){
                    if(uri.getPath().equals("/app/uploadinfo"))return Cloud115StorageTest.Fake.reply(Map.of("state",true,"user_id","12345","userkey","fixture-key"));
                    if(disconnected.get())throw StorageProviderException.connectionUnavailable(StorageProviderException.ConnectionFailure.DNS_FAILURE);
                    return api.send(method,uri,headers,body);
                }
                public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){
                    uploads.incrementAndGet();try{api.put("0","file.txt",content);}catch(Exception failure){throw new AssertionError(failure);}
                    disconnected.set(true);throw new StorageProviderException(StorageProviderException.Code.UNAVAILABLE);
                }
            };
            var context=new Cloud115StorageTest();context.root=root;
            var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(java.time.Clock.systemUTC(),java.time.Duration.ZERO)),(u,c,p,s,a)->{throw new AssertionError("Unexpected download");}).createAdapter(context.services());
            String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(content));
            var node=Cloud115StorageTest.node();var request=new HashImport.Request("file.txt",1,hash,hash,List.of());
            try(var batch=accelerated?adapter.openHashImportBatch(node,"/"):null){
                var error=assertThrows(StorageProviderException.class,()->{if(batch==null)adapter.importByHash(node,"/",request);else batch.importByHash(request);});
                assertEquals(StorageProviderException.ConnectionFailure.DNS_FAILURE,error.connectionFailure());
            }
            disconnected.set(false);
            try(var batch=accelerated?adapter.openHashImportBatch(node,"/"):null){
                assertEquals(HashImport.Status.EXISTS,(batch==null?adapter.importByHash(node,"/",request):batch.importByHash(request)).status());
                if(batch!=null)batch.verify();
            }
            assertEquals(1,uploads.get());assertEquals(0,api.uploads);assertEquals(0,api.deletes);
        }
    }
    @Test void encryptedUploadErrorsUseDocumentedCookieCodesBeforeInterpretingStatus()throws Exception{
        // 115driver 542720cb: UploadInitResp.statuscode -> GetErr(99/990001).
        // p115client 856e4f8f: failed state/errno envelopes distinguish login and account verification/busy.
        for(String field:List.of("statuscode","errno","errNo","code"))for(int code:List.of(99,990001,911,990005)){
            if(field.equals("statuscode")&&code!=99&&code!=990001)continue;
            var payload=new LinkedHashMap<String,Object>();payload.put("status",1);payload.put(field,code);
            if(!field.equals("statuscode"))payload.put("state",false);
            var reply=hashReply(payload);var calls=new java.util.concurrent.atomic.AtomicInteger();
            var client=new Cloud115Client(new Cloud115Client.Transport(){
                public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){throw new AssertionError("Unexpected JSON request");}
                public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){calls.incrementAndGet();return reply;}
            });
            var failure=assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,()->client.hashUpload(Cloud115StorageTest.COOKIE,UPLOAD_FIELDS),field+"="+code);
            assertEquals(code==99||code==990001?com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.AUTH_REQUIRED:com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.RATE_LIMITED,failure.code());
            assertEquals(1,calls.get());
        }
    }
    @Test void uploadStatusDoesNotOverrideAnErrorAndUnknownCodesAreNotGlobal()throws Exception{
        var payload=new java.util.concurrent.atomic.AtomicReference<Map<String,Object>>();
        var client=new Cloud115Client(new Cloud115Client.Transport(){
            public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){throw new AssertionError("Unexpected JSON request");}
            public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){try{return hashReply(payload.get());}catch(Exception failure){throw new AssertionError(failure);}}
        });
        for(int status:List.of(1,2,7))for(int code:List.of(0,701)){
            payload.set(Map.of("status",status,"statuscode",code));
            assertEquals(status,client.hashUpload(Cloud115StorageTest.COOKIE,UPLOAD_FIELDS).path("status").asInt());
        }
        // 400/402 are upload signature/parameter errors, not session expiry. Unknown fields stay local.
        for(int code:List.of(400,402,911,990005,40140116,40140117,123456)){
            payload.set(Map.of("status",2,"statuscode",code));
            assertEquals(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.INVALID_RESPONSE,
                    assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,()->client.hashUpload(Cloud115StorageTest.COOKIE,UPLOAD_FIELDS)).code());
        }
        payload.set(Map.of("state",false,"errno",123456,"status",2));
        assertEquals(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.INVALID_RESPONSE,
                assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,()->client.hashUpload(Cloud115StorageTest.COOKIE,UPLOAD_FIELDS)).code());
        payload.set(Map.of("status",4,"statuscode",0));
        assertEquals(4,client.hashUpload(Cloud115StorageTest.COOKIE,UPLOAD_FIELDS).path("status").asInt());
    }
    @Test void encryptedGlobalErrorsDoNotReconcileOrReplayWritesAndCanRecover()throws Exception{
        for(boolean accelerated:List.of(false,true))for(boolean auth:List.of(false,true)){
            var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();
            var binaryCalls=new java.util.concurrent.atomic.AtomicInteger();var recover=new java.util.concurrent.atomic.AtomicBoolean();
            var failed=hashReply(auth?Map.of("status",4,"statuscode",99):Map.of("state",false,"errno",911));
            var missed=hashReply(Map.of("status",1,"statuscode",0));
            var transport=new Cloud115Client.Transport(){
                public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){
                    if(uri.getPath().equals("/app/uploadinfo"))return Cloud115StorageTest.Fake.reply(Map.of("state",true,"user_id","12345","userkey","fixture-key"));
                    return api.send(method,uri,headers,body);
                }
                public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){binaryCalls.incrementAndGet();return recover.get()?missed:failed;}
            };
            var now=new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.now());
            var clock=new java.time.Clock(){public java.time.ZoneId getZone(){return java.time.ZoneOffset.UTC;}public java.time.Clock withZone(java.time.ZoneId zone){return this;}public java.time.Instant instant(){return now.get();}};
            var context=new Cloud115StorageTest();context.root=root;
            var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(clock,java.time.Duration.ZERO)),(u,c,p,s,a)->{throw new AssertionError("Unexpected download");}).createAdapter(context.services());
            var node=Cloud115StorageTest.node();var request=new HashImport.Request("file.txt",1,"A".repeat(40),"A".repeat(40),List.of());
            try(var batch=accelerated?adapter.openHashImportBatch(node,"/"):null){
                java.util.function.Supplier<HashImport.Result> action=()->batch==null?adapter.importByHash(node,"/",request):batch.importByHash(request);
                for(int attempt=0;attempt<2;attempt++)assertEquals(auth?com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.AUTH_REQUIRED:com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.RATE_LIMITED,
                        assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,action::get).code());
            }
            assertEquals(1,binaryCalls.get());assertEquals(1,api.lists);assertEquals(0,api.uploads);assertEquals(0,api.deletes);
            recover.set(true);
            var recoveredNode=auth?new Cloud115StorageTest.Node(node.getId(),Map.of("accountId","12345","cookie",Cloud115StorageTest.COOKIE.replace("SEID=fixture","SEID=renewed"))):node;
            if(!auth)now.updateAndGet(time->time.plusSeconds(61));
            try(var batch=accelerated?adapter.openHashImportBatch(recoveredNode,"/"):null){
                assertEquals(HashImport.Status.NOT_FOUND,(batch==null?adapter.importByHash(recoveredNode,"/",request):batch.importByHash(request)).status());
                if(batch!=null)batch.verify();
            }
            assertEquals(2,binaryCalls.get());assertEquals(0,api.uploads);assertEquals(0,api.deletes);
        }
    }
    static Cloud115Client.Reply hashReply(Map<String,Object> fields)throws Exception{
        byte[] json=Cloud115Client.JSON.writeValueAsBytes(fields);var block=new java.io.ByteArrayOutputStream();
        block.write(Math.min(15,json.length)<<4);
        if(json.length>=15){int remaining=json.length-15;while(remaining>=255){block.write(255);remaining-=255;}block.write(remaining);}
        block.write(json);var frame=new java.io.ByteArrayOutputStream();frame.write(block.size()&255);frame.write(block.size()>>>8);frame.write(block.toByteArray());frame.write(new byte[]{0,0});
        var cipher=javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,new javax.crypto.spec.SecretKeySpec(HexFormat.of().parseHex("fb1a19d652f5aaf7bc651d0f69bf422f"),"AES"),new javax.crypto.spec.IvParameterSpec(HexFormat.of().parseHex("69bf422f49960550a0ad44ec3446cb4c")));
        return new Cloud115Client.Reply(200,Map.of(),cipher.doFinal(frame.toByteArray()));
    }
    @Test void receiptFormatsAreDecodedAndUnknownFormatsUseDirectoryFallback(){
        assertEquals("101",Cloud115Client.receiptFileId("at6h000"));assertEquals("101",Cloud115Client.receiptFileId("b3q8000"));
        for(String unknown:List.of("","fixturepick","at6x000","fa12345","a!h000"))assertEquals("",Cloud115Client.receiptFileId(unknown));
    }
    @Test void acceleratedBatchReusesIndexSkipsDuplicatesAndConfirmsAllReceiptsTogether()throws Exception{
        var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();var uploads=new java.util.concurrent.atomic.AtomicInteger();
        var transport=new Cloud115Client.Transport(){
            public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){
                if(uri.getPath().equals("/app/uploadinfo"))return Cloud115StorageTest.Fake.reply(Map.of("state",true,"user_id","12345","userkey","fixture-key"));
                return api.send(method,uri,headers,body);
            }
            public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){
                int n=uploads.incrementAndGet();try{var saved=api.put("0","file"+n+".txt",new byte[]{1});return hashReply(Map.of("status",2,"file_id",saved.id()));}catch(Exception failure){throw new AssertionError(failure);}
            }
        };
        var context=new Cloud115StorageTest();context.root=root;var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(java.time.Clock.systemUTC(),java.time.Duration.ZERO)),(u,c,p,s,a)->{}).createAdapter(context.services());var node=Cloud115StorageTest.node();
        String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(new byte[]{1}));
        try(var batch=adapter.openHashImportBatch(node,"/")){
            for(int i=1;i<=3;i++){
                var request=new HashImport.Request("file"+i+".txt",1,hash,hash,List.of());
                assertEquals(HashImport.Status.IMPORTED,batch.importByHash(request).status());assertEquals(HashImport.Status.EXISTS,batch.importByHash(request).status());
            }
            assertEquals(1,api.lists);assertEquals(0,api.details);assertEquals(3,uploads.get());
            batch.verify();assertEquals(2,api.lists);assertEquals(0,api.details);
        }
        // A later batch starts from a fresh snapshot and catches an externally added same-name conflict.
        api.put("0","file1.txt",new byte[]{9});
        try(var batch=adapter.openHashImportBatch(node,"/")){
            assertEquals(HashImport.Status.CONFLICT,batch.importByHash(new HashImport.Request("file1.txt",1,hash,hash,List.of())).status());batch.verify();
        }
        assertEquals(3,uploads.get());assertEquals(3,api.lists);
        // A receipt is provisional: missing files prevent the batch from being confirmed.
        try(var batch=adapter.openHashImportBatch(node,"/")){
            var result=batch.importByHash(new HashImport.Request("file4.txt",1,hash,hash,List.of()));api.files.remove(result.path().substring(1));
            assertEquals(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.CONFLICT,assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,batch::verify).code());
        }
    }
    @Test void successfulReceiptChecksOneFileWithoutRescanningDirectory()throws Exception{
        var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();var uploads=new java.util.concurrent.atomic.AtomicInteger();
        byte[] payload=new byte[]{1,2,3};
        var transport=new Cloud115Client.Transport(){
            public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){
                if(uri.getPath().equals("/app/uploadinfo"))return Cloud115StorageTest.Fake.reply(Map.of("state",true,"user_id","12345","userkey","fixture-key"));
                return api.send(method,uri,headers,body);
            }
            public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){
                uploads.incrementAndGet();
                try{assertEquals("101",api.put("0","file.txt",payload).id());return hashReply(Map.of("status",2,"pickcode","at6h000"));}
                catch(Exception failure){throw new AssertionError(failure);}
            }
        };
        var context=new Cloud115StorageTest();context.root=root;var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(java.time.Clock.systemUTC(),java.time.Duration.ZERO)),(u,c,p,s,a)->{}).createAdapter(context.services());
        String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(payload));
        assertEquals(HashImport.Status.IMPORTED,adapter.importByHash(Cloud115StorageTest.node(),"/",new HashImport.Request("file.txt",3,hash,hash,List.of())).status());
        assertEquals(1,uploads.get());assertEquals(1,api.lists);assertEquals(1,api.details);
    }
    @Test void lostUploadReplyReconcilesCommittedFileButNeverBlindlyReplaysWrite()throws Exception{
        for(boolean accelerated:List.of(false,true))for(boolean committed:List.of(false,true)){
            var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();var uploads=new java.util.concurrent.atomic.AtomicInteger();
            byte[] payload=new byte[]{1};
            var transport=new Cloud115Client.Transport(){
                public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){
                    if(uri.getPath().equals("/app/uploadinfo"))return Cloud115StorageTest.Fake.reply(Map.of("state",true,"user_id","12345","userkey","fixture-key"));
                    return api.send(method,uri,headers,body);
                }
                public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){
                    uploads.incrementAndGet();if(committed)try{api.put("0","file.txt",payload);}catch(Exception failure){throw new AssertionError(failure);}
                    throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.UNAVAILABLE);
                }
            };
            var context=new Cloud115StorageTest();context.root=root;var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(java.time.Clock.systemUTC(),java.time.Duration.ZERO)),(u,c,p,s,a)->{}).createAdapter(context.services());
            String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(payload));var request=new HashImport.Request("file.txt",1,hash,hash,List.of());
            var node=Cloud115StorageTest.node();
            try(var batch=accelerated?adapter.openHashImportBatch(node,"/"):null){
                java.util.function.Supplier<HashImport.Result> action=()->batch==null?adapter.importByHash(node,"/",request):batch.importByHash(request);
                if(committed){assertEquals(HashImport.Status.IMPORTED,action.get().status());if(batch!=null){assertEquals(HashImport.Status.EXISTS,batch.importByHash(request).status());batch.verify();}}
                else assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,action::get);
            }
            assertEquals(1,uploads.get());assertEquals(2,api.lists);
        }
    }
    @Test void fixedRequestMatchesIndependentProtocolVector(){
        var fields=Map.of("userid","12345","userkey","fixture-key","filename","中文.txt","filesize","136","fileid","A".repeat(40),"target","U_1_77");
        var envelope=Cloud115HashCipher.encode(fields,1800000000);
        assertEquals("HQMOgKF43O7OzaN33hKNAHMAAAAA0klrjtndz1WuYe1G6hIaHPyBAAEAAABCgq/z",envelope.token());
        assertEquals("8h+v+9zHZDAPpuMW8OylYXdUfL9ibaGiVcwh7t8F+MVIipG1qVhxizmdGSbnJQ7cnEnVlTavwt4L8M7adu+E2DIAuELkf0OQlDsyAre+TKZHva73jzDA3o+XgPUHLUNdRbQ+pLnp2+ezIAZ95nQ4noE/SvzqpDRY4T6HJbaXXCsTP8uuyFpPVcxTRyG2jmL+QBoJh2uPAWHfMusf/JHXtzYH6hXs3nM4B3w8ZOPKQkKF6jti1UV2Kkm2umuVq2jmy8/sH0DdrQeOSexWSzYrYzSP83L5cYi9QdSS+6OdqpAx/vs4oDwyXZertsen2aeBEZQziBFDql9vp3VqxCPGe5LCxnHtTlXrNabsUBwFnaE=",Base64.getEncoder().encodeToString(envelope.body()));
    }
    @Test void compressedResponseAndInvalidOffsetsAreBounded(){
        assertEquals("{\"status\":2,\"statuscode\":0}",new String(Cloud115HashCipher.decode(Base64.getDecoder().decode("SKTVVTPz7jsd03b4ralZz4WmM+UTb+m6CIygeienPrE=")),java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,()->Cloud115HashCipher.decode(new byte[1]));
    }
    @Test void sameContentSkipsAndNameConflictNeverUploadsOrDeletes()throws Exception{
        var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();
        var existing=api.put("0","file.txt",new byte[]{1,2,3});var adapter=fixture.adapter(api);var node=Cloud115StorageTest.node();
        var same=new HashImport.Request("file.txt",3,existing.hash(),existing.hash(),List.of());
        assertEquals(HashImport.Status.EXISTS,adapter.importByHash(node,"/",same).status());
        var conflict=new HashImport.Request("file.txt",3,"B".repeat(40),"B".repeat(40),List.of());
        assertEquals(HashImport.Status.CONFLICT,adapter.importByHash(node,"/",conflict).status());
        assertEquals(0,api.uploads);assertEquals(0,api.deletes);
    }
    @Test void unknownDirectoryCreationInvalidatesCacheBeforeResume()throws Exception{
        var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();
        var one=new java.util.concurrent.atomic.AtomicBoolean(true);
        Cloud115Client.Transport transport=(method,uri,headers,body)->{
            var reply=api.send(method,uri,headers,body);
            if(uri.getPath().equals("/files/add")&&one.getAndSet(false)){
                try{String parent=api.files.values().stream().filter(f->f.directory()).findFirst().orElseThrow().id();api.put(parent,"file.txt",new byte[]{1});}
                catch(Exception error){throw new AssertionError(error);}
                throw new com.unifiedmedia.cms.storage.spi.StorageProviderException(com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.UNAVAILABLE);
            }return reply;
        };
        var context=new Cloud115StorageTest();context.root=root;
        var driver=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(java.time.Clock.systemUTC(),java.time.Duration.ZERO)),(u,c,p,s,a)->{}).createAdapter(context.services());
        String hash=Cloud115HashCipher.hash("SHA-1",new String(new byte[]{1},java.nio.charset.StandardCharsets.UTF_8));
        var request=new HashImport.Request("file.txt",1,hash,hash,List.of("目录"));
        assertThrows(com.unifiedmedia.cms.storage.spi.StorageProviderException.class,()->driver.importByHash(Cloud115StorageTest.node(),"/",request));
        assertEquals(HashImport.Status.EXISTS,driver.importByHash(Cloud115StorageTest.node(),"/",request).status());
        assertEquals(1,api.files.values().stream().filter(f->f.directory()).count());
    }
    @Test void batchReusesAncestorsAndUploadInfoButStillChecksDestinationBeforeAndAfterEveryWrite()throws Exception{
        var fixture=new Cloud115WriteTest();fixture.root=root;var api=fixture.new RemoteApi();
        api.files.put("42",new Cloud115WriteTest.Remote("42","0","基础",true,0,"",null));
        api.files.put("77",new Cloud115WriteTest.Remote("77","42","文包",true,0,"",null));
        var infos=new java.util.concurrent.atomic.AtomicInteger();var uploads=new java.util.concurrent.atomic.AtomicInteger();
        var payloads=List.of("one".getBytes(),"two".getBytes(),"six".getBytes());
        var transport=new Cloud115Client.Transport(){
            public Cloud115Client.Reply send(String method,java.net.URI uri,Map<String,String> headers,String body){
                if(uri.getPath().equals("/app/uploadinfo")){infos.incrementAndGet();return Cloud115StorageTest.Fake.reply(Map.of("state",true,"user_id","12345","userkey","fixture-key"));}
                return api.send(method,uri,headers,body);
            }
            public Cloud115Client.Reply sendBinary(java.net.URI uri,Map<String,String> headers,byte[] body){
                int at=uploads.getAndIncrement();
                try{api.put("77","file"+at+".txt",payloads.get(at));}catch(Exception failure){throw new AssertionError(failure);}
                return new Cloud115Client.Reply(200,Map.of(),Base64.getDecoder().decode("SKTVVTPz7jsd03b4ralZz4WmM+UTb+m6CIygeienPrE="));
            }
        };
        var context=new Cloud115StorageTest();context.root=root;
        var adapter=new Cloud115Storage(new Cloud115Runtime(new Cloud115Client(transport),new AccountRequests(java.time.Clock.systemUTC(),java.time.Duration.ZERO)),(u,c,p,s,a)->{}).createAdapter(context.services());
        var node=Cloud115StorageTest.node();var requests=new ArrayList<HashImport.Request>();
        for(int i=0;i<2;i++){
            String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(payloads.get(i)));
            requests.add(new HashImport.Request("file"+i+".txt",3,hash,hash,List.of("文包")));
            assertEquals(HashImport.Status.IMPORTED,adapter.importByHash(node,"/42",requests.get(i)).status());
        }
        assertEquals(1,infos.get());assertEquals(2,uploads.get());assertEquals(6,api.lists);
        assertEquals(HashImport.Status.EXISTS,adapter.importByHash(node,"/42",requests.get(0)).status());
        api.put("77","file0.txt",new byte[]{9});
        assertEquals(HashImport.Status.CONFLICT,adapter.importByHash(node,"/42",requests.get(0)).status());
        assertEquals(2,uploads.get());assertEquals(0,api.deletes);
        adapter.refreshDirectory(node,"/42");
        // A full refresh also expires upload credentials, rather than reusing a prior session's cached response.
        String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(payloads.get(2)));
        assertEquals(HashImport.Status.IMPORTED,adapter.importByHash(node,"/42",new HashImport.Request("file2.txt",3,hash,hash,List.of("文包"))).status());
        assertEquals(2,infos.get());assertEquals(3,uploads.get());
    }
}
