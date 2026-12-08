package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Real HTTP PROPFIND against a local DAV fixture, not a remote account acceptance. */
class WebDavFileBrowseTest {
    @Test void sourceMutationsSendStrongIfMatchAndNeverOverwriteDestination()throws Exception{
        var etag=new java.util.concurrent.atomic.AtomicReference<>("&quot;v1&quot;");
        var mutations=new java.util.concurrent.atomic.AtomicInteger();var conditional=new java.util.concurrent.atomic.AtomicReference<String>();var overwrite=new java.util.concurrent.atomic.AtomicReference<String>();
        var status=new java.util.concurrent.atomic.AtomicInteger(204);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/dav/",exchange->{try{
            if(exchange.getRequestMethod().equals("PROPFIND")){
                String xml="<d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>"+exchange.getRequestURI().getRawPath()+"</d:href><d:propstat><d:prop><d:resourcetype/><d:getetag>"+etag.get()+"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>";
                byte[] bytes=xml.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/xml");exchange.sendResponseHeaders(207,bytes.length);exchange.getResponseBody().write(bytes);
            }else{mutations.incrementAndGet();conditional.set(exchange.getRequestHeaders().getFirst("If-Match"));overwrite.set(exchange.getRequestHeaders().getFirst("Overwrite"));exchange.sendResponseHeaders(status.get(),-1);}
        }finally{exchange.close();}});server.start();
        try{
            var adapter=new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),new StorageCredentialPolicy(),new WebDavClientFactory(),mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class),mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
            var node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV").connectionConfig("{\"url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"/dav/\"}").build();
            var revision=adapter.sourceRevision(node,"/原件.txt");assertThat(revision.identity()).isEqualTo("\"v1\"");
            adapter.renameSource(node,"/原件.txt","/新名称.txt",revision);assertThat(conditional.get()).isEqualTo("\"v1\"");assertThat(overwrite.get()).isEqualTo("F");
            adapter.deleteSource(node,"/原件.txt",revision);assertThat(conditional.get()).isEqualTo("\"v1\"");
            status.set(412);assertThatThrownBy(()->adapter.deleteSource(node,"/原件.txt",revision)).hasMessageContaining("文件可能已变化");
            assertThat(mutations).hasValue(3);
            etag.set("W/&quot;v1&quot;");assertThatThrownBy(()->adapter.sourceRevision(node,"/原件.txt")).hasMessageContaining("可靠文件版本");assertThat(mutations).hasValue(3);
        }finally{server.stop(0);}
    }
    @Test void depthOneListingKeepsUnicodeMetadataAndDistinguishesFailureFromEmpty() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var depth=new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/dav/",exchange->{
            depth.set(exchange.getRequestHeaders().getFirst("Depth"));
            if(!exchange.getRequestMethod().equals("PROPFIND")){exchange.sendResponseHeaders(405,-1);exchange.close();return;}
            if(exchange.getRequestURI().getPath().contains("denied")){exchange.sendResponseHeaders(403,-1);exchange.close();return;}
            String children=exchange.getRequestURI().getPath().contains("empty")?"":"""
                <d:response><d:href>/dav/%E5%9B%BE%E4%B9%A6.txt</d:href><d:propstat><d:prop>
                <d:getcontentlength>123</d:getcontentlength><d:getlastmodified>Fri, 16 Oct 2026 08:00:00 GMT</d:getlastmodified>
                <d:resourcetype/></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                <d:response><d:href>/dav/folder/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                """;
            String xml="<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>"
                +exchange.getRequestURI().getRawPath()+"</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype>"
                +"</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"+children+"</d:multistatus>";
            byte[] bytes=xml.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/xml; charset=utf-8");
            exchange.sendResponseHeaders(207,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();
        try {
            var adapter=new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),new StorageCredentialPolicy(),new WebDavClientFactory(),
                mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class),mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
            var node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV").build();
            node.setConnectionConfig("{\"url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"/dav/\"}");
            var files=adapter.listFiles(node,"/");
            assertThat(depth.get()).isEqualTo("1");assertThat(files).hasSize(2);
            assertThat(files).filteredOn(f->!f.isDirectory()).singleElement().satisfies(f->{
                assertThat(f.getFileName()).isEqualTo("图书.txt");assertThat(f.getRemotePath()).isEqualTo("/图书.txt");
                assertThat(f.getSize()).isEqualTo(123L);assertThat(f.getLastModifiedTime()).isPositive();
            });
            assertThat(adapter.listFiles(node,"/empty")).isEmpty();
            assertThatThrownBy(()->adapter.listFiles(node,"/denied")).isInstanceOf(IllegalStateException.class).hasMessageContaining("权限");
        } finally {server.stop(0);}
    }
    // FIX-01 复核四轮反例（未知大小）：部分 WebDAV 服务对文件不回 getcontentlength
    // ——Sardine 此时返回 -1。修前适配器把 -1 原样塞进 VfsFile.size：下游把
    // 「未知」当「已知 -1 字节」——准入按 -1 计入预算（负数把可用额度越推越大）、
    // 下载前预检 test(-1) 恒通过。修后适配器边界把负值转为 null（未知大小走
    // 正常路径）；显式 0 仍是 0——正常零字节文件语义保留。
    @Test void missingContentLengthBecomesUnknownSizeAndExplicitZeroStaysZero() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/dav/",exchange->{
            if(!exchange.getRequestMethod().equals("PROPFIND")){exchange.sendResponseHeaders(405,-1);exchange.close();return;}
            // 同一响应三个文件：缺 getcontentlength、显式 0、显式 123。
            String children="""
                <d:response><d:href>/dav/no-length.txt</d:href><d:propstat><d:prop>
                <d:getlastmodified>Fri, 16 Oct 2026 08:00:00 GMT</d:getlastmodified><d:resourcetype/>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                <d:response><d:href>/dav/empty.txt</d:href><d:propstat><d:prop>
                <d:getcontentlength>0</d:getcontentlength><d:resourcetype/>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                <d:response><d:href>/dav/known.txt</d:href><d:propstat><d:prop>
                <d:getcontentlength>123</d:getcontentlength><d:resourcetype/>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
                """;
            String xml="<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>"
                +exchange.getRequestURI().getRawPath()+"</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype>"
                +"</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"+children+"</d:multistatus>";
            byte[] bytes=xml.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/xml; charset=utf-8");
            exchange.sendResponseHeaders(207,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();
        try {
            var adapter=new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),new StorageCredentialPolicy(),new WebDavClientFactory(),
                mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class),mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
            var node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV").build();
            node.setConnectionConfig("{\"url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"/dav/\"}");
            var files=adapter.listFiles(node,"/");
            java.util.function.Function<String,java.util.Optional<com.unifiedmedia.cms.pipeline.core.VfsFile>> byName=
                    name->files.stream().filter(f->name.equals(f.getFileName())).findFirst();
            assertThat(byName.apply("no-length.txt").map(com.unifiedmedia.cms.pipeline.core.VfsFile::getSize).orElse(-999L))
                    .as("缺 getcontentlength 的文件按未知大小（null）处理，不得携带 -1（修前为红）")
                    .isEqualTo(-999L);
            assertThat(byName.apply("empty.txt").map(com.unifiedmedia.cms.pipeline.core.VfsFile::getSize).orElse(-1L))
                    .as("显式 0 是正常零字节文件").isEqualTo(0L);
            assertThat(byName.apply("known.txt").map(com.unifiedmedia.cms.pipeline.core.VfsFile::getSize).orElse(-1L))
                    .isEqualTo(123L);
        } finally {server.stop(0);}
    }

    // ===== FIX-01 复核五轮组4：WebDAV 受限整件下载（真实 HTTP＋真实临时服务）=====
    // 三段契约：PROPFIND 声明大小超上限→取票前拒绝（零 GET）；元数据说谎→
    // 流内按上限截断拒绝、部分写入随失败清理；在限内→恰一份登记暂存、内容一致。
    @org.junit.jupiter.api.Test
    void exclusiveDownloadPreflightRefusesLyingMetadataIsCappedAndLandsOneCopy() throws Exception {
        var tmp=java.nio.file.Files.createTempDirectory("webdav-exclusive-");
        var declared=new java.util.concurrent.atomic.AtomicLong(-1L); // -1＝缺 getcontentlength
        var served=new java.util.concurrent.atomic.AtomicLong(60L);
        var gets=new java.util.concurrent.atomic.AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/dav/",exchange->{try{
            if(exchange.getRequestMethod().equals("PROPFIND")){
                var length=new StringBuilder();
                if(declared.get()>=0)length.append("<d:getcontentlength>").append(declared.get()).append("</d:getcontentlength>");
                String xml="<?xml version=\"1.0\"?><d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>"
                    +exchange.getRequestURI().getRawPath()+"</d:href><d:propstat><d:prop><d:resourcetype/>"
                    +length+"</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>";
                byte[] bytes=xml.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/xml; charset=utf-8");
                exchange.sendResponseHeaders(207,bytes.length);exchange.getResponseBody().write(bytes);
            }else if(exchange.getRequestMethod().equals("GET")){
                gets.incrementAndGet();
                byte[] body=new byte[(int)served.get()];java.util.Arrays.fill(body,(byte)'六');
                exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
            }else{exchange.sendResponseHeaders(405,-1);}
        }finally{exchange.close();}});server.start();
        try{
            var real=new com.unifiedmedia.cms.resources.FilesystemTemporaryFileService(tmp.resolve("resources").toString());
            var adapter=new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),new StorageCredentialPolicy(),new WebDavClientFactory(),
                real,mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
            var node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV").build();
            node.setConnectionConfig("{\"url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"/dav/\"}");
            var file=com.unifiedmedia.cms.pipeline.core.VfsFile.builder().storageNodeId(node.getId()).providerType("WEBDAV")
                    .remotePath("/book.txt").fileName("book.txt").format(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT).build();

            // 1) 声明 60 ＞ 上限 50：预检拒绝——零 GET、零暂存文件。
            declared.set(60L);
            assertThatThrownBy(()->adapter.downloadExclusive(node,file,"t1",bytes->bytes<=50L,null))
                    .isInstanceOf(com.unifiedmedia.cms.storage.spi.StorageProviderException.class)
                    .hasMessageContaining("未写入任何副本");
            assertThat(gets).as("预检拒绝发生在取内容之前").hasValue(0);
            assertThat(stagingRegularFiles(tmp.resolve("resources"))).isZero();

            // 2) 元数据说谎（声明 3、实送 100000、上限 70000）：流内越过共享预算即在落盘前拒绝，
            //    先行写入的部分随失败清理干净。
            declared.set(3L);served.set(100000L);
            assertThatThrownBy(()->adapter.downloadExclusive(node,file,"t2",bytes->bytes<=70000L,null))
                    .isInstanceOf(com.unifiedmedia.cms.storage.spi.StorageProviderException.class)
                    .hasMessageContaining("无法取得整理暂存共享预算");
            assertThat(gets).hasValue(1);
            assertThat(stagingRegularFiles(tmp.resolve("resources"))).as("部分写入随失败清理干净").isZero();

            // 3) 声明 60、上限 100：恰一份登记暂存、字节一致。
            declared.set(60L);served.set(60L);
            var staged=adapter.downloadExclusive(node,file,"t3",bytes->bytes<=100L,null);
            assertThat(java.nio.file.Files.readAllBytes(staged)).hasSize(60);
            assertThat(real.isRegistered(staged)).as("恰一份登记暂存（固化字节在册）").isTrue();
            assertThat(stagingRegularFiles(tmp.resolve("resources"))).isEqualTo(1);
            assertThat(real.releaseFile(staged).complete()).isTrue();
            assertThat(stagingRegularFiles(tmp.resolve("resources"))).isZero();
        } finally {server.stop(0);
            try(var walk=java.nio.file.Files.walk(tmp)){walk.sorted(java.util.Comparator.reverseOrder()).forEach(p->{try{java.nio.file.Files.deleteIfExists(p);}catch(Exception ignored){}});}
        }
    }
    /** 临时服务约定目录 <root>/staging 下的普通文件数（与峰值审计同口径）。 */
    private int stagingRegularFiles(java.nio.file.Path resourcesRoot) throws Exception {
        var staging=resourcesRoot.resolve("staging");
        if(!java.nio.file.Files.isDirectory(staging))return 0;
        try(var stream=java.nio.file.Files.list(staging)){
            return (int)stream.filter(java.nio.file.Files::isRegularFile).count();
        }
    }
}
