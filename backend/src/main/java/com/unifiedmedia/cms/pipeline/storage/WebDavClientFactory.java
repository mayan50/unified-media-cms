package com.unifiedmedia.cms.pipeline.storage;

import com.github.sardine.Sardine;
import org.springframework.stereotype.Component;

/** WebDAV 客户端构造边界；凭据仅在最靠近 Sardine 构造处转成 String。 */
@Component
public class WebDavClientFactory {
    public Sardine create(String username, String password) {
        return create(username,password,false);
    }
    public Sardine create(String username,String password,boolean metadata) {
        if(metadata){
            var config=org.apache.http.client.config.RequestConfig.custom().setConnectTimeout(5000).setConnectionRequestTimeout(5000).setSocketTimeout(10000).build();
            return new ConditionalSardine(org.apache.http.impl.client.HttpClients.custom().setDefaultRequestConfig(config),username,password);
        }
        if (username != null && !username.isBlank()) {
            return new ConditionalSardine(username,password);
        }
        return new ConditionalSardine();
    }
    /** Sardine 5.12 drops the headers in delete(url,headers). Send the version precondition
     * with the existing transport and credentials instead of silently making an unsafe delete. */
    private static final class ConditionalSardine extends com.github.sardine.impl.SardineImpl {
        ConditionalSardine(org.apache.http.impl.client.HttpClientBuilder builder,String user,String password){super(builder,user,password);}
        ConditionalSardine(){super();}
        ConditionalSardine(String user,String password){super(user,password);}
        @Override public void delete(String url,java.util.Map<String,String> headers)throws java.io.IOException {
            var request=new org.apache.http.client.methods.HttpDelete(url);headers.forEach(request::setHeader);
            execute(request,new com.github.sardine.impl.handler.VoidResponseHandler());
        }
    }
}
