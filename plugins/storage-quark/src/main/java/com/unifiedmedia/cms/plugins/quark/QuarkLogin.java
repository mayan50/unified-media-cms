package com.unifiedmedia.cms.plugins.quark;

import com.unifiedmedia.cms.storage.spi.*;
import com.google.zxing.*;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.time.*;
import java.util.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Direct web login; QR images are generated locally and never sent to an image service. */
final class QuarkLogin implements StorageLoginFlow {
    private final QuarkRuntime.Session session;private final Instant expires=Instant.now().plusSeconds(150);
    private String token,account;private byte[] qr;private State state=State.WAITING;
    QuarkLogin(QuarkRuntime runtime,String method,char[] input) {
        session=runtime.loginSession("");
        if(method.equals("cookie")){session.cookie=QuarkClient.cookie(input);authorize(Map.of());return;}
        if(!method.equals("qr"))throw new IllegalArgumentException("登录方式不受支持");
        var response=session.request("https://uop.quark.cn/cas/ajax/getTokenForQrcodeLogin","GET",Map.of("client_id","532","v","1.2","request_id",UUID.randomUUID().toString()),null,true);
        if(response.path("status").asInt()!=2000000)throw new StorageProviderException(UNAVAILABLE);
        token=QuarkClient.text(response.path("data").path("members"),"token");if(token.isBlank()||token.length()>512)throw new StorageProviderException(INVALID_RESPONSE);
        String url="https://su.quark.cn/4_eMHBJ?"+QuarkClient.form(Map.of("token",token,"client_id","532","ssb","weblogin","uc_param_str","","uc_biz_str","S:custom|OPT:SAREA@0|OPT:IMMERSIVE@1|OPT:BACK_BTN_STYLE@0"));
        try {
            var matrix=new QRCodeWriter().encode(url,BarcodeFormat.QR_CODE,320,320,Map.of(EncodeHintType.CHARACTER_SET,"UTF-8"));
            var image=new BufferedImage(matrix.getWidth(),matrix.getHeight(),BufferedImage.TYPE_INT_RGB);
            for(int x=0;x<matrix.getWidth();x++)for(int y=0;y<matrix.getHeight();y++)image.setRGB(x,y,matrix.get(x,y)?0x000000:0xffffff);
            var bytes=new ByteArrayOutputStream();ImageIO.write(image,"PNG",bytes);qr=bytes.toByteArray();
        }catch(WriterException|IOException failure){throw new StorageProviderException(UNAVAILABLE);}
    }
    private void authorize(Map<String,String> query) {
        account=session.verifyAccount(query);session.api("/config","GET",Map.of(),null);
        // The drive session cookie may be issued by /config after the passport ticket was exchanged.
        char[] checked=session.cookie.toCharArray();try{session.cookie=QuarkClient.cookie(checked);}finally{Arrays.fill(checked,'\0');}
        state=State.AUTHORIZED;token=null;qr=null;
    }
    public synchronized Snapshot poll() {
        if(state!=State.WAITING&&state!=State.SCANNED)return new Snapshot(state,account,false);
        if(Instant.now().isAfter(expires)){close();state=State.EXPIRED;return new Snapshot(state,null,false);}
        var response=session.request("https://uop.quark.cn/cas/ajax/getServiceTicketByQrcodeToken","GET",Map.of("client_id","532","v","1.2","token",token,"request_id",UUID.randomUUID().toString()),null,true);
        int code=response.path("status").asInt();String ticket=QuarkClient.text(response.path("data").path("members"),"service_ticket");
        if(code==2000000&&!ticket.isBlank()) {
            authorize(Map.of("st",ticket,"lw","scan"));
        }else if(code==50004002){close();state=State.EXPIRED;}
        else if(code==50004004){close();state=State.CANCELLED;}
        else if(code==2000000)state=State.SCANNED;
        else if(code!=50004001){System.getLogger(QuarkLogin.class.getName()).log(System.Logger.Level.WARNING,"Quark QR status rejected: status={0}",code);throw new StorageProviderException(AUTH_REQUIRED);}
        return new Snapshot(state,account,qr!=null);
    }
    public synchronized byte[] qrImage(){if(qr==null)throw new StorageProviderException(NOT_FOUND);return qr.clone();}
    public synchronized Credentials credentials(){if(state!=State.AUTHORIZED)throw new StorageProviderException(AUTH_REQUIRED);char[] value=session.cookie.toCharArray();try{return new Credentials(Map.of("accountId",account),Map.of("cookie",value));}finally{Arrays.fill(value,'\0');}}
    public synchronized void close(){session.cookie="";token=null;qr=null;state=State.CANCELLED;}
}
