package com.unifiedmedia.cms.plugins.storage115;

import java.math.BigInteger;
import java.util.*;
import java.io.ByteArrayOutputStream;
import javax.crypto.Cipher;
import java.security.*;
import java.security.spec.RSAPublicKeySpec;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.INVALID_RESPONSE;

/** 115 ticket envelope. Protocol reference: SheltonZhu/115driver (MIT), see bundled notices. */
final class Cloud115Cipher {
    private static final BigInteger MODULUS=new BigInteger("8686980c0f5a24c4b9d43020cd2c22703ff3f450756529058b1cf88f09b8602136477198a6e2683149659bd122c33592fdb5ad47944ad1ea4d36c6b172aad6338c3bb6ac6227502d010993ac967d1aef00f0c8e038de2e4d3bc2ec368af2e9f10a6f1eda4f7262f136420c07c331b871bf139f74f3010e3c4fe57df3afb71683",16);
    private static final BigInteger EXPONENT=BigInteger.valueOf(65537);
    private static final byte[] SEED=HexFormat.of().parseHex("f0e569aebfdcbf8a1a45e8be7da673b8de8fe7c445da86c49b648b146ab4f1aa3801359e26692c86006b4fa5363462a62a966818f24afdbd6b978f4d8f8913b76c8e93ed0e0d483ed72f88d8fefe7e8650954fd1eb832634db667b9c7e9d7a8132eab633de3aa95934663baaba816048b9d5819cf86c8477ff5478265fbee81e369f34805c452c9b76d51b8fccc3b8f5");
    private static final byte[] CLIENT=HexFormat.of().parseHex("7806ad4c33865d184c013f46");
    record Envelope(String data,byte[] key){@Override public String toString(){return "115Envelope{***}";}}
    static Envelope encode(byte[] source){
        byte[] key=new byte[16];new SecureRandom().nextBytes(key);byte[] payload=source.clone();xor(payload,derive(key,4));reverse(payload);xor(payload,CLIENT);
        byte[] data=new byte[16+payload.length];System.arraycopy(key,0,data,0,16);System.arraycopy(payload,0,data,16,payload.length);
        try{
            var cipher=Cipher.getInstance("RSA/ECB/PKCS1Padding");cipher.init(Cipher.ENCRYPT_MODE,KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(MODULUS,EXPONENT)));
            var result=new ByteArrayOutputStream();for(int i=0;i<data.length;i+=117)result.writeBytes(cipher.doFinal(data,i,Math.min(117,data.length-i)));
            return new Envelope(Base64.getEncoder().encodeToString(result.toByteArray()),key);
        }catch(GeneralSecurityException failure){Arrays.fill(key,(byte)0);throw new StorageProviderException(INVALID_RESPONSE);}
    }
    static byte[] decode(String source,byte[] key){
        try{
            byte[] encrypted=Base64.getDecoder().decode(source);if(encrypted.length==0||encrypted.length%128!=0||encrypted.length>8*1024*1024)throw new IllegalArgumentException();
            var clear=new ByteArrayOutputStream();
            for(int i=0;i<encrypted.length;i+=128){
                byte[] block=new BigInteger(1,Arrays.copyOfRange(encrypted,i,i+128)).modPow(EXPONENT,MODULUS).toByteArray();
                int at=block.length>0&&block[0]==0?1:0;if(at>=block.length||(block[at]!=1&&block[at]!=2))throw new IllegalArgumentException();
                int zero=at+1;while(zero<block.length&&block[zero]!=0)zero++;if(zero-at<9||zero>=block.length)throw new IllegalArgumentException();clear.write(block,zero+1,block.length-zero-1);
            }
            byte[] data=clear.toByteArray();if(data.length<16)throw new IllegalArgumentException();
            byte[] payload=Arrays.copyOfRange(data,16,data.length);xor(payload,derive(Arrays.copyOf(data,16),12));reverse(payload);xor(payload,derive(key,4));return payload;
        }catch(IllegalArgumentException invalid){throw new StorageProviderException(INVALID_RESPONSE);}
    }
    private static byte[] derive(byte[] key,int size){byte[] result=new byte[size];for(int i=0;i<size;i++)result[i]=(byte)((key[i]+SEED[size*i]&255)^SEED[size*(size-i-1)]);return result;}
    private static void xor(byte[] data,byte[] key){int prefix=data.length%4;for(int i=0;i<data.length;i++)data[i]^=key[(i<prefix?i:i-prefix)%key.length];}
    private static void reverse(byte[] bytes){for(int i=0,j=bytes.length-1;i<j;i++,j--){byte b=bytes[i];bytes[i]=bytes[j];bytes[j]=b;}}
}
