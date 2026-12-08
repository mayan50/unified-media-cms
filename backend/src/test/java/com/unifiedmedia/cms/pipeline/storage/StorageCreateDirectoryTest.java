package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 目录浏览器「新建文件夹」的适配器语义（2026-11-21 定案）：显式创建、幂等、
 * 只读/维护中如实拒绝；WebDAV 逐级 MKCOL 不静默、LOCAL 建到真实临时目录。
 * 接口默认实现（未接入建目录 API 的云盘插件）抛 UnsupportedOperationException，由服务层映射 501。
 */
class StorageCreateDirectoryTest {

    // ─── LOCAL：真实临时目录 ───

    @Test void localCreatesNestedDirectoriesIdempotentlyAndRejectsIllegalPaths(@TempDir Path temp) throws Exception {
        var writes=new com.unifiedmedia.cms.resources.LocalWriteStagingService(temp.resolve("temporary").toString());
        var adapter=new LocalStorageAdapter(writes);
        try {
            var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").build();
            Path target=temp.resolve("library").resolve("新书").resolve("待校对");
            adapter.createDirectory(node,target.toString());
            assertThat(Files.isDirectory(target)).isTrue();
            // 幂等：已存在即成功，不报错、不重建。
            adapter.createDirectory(node,target.toString());
            assertThat(Files.isDirectory(target)).isTrue();
            // 非法路径（反斜杠/协议样式）在路径解析层拦下，不上文件系统。
            assertThatThrownBy(()->adapter.createDirectory(node,temp+"\\bad"))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不合法");
        }finally{writes.close();}
    }

    @Test void localRejectsReadonlyNode(@TempDir Path temp) throws Exception {
        var writes=new com.unifiedmedia.cms.resources.LocalWriteStagingService(temp.resolve("temporary").toString());
        var adapter=new LocalStorageAdapter(writes);
        try {
            var node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").isReadonly(true).build();
            assertThatThrownBy(()->adapter.createDirectory(node,temp.resolve("x").toString()))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("只读");
        }finally{writes.close();}
    }

    // ─── WEBDAV：裸 socket mock（正确 keep-alive）───
    // 不用 com.sun.net.httpserver：它对 HEAD 的任何响应（-1 直接关连接；0 触发「HEAD 请求带内容长度」
    // 警告并断交换）都会终止连接——Apache 对幂等 HEAD 静默重试掩盖了这一点，对非幂等 MKCOL 则直接
    // NoHttpResponseException，测不出真实 WebDAV 语义。裸 socket 以 Content-Length: 0 保活连接，
    // 已用 Sardine 5.12 实测 HEAD→MKCOL 复用链路稳定通过。

    /** 极简 WebDAV mock：HEAD=存在性、MKCOL=建目录；keep-alive 连接上顺序应答多请求。 */
    private static final class RawDav implements AutoCloseable {
        final java.net.ServerSocket server;
        final Set<String> existing=ConcurrentHashMap.newKeySet();
        final List<String> mkcols=Collections.synchronizedList(new ArrayList<>());
        RawDav() throws java.io.IOException {
            existing.add("/dav");
            server=new java.net.ServerSocket();
            server.bind(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(),0));
            Thread acceptor=new Thread(()->{
                while(!server.isClosed()) {
                    try(java.net.Socket socket=server.accept()){
                        socket.setSoTimeout(10000);
                        var in=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),java.nio.charset.StandardCharsets.ISO_8859_1));
                        var out=socket.getOutputStream();
                        String line;
                        while((line=in.readLine())!=null&&!line.isEmpty()){
                            String[] parts=line.split(" ");
                            if(parts.length<3||!parts[2].startsWith("HTTP/1"))continue;
                            String method=parts[0],path=parts[1];
                            // 吞掉其余请求头；本 mock 的请求均无实体（Content-Length: 0）。
                            String header;while((header=in.readLine())!=null&&!header.isEmpty()){/* drain */}
                            int code;
                            switch(method){
                                case "MKCOL"->{mkcols.add(path);existing.add(path);code=201;}
                                case "HEAD"->{code=existing.contains(path)?200:404;}
                                default->{code=405;}
                            }
                            out.write(("HTTP/1.1 "+code+" x\r\nContent-Length: 0\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                            out.flush();
                        }
                    }catch(java.io.IOException ignored){/* 连接结束或服务器关闭 */}
                }
            },"rawdav-acceptor");
            acceptor.setDaemon(true);acceptor.start();
        }
        int port(){return server.getLocalPort();}
        @Override public void close() throws java.io.IOException {server.close();}
    }

    @Test void webdavCreatesMissingSegmentsByMkcolWalkAndIsIdempotent() throws Exception {
        try(RawDav server=new RawDav()){
            var adapter=new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),new StorageCredentialPolicy(),new WebDavClientFactory(),mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class),mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
            var node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV")
                    .connectionConfig("{\"url\":\"http://127.0.0.1:"+server.port()+"/dav/\"}").build();
            adapter.createDirectory(node,"/books/pending");
            // 两级都缺：父级先 MKCOL（按 WebDAV 集合惯例带尾斜杠）、子级后 MKCOL，顺序即递归建链。
            assertThat(server.mkcols).containsExactly("/dav/books/","/dav/books/pending");
            // 幂等：目录已存在（HEAD 200）后不再发任何 MKCOL。
            adapter.createDirectory(node,"/books/pending");
            assertThat(server.mkcols).containsExactly("/dav/books/","/dav/books/pending");
        }
    }

    @Test void webdavRejectsReadonlyNodeWithoutAnyRequest() throws Exception {
        var adapter=new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),new StorageCredentialPolicy(),new WebDavClientFactory(),mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class),mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
        var node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV").isReadonly(true)
                .connectionConfig("{\"url\":\"http://127.0.0.1:1/dav/\"}").build();
        assertThatThrownBy(()->adapter.createDirectory(node,"/x"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("只读");
    }

    // ─── 接口默认实现：未接入建目录 API 的提供方如实抛 UnsupportedOperationException ───

    @Test void defaultImplementationReportsUnsupportedWithoutGuessing() {
        StorageAdapter unsupported=new StorageAdapter(){
            public String supports(){return "STUB";}
            public com.unifiedmedia.cms.pipeline.core.ListingSample listFiles(com.unifiedmedia.cms.pipeline.core.StorageConnection node,String path,long max){throw new UnsupportedOperationException();}
            public java.nio.file.Path downloadToSandbox(com.unifiedmedia.cms.pipeline.core.StorageConnection node,com.unifiedmedia.cms.pipeline.core.VfsFile file,String taskId){throw new UnsupportedOperationException();}
            public void uploadFromSandbox(com.unifiedmedia.cms.pipeline.core.StorageConnection node,java.nio.file.Path file,String path){throw new UnsupportedOperationException();}
        };
        assertThatThrownBy(()->unsupported.createDirectory(new StorageConnectionStub(),"/x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
    /** 测试桩连接：只满足 StorageConnection 形状。 */
    private static final class StorageConnectionStub implements com.unifiedmedia.cms.pipeline.core.StorageConnection {
        public UUID getId(){return UUID.randomUUID();}
        public String getName(){return "stub";}
        public String getProviderType(){return "STUB";}
        public Boolean getIsReadonly(){return false;}
        public Boolean getIsMaintaining(){return false;}
        public String getConnectionConfig(){return "{}";}
        public Map<String,Object> getConfig(){return Map.of();}
    }
}
