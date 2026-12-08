package com.unifiedmedia.cms.plugins.storage115;

import com.unifiedmedia.cms.storage.spi.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.time.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

final class Cloud115Login implements StorageLoginFlow {
    private final Cloud115Runtime runtime;
    private final Instant expires=Instant.now().plusSeconds(150);
    private Map<String,String> challenge;
    private byte[] image;
    private char[] cookie;
    private String account;
    private State state=State.WAITING;
    Cloud115Login(Cloud115Runtime runtime,String method,char[] input){
        this.runtime=runtime;
        if(method.equals("cookie")){authorize(Cloud115Client.cookie(input));return;}
        if(!method.equals("qr"))throw new IllegalArgumentException("登录方式不受支持");
        var token=runtime.requests.request("login",()->runtime.client.json("https://qrcodeapi.115.com/api/1.0/web/1.0/token/","GET",Map.of(),null)).path("data");
        String uid=Cloud115Client.text(token,"uid"),time=Cloud115Client.text(token,"time"),sign=Cloud115Client.text(token,"sign");
        if(!uid.matches("[a-zA-Z0-9_-]{8,128}")||time.isBlank()||sign.isBlank())throw new StorageProviderException(INVALID_RESPONSE);
        challenge=Map.of("uid",uid,"time",time,"sign",sign);
        var reply=runtime.requests.request("login",()->runtime.client.send("https://qrcodeapi.115.com/api/1.0/web/1.0/qrcode","GET",Map.of("uid",uid),null));
        image=reply.body();if(image.length<8||image.length>512*1024||image[0]!=(byte)137||image[1]!='P'||image[2]!='N'||image[3]!='G')throw new StorageProviderException(INVALID_RESPONSE);
    }
    private void authorize(String value){
        runtime.verify(value);account=Cloud115Client.account(value);cookie=value.toCharArray();state=State.AUTHORIZED;
    }
    public Snapshot poll(){
        if(state==State.AUTHORIZED||state==State.CANCELLED||state==State.EXPIRED)return new Snapshot(state,account,false);
        if(Instant.now().isAfter(expires)){close();state=State.EXPIRED;return new Snapshot(state,null,false);}
        int status;
        try{
            // Status waits for a scan event. Do not hold the shared login queue for a long poll.
            status=runtime.requests.longPoll("login",()->runtime.client.json("https://qrcodeapi.115.com/get/status/","GET",challenge,null)).path("data").path("status").asInt(Integer.MIN_VALUE);
        }catch(Cloud115Client.IdlePoll idle){
            if(Instant.now().isAfter(expires)){close();state=State.EXPIRED;}
            return new Snapshot(state,account,image!=null);
        }
        if(status==1)state=State.SCANNED;
        else if(status==2){
            // A separate mini-program session avoids deliberately taking the user's current phone session.
            var result=runtime.requests.request("login",()->runtime.client.json("https://qrcodeapi.115.com/app/1.0/alipaymini/1.0/login/qrcode/","POST",Map.of("account",challenge.get("uid")),null));
            var values=result.path("data").path("cookie");if(!values.isObject())throw new StorageProviderException(INVALID_RESPONSE);
            String value=java.util.stream.Stream.of("UID","CID","SEID","KID").filter(values::hasNonNull).map(k->k+"="+values.get(k).asText()).collect(java.util.stream.Collectors.joining("; "));
            char[] chars=value.toCharArray();try{authorize(Cloud115Client.cookie(chars));}finally{Arrays.fill(chars,'\0');}
            challenge=null;image=null;
        }else if(status==-1){close();state=State.EXPIRED;}
        else if(status==-2){close();state=State.CANCELLED;}
        else if(status!=0)throw new StorageProviderException(INVALID_RESPONSE);
        return new Snapshot(state,account,image!=null);
    }
    public byte[] qrImage(){if(image==null)throw new StorageProviderException(NOT_FOUND);return image.clone();}
    public Credentials credentials(){if(state!=State.AUTHORIZED||cookie==null)throw new StorageProviderException(AUTH_REQUIRED);return new Credentials(Map.of("accountId",account),Map.of("cookie",cookie));}
    public void close(){if(cookie!=null)Arrays.fill(cookie,'\0');cookie=null;image=null;challenge=null;state=State.CANCELLED;}
}
