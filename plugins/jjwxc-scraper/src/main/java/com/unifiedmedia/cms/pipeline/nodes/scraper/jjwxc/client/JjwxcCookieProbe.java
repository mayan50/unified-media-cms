package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus;
import java.nio.charset.StandardCharsets;
import org.jsoup.Jsoup;

/** Official PC login observation. Account details are discarded and never returned or logged. */
public final class JjwxcCookieProbe {
    public CookieStatus check(byte[] cookie) {
        if(cookie==null||cookie.length==0)return CookieStatus.NOT_CONFIGURED;
        String header=new String(cookie,StandardCharsets.UTF_8);
        try {
            var response=Jsoup.connect("https://www.jjwxc.net/app.jjwxc/Pc/Login/checklogin")
                    .userAgent("Mozilla/5.0").header("Cookie",header).followRedirects(false)
                    .ignoreHttpErrors(true).ignoreContentType(true).maxBodySize(65536).timeout(10000).execute();
            return classify(response.statusCode(),response.body());
        }catch(Exception unavailable){return CookieStatus.UNKNOWN;}
        finally{header=null;}
    }
    static CookieStatus classify(int httpStatus,String body) {
        if(httpStatus==401)return CookieStatus.INVALID;
        if(httpStatus!=200||body==null||body.length()>65536)return CookieStatus.UNKNOWN;
        try {
            var value=new ObjectMapper().readTree(body);
            if(!value.isObject())return CookieStatus.UNKNOWN;
            String code=value.path("code").asText();
            if(code.equals("1004"))return CookieStatus.INVALID;
            var data=value.path("data");
            if(code.equals("200")&&data.isObject()&&data.path("readerid").asText().matches("[1-9][0-9]*"))
                return CookieStatus.VALID;
        }catch(Exception malformed){/* A challenge or unrecognized payload is not an invalid Cookie. */}
        return CookieStatus.UNKNOWN;
    }
}
