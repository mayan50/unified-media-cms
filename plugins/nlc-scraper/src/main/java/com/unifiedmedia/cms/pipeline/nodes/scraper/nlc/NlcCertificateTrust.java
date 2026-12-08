package com.unifiedmedia.cms.pipeline.nodes.scraper.nlc;

import javax.net.ssl.*;
import java.security.*;
import java.security.cert.*;
import java.io.IOException;
import java.util.*;

/** User-approved extra CA for the fixed NLC endpoint; never changes JVM-wide TLS defaults. */
final class NlcCertificateTrust {
    static final SSLSocketFactory SOCKETS=create();
    private static SSLSocketFactory create(){
        try(var stream=NlcCertificateTrust.class.getResourceAsStream("/cfca-ev-root.pem")){
            if(stream==null)throw new IllegalStateException("国图证书资源缺失");
            var root=(X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(stream);
            String fingerprint=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(root.getEncoded()));
            if(!fingerprint.equals("5cc3d78e4e1d5e45547a04e6873e64f90cf9536d1ccc2ef800f355c4c5fd70fd"))throw new IllegalStateException("国图根证书指纹不匹配");
            root.checkValidity();root.verify(root.getPublicKey());
            var defaults=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());defaults.init((KeyStore)null);
            var store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null,null);int index=0;
            for(var manager:defaults.getTrustManagers())if(manager instanceof X509TrustManager x509)for(var certificate:x509.getAcceptedIssuers())store.setCertificateEntry("default-"+index++,certificate);
            store.setCertificateEntry("cfca-ev-root",root);var managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(store);
            var context=SSLContext.getInstance("TLS");context.init(null,managers.getTrustManagers(),null);return context.getSocketFactory();
        }catch(GeneralSecurityException|IOException failure){throw new IllegalStateException("国图证书配置无法加载",failure);}
    }
}
