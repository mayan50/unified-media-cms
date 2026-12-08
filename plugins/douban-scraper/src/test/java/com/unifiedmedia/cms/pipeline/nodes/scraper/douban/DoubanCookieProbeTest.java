package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class DoubanCookieProbeTest {
    @Test void actualHttpProbeDoesNotFollowRedirectOrTreatDeniedPageAsLogin() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var code=new java.util.concurrent.atomic.AtomicInteger(302);
        server.createContext("/mine/",exchange->{
            calls.incrementAndGet();
            assertEquals("dbcl2=\"123:fixture-session\"",exchange.getRequestHeaders().getFirst("Cookie"));
            if(code.get()==302)exchange.getResponseHeaders().set("Location","https://accounts.douban.com/passport/login/");
            byte[] body="<title>没有访问权限</title><a href='/accounts/login'>登录</a>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code.get(),body.length);exchange.getResponseBody().write(body);exchange.close();
        });server.start();
        try{
            var probe=new DoubanCookieProbe(java.net.URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/mine/"));
            assertEquals(CookieStatus.INVALID,probe.check("wrong-cookie".getBytes(java.nio.charset.StandardCharsets.UTF_8)));assertEquals(0,calls.get());
            byte[] cookie="dbcl2=\"123:fixture-session\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(CookieStatus.INVALID,probe.check(cookie));assertEquals(1,calls.get());
            code.set(403);assertEquals(CookieStatus.UNKNOWN,probe.check(cookie));assertEquals(2,calls.get());
        }finally{server.stop(0);}
    }
    @Test void malformedOrTrackingOnlyCookiesAreInvalidWithoutNetwork() {
        for(String value:new String[]{"anything","bid=tracking-only","dbcl2=wrong","dbcl2=","dbcl2=12:one; dbcl2=12:two","dbcl2=12:one\r\nInjected: value"})
            assertEquals(CookieStatus.INVALID,new DoubanCookieProbe().check(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertTrue(DoubanCookieProbe.hasSessionCookie("bid=tracking; dbcl2=\"123456:fixture-session\"; ck=test"));
        assertTrue(DoubanCookieProbe.hasSessionCookie("dbcl2=123456:fixture-session"));
    }
    @Test void explicitLoginFormIsInvalidButAccessDenialOrNavLinkIsNot() {
        assertEquals(CookieStatus.INVALID,DoubanCookieProbe.classify(200,null,"<form><input name=form_email><input type=password></form>"));
        assertEquals(CookieStatus.INVALID,DoubanCookieProbe.classify(302,"https://accounts.douban.com/passport/login/?source=main"));
        assertEquals(CookieStatus.UNKNOWN,DoubanCookieProbe.classify(403,null,"<title>没有访问权限</title><a href='https://accounts.douban.com/passport/login'>登录</a>"));
        assertEquals(CookieStatus.UNKNOWN,DoubanCookieProbe.classify(200,null,"<a href='/accounts/login'>登录</a>"));
    }
    @Test void onlyOfficialProfileRedirectProvesLogin() {
        assertEquals(CookieStatus.VALID,DoubanCookieProbe.classify(302,"/people/123456/"));
        assertEquals(CookieStatus.VALID,DoubanCookieProbe.classify(302,"https://www.douban.com/people/example/"));
        for(String target:new String[]{"https://evil.test/people/123/","http://www.douban.com/people/123/",
                "https://www.douban.com:444/people/123/","https://evil.test@www.douban.com/people/123/","/people/","/mine/","%%%"})
            assertEquals(CookieStatus.UNKNOWN,DoubanCookieProbe.classify(302,target));
    }
    @Test void loginRedirectOrAuthenticationFailureIsInvalid() {
        assertEquals(CookieStatus.INVALID,DoubanCookieProbe.classify(302,"https://accounts.douban.com/passport/login"));
        assertEquals(CookieStatus.INVALID,DoubanCookieProbe.classify(302,"/accounts/login"));
        assertEquals(CookieStatus.INVALID,DoubanCookieProbe.classify(401,null));
    }
    @Test void limitsChallengesAndSearchSuccessDoNotProveCookieValidity() {
        for(int code:new int[]{200,403,429,500}) assertEquals(CookieStatus.UNKNOWN,DoubanCookieProbe.classify(code,null));
        assertEquals(CookieStatus.UNKNOWN,DoubanCookieProbe.classify(302,"/captcha/"));
    }
}
