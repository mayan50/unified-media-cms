package com.unifiedmedia.cms.pipeline.nodes.scraper.nlc;
import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.booksources.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import java.util.*;

final class NlcClient extends PublicationClient {
    static String fetchNlc(String url,String body)throws java.io.IOException{
        var uri=java.net.URI.create(url);
        if(!"https".equals(uri.getScheme())||!"meta.nlc.cn".equals(uri.getHost())||uri.getUserInfo()!=null||uri.getFragment()!=null||(uri.getPort()!=-1&&uri.getPort()!=443))throw new IllegalArgumentException("国图证书仅用于固定国图HTTPS域名");
        var request=org.jsoup.Jsoup.connect(url).sslSocketFactory(NlcCertificateTrust.SOCKETS).userAgent("Mozilla/5.0 (compatible; UnifiedMediaCMS-MetadataCheck/1.0)").timeout(15000).maxBodySize(1500000).followRedirects(false).ignoreContentType(true).ignoreHttpErrors(true);
        if(body!=null)request.requestBody(body).header("Content-Type","application/json").method(org.jsoup.Connection.Method.POST);
        var response=request.execute();if(response.statusCode()!=200)throw MetadataSourceException.httpStatus(response.statusCode());return response.body();
    }
    private static final String BASE="https://meta.nlc.cn";
    NlcClient(MetadataLookupCache cache,Runnable cancel,Fetcher fetcher){super("nlc",cache,cancel,fetcher);}
    protected Page searchPage(String title,String author,String isbn){
        String condition=isbn!=null?"ISB="+isbn:!title.isBlank()?"TIT="+title:"AUT="+author;
        var body=PublicNovelClient.JSON.createObjectNode().put("query",condition).put("size",10).put("page_num",1).put("exactMatch",false);
        body.putArray("sort").addObject().put("_score","DESC");body.putArray("facetVal");
        var root=json(BASE+"/v2/doSearch?hight=false",body.toString());
        if(root.path("status").asInt(-1)==1&&root.path("total").asInt(0)==0)return new Page(List.of(),false);
        if(!root.path("result").isArray()||!root.path("total").canConvertToInt())throw PublicNovelClient.invalid();
        var books=new ArrayList<Book>();
        for(var hit:root.path("result")){
            var data=hit.path("_source");String type=data.path("WDT").asText();if(type.contains("期刊")||type.contains("报纸"))continue;
            String id=hit.path("_id").asText();var isbns=strings(data.path("ISB"));String found=isbns.stream().map(BookIsbn::canonical).filter(Objects::nonNull).findFirst().orElse(null);
            var writers=strings(data.path("AUT")).stream().filter(name->name.endsWith("著")||name.endsWith("主编")||name.endsWith("编著")).map(NlcClient::cleanName).distinct().toList();
            books.add(new Book(id,first(data,"TIT"),BASE+"/v2/detail/"+id,writers,List.of(),null,null,new Edition(found,first(data,"PUB"),date(first(data,"YEA")),null,null,null,Map.of()),List.of(),strings(data.path("SUB"))));
        }
        return new Page(books,root.path("total").asInt()>root.path("result").size());
    }
    protected Book detailPage(String id){
        if(id==null||!id.matches("[A-Za-z0-9_-]{1,80}"))throw new IllegalArgumentException("国图书目标识无效");
        var root=json(BASE+"/api/v1/item/"+id+"/1/999","");var result=root.path("result");var data=result.path("biblio");
        if(!data.isObject()||!data.path("200a").isArray())throw PublicNovelClient.invalid();
        if(!id.equals(result.path("esBook").path("UID").asText()))throw PublicNovelClient.invalid();
        var authors=new ArrayList<String>();authors.addAll(strings(data.path("700a")));authors.addAll(strings(data.path("701a")));
        String responsibility=first(data,"200f");if(authors.size()<=1&&responsibility!=null)authors=new ArrayList<>(List.of(cleanName(responsibility)));
        var translators=new ArrayList<String>();var names=strings(data.path("702a"));var roles=strings(data.path("7024"));
        if(roles.size()==1&&roles.get(0).contains("译"))translators.addAll(names);
        String isbn=strings(data.path("010a")).stream().map(BookIsbn::canonical).filter(Objects::nonNull).findFirst().orElse(null),rawPages=first(data,"215a");
        Integer pages=null;if(rawPages!=null&&rawPages.matches("[0-9]{1,6}页"))pages=Integer.parseInt(rawPages.substring(0,rawPages.length()-1));
        String lang=first(data,"101a");lang="chi".equals(lang)?"zh":"eng".equals(lang)?"en":null;
        var notes=new LinkedHashMap<String,String>();String classification=first(data,"690a");if(classification!=null)notes.put("classificationCode",classification);String edition=first(data,"205a");if(edition!=null)notes.put("edition",edition);
        var tags=new ArrayList<String>(strings(data.path("606a")));tags.addAll(strings(data.path("606j")));
        return new Book(id,first(data,"200a"),BASE+"/v2/detail/"+id,authors.stream().filter(name->!name.isBlank()).distinct().toList(),translators,
                String.join("\n",strings(data.path("330a"))),null,new Edition(isbn,first(data,"210c"),date(first(data,"210d")),pages,lang,first(data,"010d"),notes),List.of(),tags.stream().distinct().toList());
    }
    private static String cleanName(String value){return value.replaceAll("[（(][^）)]*[）)]|\\[[^]]*]","").replaceFirst("(?:编著|主编|著|编|译)$","").strip();}
}
