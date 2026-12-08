package com.unifiedmedia.cms.ai;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class AiHttpTest {
    @ParameterizedTest @CsvSource({"401,AI_AUTHENTICATION","402,AI_BILLING","403,AI_AUTHENTICATION","404,AI_MODEL_LIST_UNSUPPORTED","429,AI_RATE_LIMITED","500,AI_UPSTREAM_UNAVAILABLE","400,AI_REQUEST_REJECTED"})
    void failuresUseSafeCodesAndOneAttempt(int status,String code) throws Exception {
        var requests=new AtomicInteger();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e->{requests.incrementAndGet();byte[] data="fixture-private-key-body".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(status,data.length);e.getResponseBody().write(data);e.close();});server.start();
        try{
            Throwable failure=catchThrowable(()->new AiHttp().request("http://127.0.0.1:"+server.getAddress().getPort(),"fixture-private-key",null,2));
            assertThat(failure).isInstanceOf(AiServiceException.class).hasMessageNotContaining("fixture-private");assertThat(((AiServiceException)failure).code()).isEqualTo(code);assertThat(requests).hasValue(1);
        }finally{server.stop(0);}
    }
    @Test void invalidAndOversizedResponsesDoNotBecomeNetworkErrors() throws Exception {
        var body=new java.util.concurrent.atomic.AtomicReference<>("not-json");var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e->{byte[] data=body.get().getBytes(StandardCharsets.UTF_8);try{e.sendResponseHeaders(200,data.length);e.getResponseBody().write(data);}finally{e.close();}});server.start();
        try{
            for(String response:new String[]{"not-json","x".repeat(2*1024*1024+1)}){
                body.set(response);var failure=catchThrowable(()->new AiHttp().request("http://127.0.0.1:"+server.getAddress().getPort(),null,null,2));
                assertThat(failure).isInstanceOf(AiServiceException.class);assertThat(((AiServiceException)failure).code()).isEqualTo("AI_INVALID_RESPONSE");
            }
        }finally{server.stop(0);}
    }
    @Test void customVersionedApiPrefixIsNotRewritten(){
        assertThat(AiCatalogService.endpoint("openai","https://example.invalid/api/v4","/models")).isEqualTo("https://example.invalid/api/v4/models");
        assertThat(AiCatalogService.endpoint("openai","https://example.invalid","/models")).isEqualTo("https://example.invalid/v1/models");
        assertThat(AiCatalogService.endpoint("openai","http://localhost:11434/v1","/models")).isEqualTo("http://localhost:11434/v1/models");
    }
    @Test void extraHeadersReachTheWireAlongsideBearer() throws Exception {
        var seen=new java.util.concurrent.atomic.AtomicReference<String>();var authSeen=new java.util.concurrent.atomic.AtomicReference<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",e->{
            seen.set(e.getRequestHeaders().getFirst("x-opencode-session"));
            authSeen.set(e.getRequestHeaders().getFirst("Authorization"));
            byte[] data="{\"choices\":[]}".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,data.length);e.getResponseBody().write(data);e.close();});server.start();
        try{
            var headers=AiCatalogService.sessionHeaders("https://opencode.ai/inference/go/openai/v1",java.util.UUID.nameUUIDFromBytes(new byte[16]));
            // 附加头本地回环验证传输：会话头按值原样上送，不携带密钥或密钥派生物
            new AiHttp().request("http://127.0.0.1:"+server.getAddress().getPort()+"/v1/chat/completions","fixture-private-key",Map.of("model","fixture"),2,
                Map.of("x-opencode-session","ses_umc_fixture-session"),()->false);
            assertThat(seen.get()).isEqualTo("ses_umc_fixture-session");
            assertThat(headers).containsOnlyKeys("x-opencode-session");
            assertThat(authSeen.get()).isEqualTo("Bearer fixture-private-key");
        }finally{server.stop(0);}
    }
    @Test void inFlightCancellationStopsWaitingWithoutRetry() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var cancelled=new java.util.concurrent.atomic.AtomicBoolean();var calls=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        server.createContext("/",e->{calls.incrementAndGet();entered.countDown();try{release.await(5,java.util.concurrent.TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}finally{e.close();}});server.start();
        try{
            var future=executor.submit(()->catchThrowable(()->new AiHttp().request("http://127.0.0.1:"+server.getAddress().getPort(),null,Map.of(),10,cancelled::get)));
            assertThat(entered.await(3,java.util.concurrent.TimeUnit.SECONDS)).isTrue();cancelled.set(true);
            var failure=future.get(2,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(failure).isInstanceOf(AiServiceException.class);assertThat(((AiServiceException)failure).code()).isEqualTo("AI_INTERRUPTED");assertThat(calls).hasValue(1);
        }finally{release.countDown();server.stop(0);executor.shutdownNow();}
    }
}
