package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import org.junit.jupiter.api.*;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * D-3 修复：JjwxcHttpClient 单元测试。
 * <p>
 * 验证超时配置和重试逻辑。
 */
class JjwxcHttpClientTest {
    @Test void timeoutDoesNotMultiplyNodeRetryBudgetOrSleepInternally() throws Exception {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var release=new java.util.concurrent.CountDownLatch(1);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            calls.incrementAndGet();try{release.await(5,java.util.concurrent.TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}finally{exchange.close();}
        });server.start();
        try(var client=new JjwxcHttpClient(){@Override protected int timeoutMillis(){return 250;}}) {
            assertThrows(java.net.SocketTimeoutException.class,()->client.fetchHtml("http://127.0.0.1:"+server.getAddress().getPort()+"/"));
            assertEquals(1,calls.get());
        } finally {release.countDown();server.stop(0);}
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void realHttp200AccessPageIsRejectedForHtmlAndJson(boolean json) throws Exception {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            calls.incrementAndGet();
            byte[] body="<html><title>安全验证</title>fixture-private-token</html>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);
            try(var out=exchange.getResponseBody()) {out.write(body);} finally {exchange.close();}
        });server.start();
        try(var client=new JjwxcHttpClient()) {
            var error=assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,()->{
                String url="http://127.0.0.1:"+server.getAddress().getPort()+"/";
                if(json) client.fetchJson(url); else client.fetchHtml(url);
            });
            assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.Reason.ACCESS_DENIED,error.getReason());
            assertEquals(1,calls.get());assertFalse(error.retryable());
            assertFalse(error.toString().contains("fixture"));assertNull(error.getCause());
        } finally {server.stop(0);}
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={401,403,429,500,503,504})
    void realHttpStatusBecomesSafeTypedFailure(int status) throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            byte[] body="fixture-private-cookie-upstream".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status,body.length);
            try(var out=exchange.getResponseBody()) {out.write(body);} finally {exchange.close();}
        });
        server.start();
        try(var client=new JjwxcHttpClient()) {
            var failure=assertThrows(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class,
                    ()->client.fetchHtml("http://127.0.0.1:"+server.getAddress().getPort()+"/?token=fixture"));
            assertEquals(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.httpStatus(status).getReason(),failure.getReason());
            assertFalse(failure.toString().contains("fixture"));assertNull(failure.getCause());
        } finally {server.stop(0);}
    }

    @Test
    @DisplayName("默认构造函数：cookie 为 null")
    void defaultConstructor() {
        try (JjwxcHttpClient client = new JjwxcHttpClient()) {
            assertFalse(client.isClosed());
        }
    }

    @Test
    @DisplayName("Cookie 使用防御性副本并在关闭时清零")
    void cookieIsDefensivelyCopiedAndClearedOnClose() throws Exception {
        byte[] input = "fixture_cookie=secret".getBytes(StandardCharsets.UTF_8);
        byte[] original = Arrays.copyOf(input, input.length);
        JjwxcHttpClient client = new JjwxcHttpClient(input);

        Field field = JjwxcHttpClient.class.getDeclaredField("cookieBytes");
        field.setAccessible(true);
        byte[] internal = (byte[]) field.get(client);
        assertNotSame(input, internal);
        assertArrayEquals(original, internal);

        Arrays.fill(input, (byte) 0);
        assertArrayEquals(original, internal, "修改调用方数组不应影响客户端内部副本");

        client.close();
        assertDoesNotThrow(client::close, "重复关闭必须幂等");
        assertTrue(client.isClosed());
        assertArrayEquals(new byte[internal.length], internal);
        assertNull(field.get(client));
    }

    @Test
    @DisplayName("关闭后请求立即失败且不访问网络")
    void fetchAfterCloseFailsBeforeNetwork() {
        JjwxcHttpClient client = new JjwxcHttpClient();
        client.close();

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> client.fetchHtml("http://127.0.0.1:1/never-called"));
        assertEquals("JjwxcHttpClient 已关闭", error.getMessage());
    }
}
