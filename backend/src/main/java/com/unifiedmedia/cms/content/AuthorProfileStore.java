package com.unifiedmedia.cms.content;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.AuthorProfiles;
import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import javax.imageio.ImageIO;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

/** Source facts and bounded local avatars. Work adoption snapshots are never rewritten by refresh. */
@Service @RequiredArgsConstructor
public class AuthorProfileStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final RemoteArtifactDownloader downloader;
    public record Image(byte[] bytes,String hash,String type) {}
    public Optional<Map<String,String>> find(String source,String id) {
        var rows=jdbc.query("SELECT profile::text FROM author_source_profiles WHERE source=? AND source_id=?",(r,n)->parse(r.getString(1)),source,id);
        return rows.stream().filter(p->!p.isEmpty()).findFirst();
    }
    private Map<String,String> parse(String value){try{return AuthorProfiles.read(List.of(json.readValue(value,Map.class))).stream().findFirst().orElse(Map.of());}catch(Exception invalid){return Map.of();}}
    public void save(Map<String,String> profile,boolean refreshAvatar,Runnable cancellation) {save(profile,refreshAvatar,true,cancellation);}
    public void save(Map<String,String> profile,boolean refreshAvatar,boolean allowAvatarFetch,Runnable cancellation) {saveChecked(profile,refreshAvatar,allowAvatarFetch,cancellation);}
    public boolean refresh(Map<String,String> profile,Runnable cancellation){return saveChecked(profile,true,true,cancellation);}
    private boolean saveChecked(Map<String,String> profile,boolean refreshAvatar,boolean allowAvatarFetch,Runnable cancellation) {
        var source=profile.get("source");var id=profile.get("sourceId");
        if(source==null||id==null||(!profile.containsKey("profileVersion")&&!profile.containsKey("biography")))return false;
        Image avatar=null;boolean attempted=false;
        if(allowAvatarFetch&&profile.get("avatarUrl")!=null&&(refreshAvatar||needsAvatar(source,id,profile.get("avatarUrl")))) {
            attempted=true;cancellation.run();avatar=download(profile.get("avatarUrl"));cancellation.run();
        }
        try{
            String payload=json.writeValueAsString(profile);
            jdbc.update("""
                INSERT INTO author_source_profiles(source,source_id,name_key,profile,checked_at,avatar_id,avatar_bytes,avatar_hash,avatar_type,avatar_checked_at,avatar_checked_url)
                VALUES (?,?,?,?::jsonb,CURRENT_TIMESTAMP,?,?,?,?,?,?)
                ON CONFLICT(source,source_id) DO UPDATE SET name_key=excluded.name_key,profile=excluded.profile,checked_at=excluded.checked_at,
                avatar_id=CASE WHEN NOT jsonb_exists(excluded.profile,'avatarUrl') THEN NULL WHEN excluded.avatar_id IS NOT NULL THEN excluded.avatar_id ELSE author_source_profiles.avatar_id END,
                avatar_bytes=CASE WHEN NOT jsonb_exists(excluded.profile,'avatarUrl') THEN NULL ELSE coalesce(excluded.avatar_bytes,author_source_profiles.avatar_bytes) END,
                avatar_hash=CASE WHEN NOT jsonb_exists(excluded.profile,'avatarUrl') THEN NULL ELSE coalesce(excluded.avatar_hash,author_source_profiles.avatar_hash) END,avatar_type=CASE WHEN NOT jsonb_exists(excluded.profile,'avatarUrl') THEN NULL ELSE coalesce(excluded.avatar_type,author_source_profiles.avatar_type) END,
                avatar_checked_at=coalesce(excluded.avatar_checked_at,author_source_profiles.avatar_checked_at),avatar_checked_url=coalesce(excluded.avatar_checked_url,author_source_profiles.avatar_checked_url)
                """,source,id,AuthorProfiles.nameKey(profile.get("name")),payload,avatar==null?null:UUID.randomUUID(),avatar==null?null:avatar.bytes(),avatar==null?null:avatar.hash(),avatar==null?null:avatar.type(),attempted?java.time.LocalDateTime.now():null,attempted?profile.get("avatarUrl"):null);
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("作者资料无法保存");}
        return attempted&&avatar==null;
    }
    private boolean needsAvatar(String source,String id,String url){return !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM author_source_profiles WHERE source=? AND source_id=? AND (avatar_checked_url=? AND avatar_checked_at>now()-interval '1 day'))",Boolean.class,source,id,url));}

    public Map<String,String> display(Map<String,String> reference) {
        var source=reference.get("source");var id=reference.get("sourceId");if(source==null||id==null)return reference;
        var rows=jdbc.query("SELECT profile::text,avatar_id,avatar_hash FROM author_source_profiles WHERE source=? AND source_id=? AND name_key=?",(r,n)->{
            var value=new LinkedHashMap<>(parse(r.getString(1)));
            if(r.getObject(2)!=null)value.put("avatarUrl","/api/authors/avatars/"+r.getObject(2)+"?v="+r.getString(3));
            return Map.copyOf(value);
        },source,id,AuthorProfiles.nameKey(reference.get("name")));
        return rows.isEmpty()?reference:rows.get(0);
    }
    public Optional<Image> image(UUID id){return jdbc.query("SELECT avatar_bytes,avatar_hash,avatar_type FROM author_source_profiles WHERE avatar_id=?",(r,n)->new Image(r.getBytes(1),r.getString(2),r.getString(3)),id).stream().filter(image->{try{return image.hash().equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image.bytes())));}catch(Exception corrupt){return false;}}).findFirst();}
    private Image download(String url) {
        Path temporary=null;
        try {
            var result=downloader.download(url,524288,10);temporary=result.tempFile();
            try(var input=ImageIO.createImageInputStream(temporary.toFile())) {
                var readers=ImageIO.getImageReaders(input);if(!readers.hasNext())return null;
                var reader=readers.next();try {
                    reader.setInput(input,true,true);int w=reader.getWidth(0),h=reader.getHeight(0);
                    if(w<1||h<1||(long)w*h>4_000_000)return null;
                    var original=reader.read(0);double scale=Math.min(1d,320d/Math.max(w,h));
                    var image=new BufferedImage(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),BufferedImage.TYPE_INT_ARGB);
                    var graphics=image.createGraphics();try{graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);graphics.drawImage(original,0,0,image.getWidth(),image.getHeight(),null);}finally{graphics.dispose();}
                    var output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);byte[] bytes=output.toByteArray();
                    if(bytes.length>524288)return null;
                    return new Image(bytes,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),"image/png");
                }finally{reader.dispose();}
            }
        }catch(Exception unavailable){return null;}finally{if(temporary!=null)downloader.deleteTempFile(temporary);}
    }
}
