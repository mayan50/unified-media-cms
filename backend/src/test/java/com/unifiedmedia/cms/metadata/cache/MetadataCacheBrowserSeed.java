package com.unifiedmedia.cms.metadata.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.*;
import io.lettuce.core.*;
import java.util.*;

/** 浏览器验收只写随机测试命名空间，通过生产缓存接口生成合成来源结果。 */
public final class MetadataCacheBrowserSeed {
    public static void main(String[] args) {
        if (args.length != 2 || !args[0].matches("umcms:browser:[a-zA-Z0-9_-]+"))
            throw new IllegalArgumentException("需要隔离测试命名空间");
        var redis = new MetadataRedisConnection("127.0.0.1",6379,0,500);
        try {
            if ("clear".equals(args[1])) {
                ScanCursor cursor=ScanCursor.INITIAL;
                do {
                    var current=cursor;
                    var scan=redis.execute(c->c.scan(current,ScanArgs.Builder.matches(args[0]+":*").limit(100)));
                    cursor=scan;
                    for(String key:scan.getKeys()) redis.execute(c->c.del(key));
                }while(!cursor.isFinished());
            } else if ("seed".equals(args[1])) {
                var cache=new RedisMetadataLookupCache(redis,args[0],true,86400);
                var mapper=new ObjectMapper();
                var codec=MetadataJsonCodecs.nonEmptyList(mapper::writeValueAsString,
                        json->mapper.readValue(json,new TypeReference<List<String>>(){}));
                String[] names={"青山","远行","夜航","春雨","孤岛"};
                for(int i=0;i<names.length;i++) {
                    String name=names[i];
                    cache.getOrLoad(new MetadataLookupCache.Lookup(i<3?"jjwxc":"douban",i==2?"detail":"search",
                            "browser-1",Map.of("title",name),name),codec,()->List.of("合成公共资料"));
                }
                if(cache.records().size()!=5) throw new IllegalStateException("Redis 测试缓存未生成");
            } else throw new IllegalArgumentException("测试动作不合法");
        } finally {redis.close();}
    }
}
