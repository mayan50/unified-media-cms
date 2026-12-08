package com.unifiedmedia.cms.pipeline.spi;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class WebSearchHttpTest {
    @Test void missingOrRelativeResultLinksAreSkippedWithoutCrashing() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        for(String link:java.util.List.of("","/book/1","example.com/book")) {
            var node=mapper.createObjectNode().put("title","Book").put("link",link);
            assertNull(WebSearchHttp.result(node,"link","snippet"));
        }
    }
    @Test void timeoutAndConnectionFailureHaveDifferentCodes() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/slow",exchange->{try {Thread.sleep(800);}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{exchange.close();}});
        server.start();
        int port=server.getAddress().getPort();
        try {
            var transport=WebSearchHttp.transport(java.time.Duration.ofSeconds(1),java.time.Duration.ofMillis(200));
            var timeout=assertThrows(WebSearchException.class,()->transport.get(URI.create("http://127.0.0.1:"+port+"/slow"),Map.of()));
            assertEquals(WebSearchException.Code.TIMEOUT,timeout.code());
        } finally {server.stop(0);}
        var disconnected=assertThrows(WebSearchException.class,()->WebSearchHttp.transport().get(URI.create("http://127.0.0.1:"+port+"/"),Map.of()));
        assertEquals(WebSearchException.Code.NETWORK,disconnected.code());
    }
    @Test void localTransportHasNoRedirectRetryOrErrorLeak() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var calls=new AtomicInteger();
        server.createContext("/auth",exchange->{calls.incrementAndGet();byte[] body="api_key=fixture-secret".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(401,body.length);exchange.getResponseBody().write(body);exchange.close();});
        server.createContext("/redirect",exchange->{exchange.getResponseHeaders().add("Location","/auth");exchange.sendResponseHeaders(302,-1);exchange.close();});
        server.createContext("/bad",exchange->{byte[] body="not json api_key=fixture-secret".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});
        server.start();
        try {
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            var transport=WebSearchHttp.transport();
            var auth=assertThrows(WebSearchException.class,()->transport.get(URI.create(base+"/auth"),Map.of()));
            assertEquals(WebSearchException.Code.AUTH,auth.code());assertFalse(auth.toString().contains("fixture-secret"));assertNull(auth.getCause());assertEquals(1,calls.get());
            var redirect=assertThrows(WebSearchException.class,()->transport.get(URI.create(base+"/redirect"),Map.of()));
            assertEquals(WebSearchException.Code.INVALID_RESPONSE,redirect.code());assertEquals(1,calls.get());
            var bad=assertThrows(WebSearchException.class,()->transport.get(URI.create(base+"/bad"),Map.of()));
            assertEquals(WebSearchException.Code.INVALID_RESPONSE,bad.code());assertFalse(bad.toString().contains("fixture-secret"));
        } finally {server.stop(0);}
    }
    @Test void upstreamErrorCodesAreClassifiedWithoutLeakingDetails() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        String[] codes={"SUBSCRIPTION_TOKEN_INVALID","SUBSCRIPTION_TOKEN_EXPIRED","QUOTA_LIMITED","RATE_LIMITED","VALIDATION","INTERNAL"};
        WebSearchException.Code[] expected={WebSearchException.Code.AUTH,WebSearchException.Code.AUTH,WebSearchException.Code.QUOTA,WebSearchException.Code.RATE_LIMIT,WebSearchException.Code.INVALID_REQUEST,WebSearchException.Code.SERVICE};
        for(int i=0;i<codes.length;i++) {
            final int index=i;
            server.createContext("/error"+i,exchange->{
                byte[] body=("{\"error\":{\"code\":\""+codes[index]+"\",\"detail\":\"api_key=private-fixture\"}}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(index==5?503:422,body.length);exchange.getResponseBody().write(body);exchange.close();
            });
        }
        server.start();
        try {
            for(int i=0;i<codes.length;i++) {
                final var uri=URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/error"+i);
                var failure=assertThrows(WebSearchException.class,()->WebSearchHttp.transport().get(uri,Map.of()));
                assertEquals(expected[i],failure.code());assertNull(failure.getCause());assertFalse(failure.toString().contains("private-fixture"));
            }
        } finally {server.stop(0);}
    }
}
