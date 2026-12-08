package com.unifiedmedia.cms.plugins.quark;

import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Multipart OSS transfer: account cookies stay on Quark; only scoped upload authorization goes to OSS. */
final class QuarkUpload {
    static final String MIME="application/octet-stream",OSS_UA="aliyun-sdk-js/6.6.1 Chrome 98.0.4758.80 on Windows 10 64-bit";
    // Quark's upload signature requires HTTP's two-digit day, including the 1st–9th.
    static final DateTimeFormatter HTTP_DATE=DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'",Locale.ENGLISH).withZone(ZoneOffset.UTC);
    record Fingerprint(long size,String sha1,String md5){}
    static Fingerprint fingerprint(Path path) {
        try(var input=Files.newInputStream(path)) {
            var sha=MessageDigest.getInstance("SHA-1");var md5=MessageDigest.getInstance("MD5");byte[] buffer=new byte[65536];long size=0;
            for(int n;(n=input.read(buffer))!=-1;){sha.update(buffer,0,n);md5.update(buffer,0,n);size+=n;}
            return new Fingerprint(size,HexFormat.of().formatHex(sha.digest()),HexFormat.of().formatHex(md5.digest()));
        }catch(IOException failure){throw new StorageProviderException(UNAVAILABLE);}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    static String upload(QuarkRuntime.Session session,QuarkClient client,Path path,String parent,String name,Fingerprint fingerprint) {
        long now=System.currentTimeMillis();
        var pre=session.api("/file/upload/pre","POST",Map.of(),Map.of("ccp_hash_update",true,"dir_name","","file_name",name,"format_type",MIME,"l_created_at",now,"l_updated_at",now,"pdir_fid",parent,"size",fingerprint.size(),"same_path_reuse",false));
        JsonNode data=pre.path("data");String task=QuarkClient.text(data,"task_id");if(task.isBlank())throw new StorageProviderException(INVALID_RESPONSE);
        var hash=session.api("/file/update/hash","POST",Map.of(),Map.of("md5",fingerprint.md5(),"sha1",fingerprint.sha1(),"task_id",task));
        String fid=QuarkClient.text(hash.path("data"),"fid");if(fid.isBlank())fid=QuarkClient.text(data,"fid");
        if(!fid.matches("[a-zA-Z0-9_-]{1,100}"))throw new StorageProviderException(INVALID_RESPONSE);
        if(hash.path("data").path("finish").asBoolean())return fid;
        String bucket=QuarkClient.text(data,"bucket"),key=QuarkClient.text(data,"obj_key"),uploadId=QuarkClient.text(data,"upload_id"),host=QuarkClient.text(data,"upload_url"),authInfo=QuarkClient.text(data,"auth_info");
        long partSize=QuarkClient.number(pre.path("metadata"),"part_size");if(partSize<1||partSize>64L*1024*1024)throw new StorageProviderException(INVALID_RESPONSE);
        if(!bucket.matches("[a-z0-9-]{1,80}")||key.isBlank()||key.contains("\n")||key.contains("\r")||uploadId.isBlank()||authInfo.isBlank())throw new StorageProviderException(INVALID_RESPONSE);
        URI origin;try{origin=URI.create(host);}catch(IllegalArgumentException invalid){throw new StorageProviderException(INVALID_RESPONSE);}
        if(origin.getHost()==null||!(origin.getHost().endsWith(".aliyuncs.com")||origin.getHost().equals("pds.quark.cn"))||origin.getUserInfo()!=null||origin.getPort()!=-1&&origin.getPort()!=443||origin.getRawQuery()!=null||origin.getFragment()!=null||!Set.of("http","https").contains(origin.getScheme())){
            System.getLogger(QuarkUpload.class.getName()).log(System.Logger.Level.WARNING,"Quark upload origin rejected: scheme={0}, host={1}, port={2}, query={3}, fragment={4}",origin.getScheme(),origin.getHost(),origin.getPort(),origin.getRawQuery()!=null,origin.getFragment()!=null);throw new StorageProviderException(INVALID_RESPONSE);
        }
        String base="https://"+bucket+"."+origin.getHost()+"/"+key;
        var tags=new ArrayList<String>();long remaining=fingerprint.size();
        try(var input=Files.newInputStream(path)) {
            int count=(int)Math.max(1,(fingerprint.size()+partSize-1)/partSize);if(count>10000)throw new StorageProviderException(INVALID_RESPONSE);
            for(int part=1;part<=count;part++) {
                if(Thread.currentThread().isInterrupted())throw new StorageProviderException(UNAVAILABLE);
                byte[] bytes=input.readNBytes((int)Math.min(partSize,remaining));if(bytes.length!=Math.min(partSize,remaining))throw new StorageProviderException(CONFLICT);
                remaining-=bytes.length;String date=HTTP_DATE.format(Instant.now());
                String meta="PUT\n\n"+MIME+"\n"+date+"\nx-oss-date:"+date+"\nx-oss-user-agent:"+OSS_UA+"\n/"+bucket+"/"+key+"?partNumber="+part+"&uploadId="+uploadId;
                String auth=QuarkClient.text(session.api("/file/upload/auth","POST",Map.of(),Map.of("auth_info",authInfo,"auth_meta",meta,"task_id",task)).path("data"),"auth_key");
                if(auth.isBlank())throw new StorageProviderException(INVALID_RESPONSE);
                var reply=QuarkClient.checked(client.transport.send("PUT",URI.create(base+"?"+QuarkClient.form(Map.of("partNumber",String.valueOf(part),"uploadId",uploadId))),Map.of("Authorization",auth,"Content-Type",MIME,"Referer",QuarkClient.REFERER,"x-oss-date",date,"x-oss-user-agent",OSS_UA),bytes));
                String tag=reply.headers().entrySet().stream().filter(e->e.getKey().equalsIgnoreCase("ETag")).flatMap(e->e.getValue().stream()).findFirst().orElse("").replace("\"","");
                if(!tag.matches("[0-9a-fA-F]{32}"))throw new StorageProviderException(INVALID_RESPONSE);tags.add(tag);
            }
            if(remaining!=0||input.read()!=-1)throw new StorageProviderException(CONFLICT);
        }catch(IOException failure){throw new StorageProviderException(UNAVAILABLE);}
        StringBuilder xml=new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?><CompleteMultipartUpload>");
        for(int i=0;i<tags.size();i++)xml.append("<Part><PartNumber>").append(i+1).append("</PartNumber><ETag>").append(tags.get(i)).append("</ETag></Part>");
        byte[] payload=xml.append("</CompleteMultipartUpload>").toString().getBytes(StandardCharsets.UTF_8);
        String contentMd5;try{contentMd5=Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(payload));}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        String callback;try{callback=Base64.getEncoder().encodeToString(QuarkClient.JSON.writeValueAsBytes(data.path("callback")));}catch(IOException invalid){throw new StorageProviderException(INVALID_RESPONSE);}
        String date=HTTP_DATE.format(Instant.now());
        String meta="POST\n"+contentMd5+"\napplication/xml\n"+date+"\nx-oss-callback:"+callback+"\nx-oss-date:"+date+"\nx-oss-user-agent:"+OSS_UA+"\n/"+bucket+"/"+key+"?uploadId="+uploadId;
        String auth=QuarkClient.text(session.api("/file/upload/auth","POST",Map.of(),Map.of("auth_info",authInfo,"auth_meta",meta,"task_id",task)).path("data"),"auth_key");
        if(auth.isBlank())throw new StorageProviderException(INVALID_RESPONSE);
        QuarkClient.checked(client.transport.send("POST",URI.create(base+"?"+QuarkClient.form(Map.of("uploadId",uploadId))),Map.of("Authorization",auth,"Content-MD5",contentMd5,"Content-Type","application/xml","Referer",QuarkClient.REFERER,"x-oss-callback",callback,"x-oss-date",date,"x-oss-user-agent",OSS_UA),payload));
        session.api("/file/upload/finish","POST",Map.of(),Map.of("obj_key",key,"task_id",task));
        return fid;
    }
}
