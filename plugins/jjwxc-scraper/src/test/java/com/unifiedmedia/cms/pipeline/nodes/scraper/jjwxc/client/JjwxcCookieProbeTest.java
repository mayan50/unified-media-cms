package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class JjwxcCookieProbeTest {
    @Test void officialLoginSuccessRequiresAccountEvidence() {
        assertEquals(CookieStatus.VALID,JjwxcCookieProbe.classify(200,"{\"code\":\"200\",\"data\":{\"readerid\":123}}"));
        for(String body:new String[]{"{}","[]","{\"code\":200}","{\"code\":200,\"data\":{}}","{\"code\":200,\"data\":{\"readerid\":0}}"})
            assertEquals(CookieStatus.UNKNOWN,JjwxcCookieProbe.classify(200,body));
    }
    @Test void explicitLoginRejectionIsInvalid() {
        assertEquals(CookieStatus.INVALID,JjwxcCookieProbe.classify(200,"{\"code\":\"1004\"}"));
        assertEquals(CookieStatus.INVALID,JjwxcCookieProbe.classify(401,null));
    }
    @Test void networkLimitsAndUnknownPayloadsNeverDeclareInvalidity() {
        for(int status:new int[]{302,403,429,500}) assertEquals(CookieStatus.UNKNOWN,JjwxcCookieProbe.classify(status,"{\"code\":1004}"));
        assertEquals(CookieStatus.UNKNOWN,JjwxcCookieProbe.classify(200,"<html>captcha</html>"));
        assertEquals(CookieStatus.UNKNOWN,JjwxcCookieProbe.classify(200,"{\"code\":500}"));
        assertEquals(CookieStatus.UNKNOWN,JjwxcCookieProbe.classify(200,"x".repeat(65537)));
    }
}
