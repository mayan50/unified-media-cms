package com.unifiedmedia.cms.pipeline.storage;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.security.resolve.SecretConfigValueResolver;
import com.unifiedmedia.cms.security.storage.StorageCredentialPolicy;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class WebDavQuotaTest {
 @Test void standardQuotaUsesRequestedDirectoryMissingPropertiesStayUnknownAndAuthFailureIsNotEmpty()throws Exception{
  var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var mode=new AtomicInteger();var directory=new AtomicReference<String>();
  server.createContext("/dav/",request->{try{
   directory.set(request.getRequestURI().getPath());assertThat(request.getRequestMethod()).isEqualTo("PROPFIND");assertThat(request.getRequestHeaders().getFirst("Depth")).isEqualTo("0");
   String body=new String(request.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);assertThat(body).contains("quota-available-bytes","quota-used-bytes");
   if(mode.get()>=2){request.sendResponseHeaders(mode.get()==2?401:404,-1);return;}
   String props=mode.get()==0?"<d:quota-available-bytes>750</d:quota-available-bytes><d:quota-used-bytes>250</d:quota-used-bytes>":"";
   byte[] bytes=("<d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>"+request.getRequestURI().getPath()+"</d:href><d:propstat><d:prop>"+props+"</d:prop><d:status>HTTP/1.1 "+(mode.get()==0?"200 OK":"404 Not Found")+"</d:status></d:propstat></d:response></d:multistatus>").getBytes(StandardCharsets.UTF_8);
   request.getResponseHeaders().set("Content-Type","application/xml");request.sendResponseHeaders(207,bytes.length);request.getResponseBody().write(bytes);
  }finally{request.close();}});server.start();
  try{
   var adapter=new WebDAVStorageAdapter(mock(SecretConfigValueResolver.class),new StorageCredentialPolicy(),new WebDavClientFactory(),mock(com.unifiedmedia.cms.pipeline.spi.TemporaryFileService.class),mock(com.unifiedmedia.cms.pipeline.spi.FileContentCache.class));
   var node=StorageNode.builder().id(UUID.randomUUID()).providerType("WEBDAV").connectionConfig("{\"url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"/dav/\"}").build();
   assertThat(adapter.getStorageMetrics(node,"/books")).isEqualTo(new com.unifiedmedia.cms.pipeline.core.StorageMetrics(1000,250,750));assertThat(directory.get()).isEqualTo("/dav/books");
   mode.set(1);var unavailable=adapter.getStorageMetrics(node);assertThat(unavailable.totalCapacity()).isEqualTo(-1);assertThat(unavailable.availableCapacity()).isEqualTo(-1);
   mode.set(3);assertThatThrownBy(()->adapter.getStorageMetrics(node)).isInstanceOf(IllegalStateException.class);
   mode.set(2);assertThatThrownBy(()->adapter.getStorageMetrics(node)).isInstanceOf(IllegalStateException.class).hasMessageContaining("容量查询失败");
  }finally{server.stop(0);}
 }
}
