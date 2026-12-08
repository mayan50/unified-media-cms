package com.unifiedmedia.cms.plugins.storage115;

import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.zip.CRC32;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.INVALID_RESPONSE;

/** Upload protocol: AES-CBC envelope, CRC token and bounded LZ4 block response.
 * Protocol reference: SheltonZhu/115driver (MIT); the fixed key pair is protocol material, not an account credential.
 */
final class Cloud115HashCipher {
    static final String VERSION="36.2.28";
    static final String UA="Mozilla/5.0 115disk/"+VERSION+" 115Browser/"+VERSION+" 115wangpan_android/"+VERSION;
    private static final byte[] KEY=HexFormat.of().parseHex("fb1a19d652f5aaf7bc651d0f69bf422f"),IV=HexFormat.of().parseHex("69bf422f49960550a0ad44ec3446cb4c");
    private static final byte[] PUBLIC=HexFormat.of().parseHex("1d030e80a178dceececda377de128d8ed9ddcf55ae61ed46ea121a1cfc81");
    record Envelope(String token,byte[] body){@Override public String toString(){return "115UploadEnvelope{***}";}}
    static String hash(String algorithm,String input){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(input.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    static Envelope encode(Map<String,String> fields,long timestamp){
        var p=new TreeMap<>(fields);String uid=p.get("userid"),sha=p.get("fileid"),target=p.get("target"),key=p.get("userkey");
        p.put("t",Long.toString(timestamp));p.put("appversion",VERSION);p.put("topupload","true");
        p.put("sig",hash("SHA-1",key+hash("SHA-1",uid+sha+target+"0")+"000000").toUpperCase(Locale.ROOT));
        p.put("token",hash("MD5","Qclm8MGWUv59TnrR0XPg"+sha+p.get("filesize")+uid+timestamp+hash("MD5",uid)+VERSION));
        var token=ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
        token.put(PUBLIC,0,15).put(new byte[]{0,0x73,0,0,0}).putInt((int)timestamp).put(PUBLIC,15,15).put(new byte[]{0,1,0,0,0});
        var crc=new CRC32();crc.update("^j>WD3Kr?J2gLFjD4W2y@".getBytes(StandardCharsets.US_ASCII));crc.update(token.array(),0,44);token.putInt((int)crc.getValue());
        byte[] plain=Cloud115Client.form(p).getBytes(StandardCharsets.US_ASCII);
        try{
            var cipher=Cipher.getInstance("AES/CBC/PKCS5Padding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(KEY,"AES"),new IvParameterSpec(IV));
            return new Envelope(Base64.getEncoder().encodeToString(token.array()),cipher.doFinal(plain));
        }catch(GeneralSecurityException failure){throw new StorageProviderException(INVALID_RESPONSE);}
        finally{Arrays.fill(plain,(byte)0);}
    }
    static byte[] decode(byte[] encrypted){
        try{
            if(encrypted.length<16||encrypted.length>1024*1024)throw new IllegalArgumentException();
            var cipher=Cipher.getInstance("AES/CBC/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(KEY,"AES"),new IvParameterSpec(IV));
            byte[] blocks=cipher.doFinal(Arrays.copyOf(encrypted,encrypted.length/16*16));var out=new java.io.ByteArrayOutputStream();
            int padding=blocks[blocks.length-1]&255;
            if(padding>=1&&padding<=16){boolean padded=true;for(int i=blocks.length-padding;i<blocks.length;i++)if((blocks[i]&255)!=padding)padded=false;if(padded)blocks=Arrays.copyOf(blocks,blocks.length-padding);}
            for(int at=0;at+2<blocks.length;){
                int length=(blocks[at]&255)|((blocks[at+1]&255)<<8);if(length==0)break;
                int end=at+2+length;if(end>blocks.length)throw new IllegalArgumentException();
                byte[] decoded=new byte[8192];int used=0,pos=at+2;
                while(pos<end){
                    int token=blocks[pos++]&255,literals=token>>>4;
                    if(literals==15){int b;do{if(pos>=end)throw new IllegalArgumentException();b=blocks[pos++]&255;literals+=b;}while(b==255);}
                    if(pos+literals>end||used+literals>decoded.length)throw new IllegalArgumentException();
                    System.arraycopy(blocks,pos,decoded,used,literals);pos+=literals;used+=literals;if(pos==end)break;
                    if(pos+2>end)throw new IllegalArgumentException();int offset=(blocks[pos]&255)|((blocks[pos+1]&255)<<8);pos+=2;
                    if(offset==0||offset>used)throw new IllegalArgumentException();int count=(token&15)+4;
                    if((token&15)==15){int b;do{if(pos>=end)throw new IllegalArgumentException();b=blocks[pos++]&255;count+=b;}while(b==255);}
                    if(used+count>decoded.length)throw new IllegalArgumentException();
                    for(int i=0;i<count;i++){decoded[used]=decoded[used-offset];used++;}
                }
                if(out.size()+used>1024*1024)throw new IllegalArgumentException();out.write(decoded,0,used);at=end;
            }
            return out.toByteArray();
        }catch(GeneralSecurityException|IllegalArgumentException invalid){
            System.getLogger(Cloud115HashCipher.class.getName()).log(System.Logger.Level.WARNING,"115 upload response decoding failed: bytes={0}, cause={1}",encrypted.length,invalid.getClass().getSimpleName());
            throw new StorageProviderException(INVALID_RESPONSE);
        }
    }
}
