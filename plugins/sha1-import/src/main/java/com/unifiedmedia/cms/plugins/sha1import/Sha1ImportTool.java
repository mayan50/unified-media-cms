package com.unifiedmedia.cms.plugins.sha1import;

import com.unifiedmedia.cms.tools.spi.ToolPlugin;
import com.unifiedmedia.cms.storage.spi.HashImport;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class Sha1ImportTool implements ToolPlugin {
    public Definition definition(){return new Definition("sha1-import","115秒传导入",
            "复用已登录的115连接，保留链接目录；同内容跳过，同名不同内容不覆盖。未命中或需要原文件校验时明确反馈。",
            "HASH_IMPORT","秒传链接（每行一条，也可选择UTF-8 TXT文件）","115://文件名.txt|大小|完整SHA1|前128KB的SHA1|目录|子目录");}
    public List<Item> parse(String text){
        if(text==null||text.length()>16*1024*1024||text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16*1024*1024)throw new IllegalArgumentException("请输入不超过16MiB的链接文本");
        var lines=text.replace("\uFEFF","").split("\\R",-1);var items=new ArrayList<Item>();
        for(int n=0;n<lines.length;n++){
            String line=lines[n].strip();if(line.isBlank())continue;
            if(items.size()>=50000)throw new IllegalArgumentException("每批最多50000条链接，请拆分后导入");
            if(line.length()>16384){items.add(new Item(n+1,"第"+(n+1)+"行","",Map.of(),"单条链接过长"));continue;}
            String[] f=line.startsWith("115://")?line.substring(6).split("\\|",-1):new String[0];
            try{
                if(f.length<4)throw new IllegalArgumentException("请使用115://开头的秒传链接");
                var request=new HashImport.Request(f[0],Long.parseLong(f[1]),f[2],f[3],Arrays.asList(f).subList(4,f.length));
                items.add(new Item(n+1,request.name(),String.join("/",request.directories()),
                        Map.of("size",f[1],"sha1",request.sha1(),"prefixSha1",request.prefixSha1()),request.size()==0?"零字节文件，已跳过":null));
            }catch(IllegalArgumentException invalid){items.add(new Item(n+1,f.length==0?"第"+(n+1)+"行":f[0],"",Map.of(),"秒传链接的文件名、目录、大小或SHA1格式无效"));}
        }
        if(items.isEmpty())throw new IllegalArgumentException("请输入至少一条秒传链接");
        return List.copyOf(items);
    }
    public Result execute(Item item,Storage storage){
        if(item.problem()!=null)return new Result(item.values().isEmpty()?Status.INVALID:Status.SKIPPED,item.problem(),null);
        var f=item.values();var request=new HashImport.Request(item.name(),Long.parseLong(f.get("size")),f.get("sha1"),f.get("prefixSha1"),
                item.directory().isEmpty()?List.of():List.of(item.directory().split("/")));
        var result=storage.importByHash(request);
        String message=switch(result.status()){
            case IMPORTED->"秒传成功，已核对大小和SHA1";
            case EXISTS->"目录中已有同名同内容文件，已跳过";
            case NEEDS_SOURCE->"115要求额外区间校验，需要原文件或可读取的来源";
            case NOT_FOUND->"未命中秒传，仅凭此链接无法导入";
            case CONFLICT->"目录中存在同名不同内容文件，未覆盖";
        };
        return new Result(Status.valueOf(result.status().name()),message,result.path());
    }
}
