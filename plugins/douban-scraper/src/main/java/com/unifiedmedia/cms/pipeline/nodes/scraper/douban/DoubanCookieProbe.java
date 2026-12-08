package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider.CookieStatus;
import com.unifiedmedia.cms.pipeline.spi.MetadataSourceException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.jsoup.Jsoup;

/** Fixed read-only account route; redirects are classified but never followed with credentials. */
final class DoubanCookieProbe {
    private final URI endpoint;
    DoubanCookieProbe(){this(URI.create("https://www.douban.com/mine/"));}
    DoubanCookieProbe(URI endpoint){this.endpoint=endpoint;}
    CookieStatus check(byte[] cookie) {
        String header=new String(cookie,StandardCharsets.UTF_8);
        try {
            if(!hasSessionCookie(header))return CookieStatus.INVALID;
            var response=Jsoup.connect(endpoint.toString())
                    .userAgent("Mozilla/5.0").header("Cookie",header).followRedirects(false)
                    .ignoreHttpErrors(true).ignoreContentType(true).maxBodySize(65536).timeout(10000).execute();
            String location=response.header("Location");
            DoubanRequestGate.checkResponse(response,location==null?endpoint.toString():endpoint.resolve(location).toString());
            return classify(response.statusCode(),location,response.body());
        }catch(MetadataSourceException failure) {
            if(failure.getReason()==MetadataSourceException.Reason.COOLDOWN)throw failure;
            return failure.getReason()==MetadataSourceException.Reason.AUTHENTICATION?CookieStatus.INVALID:CookieStatus.UNKNOWN;
        }catch(Exception unavailable){return CookieStatus.UNKNOWN;}
        finally{header=null;}
    }
    // Douban's authenticated session is dbcl2. Tracking cookies alone are not login.
    // This only rejects a missing/malformed session; shape is NEVER proof of validity.
    static boolean hasSessionCookie(String header) {
        if(header==null||header.indexOf('\r')>=0||header.indexOf('\n')>=0)return false;
        int count=0;
        for(String entry:header.split(";")){
            int at=entry.indexOf('=');
            if(at<0||!entry.substring(0,at).trim().equals("dbcl2"))continue;
            count++;String value=entry.substring(at+1).trim();
            if(value.startsWith("\"")&&value.endsWith("\"")&&value.length()>1)value=value.substring(1,value.length()-1);
            if(!value.matches("[0-9]+:[^\\s;\"]+"))return false;
        }
        return count==1;
    }
    static CookieStatus classify(int status,String location) {
        return classify(status,location,"");
    }
    static CookieStatus classify(int status,String location,String body) {
        if(status==401) return CookieStatus.INVALID;
        if(status==200&&body!=null){
            var doc=Jsoup.parse(body);
            // A navigation login link exists on error pages too; only an actual
            // login form with credential inputs is an explicit login rejection.
            if(doc.select("form").stream().anyMatch(form->!form.select("input[type=password]").isEmpty()
                    &&!form.select("input[name=form_email],input[name=username],input[name=phone]").isEmpty()))
                return CookieStatus.INVALID;
        }
        if((status!=301&&status!=302&&status!=303&&status!=307&&status!=308)||location==null)
            return CookieStatus.UNKNOWN;
        try {
            var uri=URI.create("https://www.douban.com/mine/").resolve(location);
            if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getUserInfo()!=null||
                    (uri.getPort()!=-1&&uri.getPort()!=443)) return CookieStatus.UNKNOWN;
            if("www.douban.com".equalsIgnoreCase(uri.getHost())&&uri.getPath().matches("/people/[A-Za-z0-9_-]+/?"))
                return CookieStatus.VALID;
            if(("www.douban.com".equalsIgnoreCase(uri.getHost())&&uri.getPath().matches("/accounts/login/?"))||
                    ("accounts.douban.com".equalsIgnoreCase(uri.getHost())&&uri.getPath().matches("/passport/login/?")))
                return CookieStatus.INVALID;
        }catch(IllegalArgumentException malformed){/* Unrecognized responses cannot establish authentication. */}
        return CookieStatus.UNKNOWN;
    }
}
