package com.unifiedmedia.cms.document.epub;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.parser.Parser;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** A complete EPUB package is authoritative. Text is only a bounded analysis/preview projection. */
public final class EpubDocumentCodec {
    public static final long MAX_PACKAGE_BYTES=4L*1024*1024*1024;
    private static final long MAX_EXPANDED_BYTES=4L*1024*1024*1024;
    private static final int MAX_XML_BYTES=64*1024*1024,MAX_TEXT_CHARS=32*1024*1024;
    private EpubDocumentCodec() { }
    public record Section(String title,int offset) { }
    public record Parsed(String text,Map<String,FieldValue> metadata,List<Section> sections,String coverEntry,String coverMime) {
        public BookDocument document(String name,BookPackageReference reference){return BookDocument.packaged(name,text,reference);}
        public ChapterCatalog chapters(BookDocument document) {
            var chapters=new ArrayList<ChapterInfo>();
            int line=1,index=0;
            for(var section:sections) {
                while(index<section.offset()){if(text.charAt(index)=='\n')line++;index++;}
                chapters.add(new ChapterInfo(section.title(),line,section.offset(),"epub"));
            }
            return new ChapterCatalog(document.contentHash(),chapters,false);
        }
    }
    public record Cover(byte[] bytes,String mime,String extension) { }
    private record Item(String id,String path,String mime,String properties) { }
    private record PackageInfo(String opfPath,Document opf,Element metadata,Element manifest,Element spine,Map<String,Item> items) { }

    public static Parsed read(Path path) throws IOException {
        if(Files.size(path)>MAX_PACKAGE_BYTES)throw new IOException("EPUB超过图书包大小限制");
        try(var zip=new ZipFile(path.toFile())) {
            validate(zip);
            PackageInfo info=info(zip);
            var fields=metadata(info.metadata());
            StringBuilder text=new StringBuilder();var starts=new LinkedHashMap<String,Integer>();var anchors=new HashMap<String,Integer>();
            var sections=new ArrayList<Section>();
            var readPaths=new LinkedHashSet<String>();
            for(var ref:children(info.spine(),"itemref")) {
                Item item=info.items().get(ref.attr("idref"));
                if(item==null)throw new IOException("EPUB阅读顺序引用了不存在的资源");
                readPaths.add(item.path());
            }
            // Notes and appendices outside the spine remain in the package and the text projection.
            info.items().values().stream().filter(item->item.mime().equals("application/xhtml+xml")&&!item.properties().contains("nav")).forEach(item->readPaths.add(item.path()));
            for(String entry:readPaths) {
                Document html=html(zip,entry);Element body=first(html,"body");
                if(body==null)body=first(html,"svg");
                if(body==null)throw new IOException("EPUB正文资源缺少可读取结构");
                int start=text.length();starts.put(entry,start);
                append(body,text,anchors,entry,0);
                if(text.length()>start) {
                    String title=Optional.ofNullable(first(body,"h1")).map(Element::text).filter(s->!s.isBlank())
                            .orElseGet(()->Optional.ofNullable(first(html,"title")).map(Element::text).orElse(""));
                    if(!title.isBlank())sections.add(new Section(title,start));
                    text.append("\n\n");
                }
                if(text.length()>MAX_TEXT_CHARS)throw new IOException("EPUB文字内容超过分析大小限制");
            }
            var navigation=new ArrayList<Section>();
            for(var item:info.items().values()) {
                if(item.properties().contains("nav")) {
                    var navDoc=html(zip,item.path());
                    for(var nav:navDoc.getAllElements()) if(local(nav).equals("nav")&&Arrays.asList(nav.attr("epub:type").split("\\s+")).contains("toc"))
                        for(var link:nav.getElementsByTag("a"))addSection(navigation,item.path(),link.attr("href"),link.text(),starts,anchors);
                }
            }
            if(navigation.isEmpty()) for(var item:info.items().values())if(item.mime().equals("application/x-dtbncx+xml")) {
                var ncx=xml(zip,item.path());
                for(var point:ncx.getAllElements())if(local(point).equals("navPoint")) {
                    Element label=first(point,"navLabel"),content=first(point,"content");
                    if(label!=null&&content!=null)addSection(navigation,item.path(),content.attr("src"),label.text(),starts,anchors);
                }
            }
            if(!navigation.isEmpty())sections=navigation;
            var unique=new TreeMap<Integer,Section>();sections.stream().filter(section->section.offset()<text.length()).forEach(section->unique.putIfAbsent(section.offset(),section));
            String cover=null,mime=null;
            for(var item:info.items().values())if(Arrays.asList(item.properties().split("\\s+")).contains("cover-image")){cover=item.path();mime=item.mime();break;}
            if(cover==null)for(var meta:children(info.metadata(),"meta"))if(meta.attr("name").equals("cover")) {
                var item=info.items().get(meta.attr("content"));if(item!=null){cover=item.path();mime=item.mime();}
            }
            return new Parsed(text.toString(),Map.copyOf(fields),List.copyOf(unique.values()),cover,mime);
        }
    }
    public static byte[] readCover(Path path,String entry) throws IOException {
        try(var zip=new ZipFile(path.toFile())){return bytes(zip,entry,25*1024*1024);}
    }
    /** Repackage the original resources; only managed metadata and the selected cover are updated. */
    public static void rewrite(Path source,Path target,ResolvedMetadata metadata,Cover cover) throws IOException {
        try(var zip=new ZipFile(source.toFile());var output=new ZipOutputStream(Files.newOutputStream(target))) {
            PackageInfo info=info(zip);var replacements=new LinkedHashMap<String,byte[]>();
            replace(info.metadata(),"title",List.of(Objects.requireNonNullElse(metadata.title(),"未命名作品")));
            replace(info.metadata(),"description",metadata.summary()==null?List.of():List.of(metadata.summary()));
            replace(info.metadata(),"language",List.of(Objects.requireNonNullElse(metadata.language(),"zh")));
            for(String field:List.of("publisher","publishedDate")) {
                var value=metadata.fields().get(field);String text=value==null||value.value()==null?null:String.valueOf(value.value());
                replace(info.metadata(),field.equals("publishedDate")?"date":field,text==null||text.isBlank()?List.of():List.of(text));
            }
            updateCreators(info,metadata);
            // Existing UID remains a container identifier; it must not masquerade as an obsolete ISBN.
            Element packageElement=first(info.opf(),"package");String uid=packageElement.attr("unique-identifier");
            packageElement.attr("xmlns:opf","http://www.idpf.org/2007/opf");
            for(var identifier:children(info.metadata(),"identifier"))if(identifier.id().equals(uid)) {
                identifier.text("urn:sha256:"+DigestUtil.computeContentHash(source));identifier.removeAttr("opf:scheme");
            }
            children(info.metadata(),"identifier").stream().filter(element->element.attr("opf:scheme").equalsIgnoreCase("ISBN")||element.text().toLowerCase(Locale.ROOT).startsWith("urn:isbn:")).toList().forEach(Element::remove);
            var isbn=metadata.fields().get("isbn");
            if(isbn!=null&&isbn.value()!=null&&!String.valueOf(isbn.value()).isBlank())info.metadata().appendElement("dc:identifier").attr("opf:scheme","ISBN").text(String.valueOf(isbn.value()));
            info.metadata().attr("xmlns:dc","http://purl.org/dc/elements/1.1/");
            if(uid.isBlank()||info.metadata().getElementById(uid)==null) {uid=uniqueId(info.opf(),"um-container-id");packageElement.attr("unique-identifier",uid);info.metadata().appendElement("dc:identifier").attr("id",uid).text("urn:sha256:"+DigestUtil.computeContentHash(source));}
            var modified=metadata.fields().get("metadataUpdatedAt");
            if(modified!=null&&modified.value() instanceof String timestamp) {
                var elements=children(info.metadata(),"meta").stream().filter(element->element.attr("property").equals("dcterms:modified")).toList();
                if(!elements.isEmpty())elements.forEach(element->element.text(timestamp));
                else if(packageElement.attr("version").startsWith("3"))info.metadata().appendElement("meta").attr("property","dcterms:modified").text(timestamp);
            }
            if(cover!=null) {
                if(cover.bytes()==null||cover.bytes().length>25*1024*1024||!Set.of("png","jpg","gif").contains(cover.extension()))throw new IOException("EPUB选用封面不合法");
                String root=info.opfPath().contains("/")?info.opfPath().substring(0,info.opfPath().lastIndexOf('/')+1):"";
                String coverPath=root+"_unified_media/cover-"+DigestUtil.computeBytesHash(cover.bytes())+"."+cover.extension();
                replacements.put(coverPath,cover.bytes());
                String originalCover=null;
                for(var item:info.items().values())if(Arrays.asList(item.properties().split("\\s+")).contains("cover-image"))originalCover=item.path();
                for(var element:children(info.metadata(),"meta"))if(element.attr("name").equals("cover")) {
                    var item=info.items().get(element.attr("content"));if(item!=null)originalCover=item.path();
                }
                var coverPages=new LinkedHashSet<String>();
                for(var element:info.opf().getAllElements())if(local(element).equals("reference")&&element.attr("type").equals("cover"))coverPages.add(resolve(info.opfPath(),element.attr("href")));
                for(var item:info.items().values())if(item.properties().contains("nav"))for(var element:html(zip,item.path()).getAllElements())
                    if(local(element).equals("a")&&Arrays.asList(element.attr("epub:type").split("\\s+")).contains("cover"))coverPages.add(resolve(item.path(),element.attr("href")));
                boolean updated=false;
                if(originalCover!=null)for(String entry:coverPages) {
                    if(info.items().values().stream().noneMatch(item->item.path().equals(entry)&&item.mime().equals("application/xhtml+xml")))continue;
                    Document page=xml(zip,entry);boolean changed=false;
                    for(var element:page.getAllElements())if(Set.of("img","image").contains(local(element)))for(String attribute:List.of("src","href","xlink:href"))
                        if(element.hasAttr(attribute)&&resolve(entry,element.attr(attribute)).equals(originalCover)){element.attr(attribute,relative(entry,coverPath));changed=true;}
                    if(changed){replacements.put(entry,serialize(page));updated=true;}
                }
                children(info.metadata(),"meta").stream().filter(element->element.attr("name").equals("cover")).toList().forEach(Element::remove);
                for(var item:children(info.manifest(),"item"))item.attr("properties",Arrays.stream(item.attr("properties").split("\\s+")).filter(value->!value.equals("cover-image")).collect(java.util.stream.Collectors.joining(" ")));
                String imageId=uniqueId(info.opf(),"um-cover-image");
                Element coverItem=info.manifest().appendElement("item").attr("id",imageId).attr("href",relative(info.opfPath(),coverPath)).attr("media-type",cover.mime());
                if(packageElement.attr("version").startsWith("3"))coverItem.attr("properties","cover-image");
                info.metadata().appendElement("meta").attr("name","cover").attr("content",imageId);
                if(!updated) {
                    String pagePath=root+"_unified_media/cover-"+DigestUtil.computeBytesHash(cover.bytes())+".xhtml",pageId=uniqueId(info.opf(),"um-cover-page");
                    String imageHref=relative(pagePath,coverPath);
                    replacements.put(pagePath,("<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>封面</title></head><body style=\"margin:0;text-align:center\"><img src=\""+imageHref+"\" alt=\"封面\" style=\"max-width:100%;max-height:100vh\"/></body></html>").getBytes(StandardCharsets.UTF_8));
                    info.manifest().appendElement("item").attr("id",pageId).attr("href",relative(info.opfPath(),pagePath)).attr("media-type","application/xhtml+xml");
                    info.spine().prependElement("itemref").attr("idref",pageId);
                }
            }
            replacements.put(info.opfPath(),serialize(info.opf()));
            for(var item:info.items().values())if(item.mime().equals("application/x-dtbncx+xml")) {
                Document ncx=xml(zip,item.path());Element title=first(ncx,"docTitle");
                if(title!=null){Element text=first(title,"text");if(text!=null)text.text(Objects.requireNonNullElse(metadata.title(),"未命名作品"));replacements.put(item.path(),serialize(ncx));}
            }
            byte[] mime="application/epub+zip".getBytes(StandardCharsets.US_ASCII);ZipEntry mimeEntry=entry("mimetype");mimeEntry.setMethod(ZipEntry.STORED);mimeEntry.setSize(mime.length);CRC32 crc=new CRC32();crc.update(mime);mimeEntry.setCrc(crc.getValue());output.putNextEntry(mimeEntry);output.write(mime);output.closeEntry();
            for(var original:Collections.list(zip.entries())) {
                if(original.isDirectory()||original.getName().equals("mimetype")||original.getName().equals("META-INF/signatures.xml"))continue;
                output.putNextEntry(entry(original.getName()));byte[] replacement=replacements.remove(original.getName());
                if(replacement!=null)output.write(replacement);else try(var input=zip.getInputStream(original)){input.transferTo(output);}
                output.closeEntry();
            }
            for(var replacement:replacements.entrySet()){output.putNextEntry(entry(replacement.getKey()));output.write(replacement.getValue());output.closeEntry();}
        }
    }
    private static ZipEntry entry(String name){var entry=new ZipEntry(name);entry.setTimeLocal(java.time.LocalDateTime.of(1980,1,1,0,0));return entry;}
    private static String uniqueId(Document document,String base){String id=base;int index=1;while(document.getElementById(id)!=null)id=base+"-"+index++;return id;}
    private static void removeManaged(Element parent,Element element){String id=element.id();if(!id.isBlank())children(parent,"meta").stream().filter(meta->meta.attr("refines").equals("#"+id)).toList().forEach(Element::remove);element.remove();}
    private static void replace(Element parent,String name,List<String> values){children(parent,name).forEach(element->removeManaged(parent,element));values.forEach(value->parent.appendElement("dc:"+name).text(value));}
    private static void updateCreators(PackageInfo info,ResolvedMetadata metadata) {
        var roles=Map.of("AUTHOR","aut","TRANSLATOR","trl","EDITOR","edt","ILLUSTRATOR","ill");
        for(var element:new ArrayList<>(info.metadata().children()))if(Set.of("creator","contributor").contains(local(element))) {
            String role=creatorRole(info.metadata(),element);
            if(roles.containsValue(role)||(local(element).equals("creator")&&role.isBlank()))removeManaged(info.metadata(),element);
        }
        var creators=new ArrayList<Map<String,String>>();var supplied=metadata.fields().get("creators");
        if(supplied!=null&&supplied.value() instanceof List<?> values)for(var value:values)if(value instanceof Map<?,?> map&&map.get("name") instanceof String name&&map.get("role") instanceof String role&&roles.containsKey(role))creators.add(Map.of("name",name,"role",role));
        if(creators.stream().noneMatch(creator->creator.get("role").equals("AUTHOR"))) {
            var suppliedAuthors=metadata.fields().get("authors");
            if(suppliedAuthors!=null&&suppliedAuthors.value() instanceof List<?> authors)for(var author:authors)
                if(author instanceof String name&&!name.isBlank())creators.add(Map.of("name",name,"role","AUTHOR"));
            if(creators.stream().noneMatch(creator->creator.get("role").equals("AUTHOR"))&&metadata.author()!=null)creators.add(Map.of("name",metadata.author(),"role","AUTHOR"));
        }
        for(var creator:creators) {
            String id=uniqueId(info.opf(),"um-creator");
            var element=info.metadata().appendElement(creator.get("role").equals("AUTHOR")?"dc:creator":"dc:contributor").attr("id",id).text(creator.get("name"));
            if(first(info.opf(),"package").attr("version").startsWith("3"))
                info.metadata().appendElement("meta").attr("refines","#"+id).attr("property","role").attr("scheme","marc:relators").text(roles.get(creator.get("role")));
            else element.attr("opf:role",roles.get(creator.get("role")));
        }
    }
    private static String creatorRole(Element metadata,Element element){String role=element.attr("opf:role");if(role.isBlank()&&!element.id().isBlank())for(var meta:children(metadata,"meta"))if(meta.attr("refines").equals("#"+element.id())&&meta.attr("property").equals("role"))role=meta.text().trim();return role;}
    private static byte[] serialize(Document document){document.outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.xml).charset(StandardCharsets.UTF_8);for(Node node:document.childNodes())if(node instanceof XmlDeclaration declaration)declaration.attr("encoding","UTF-8");return document.outerHtml().getBytes(StandardCharsets.UTF_8);}
    private static String relative(String from,String target) throws IOException {
        try{Path parent=Path.of(from).getParent();String path=(parent==null?Path.of(target):parent.relativize(Path.of(target))).toString().replace('\\','/');return new URI(null,null,path,null).toASCIIString();}
        catch(Exception invalid){throw new IOException("EPUB资源相对地址不合法");}
    }
    private static void addSection(List<Section> sections,String base,String href,String title,Map<String,Integer> starts,Map<String,Integer> anchors) throws IOException {
        String entry=resolve(base,href);Integer offset=starts.get(entry);
        String fragment;
        try{fragment=URI.create(href.replace(" ","%20")).getFragment();}catch(Exception invalid){throw new IOException("EPUB目录地址不合法");}
        if(fragment!=null)offset=anchors.get(entry+"#"+fragment);
        if(offset!=null&&!title.isBlank())sections.add(new Section(title,offset));
    }
    private static void append(Node node,StringBuilder out,Map<String,Integer> anchors,String entry,int depth) throws IOException {
        if(depth>512||out.length()>MAX_TEXT_CHARS)throw new IOException("EPUB正文结构或文字内容超过分析限制");
        if(node instanceof TextNode text){if((long)out.length()+text.getWholeText().length()>MAX_TEXT_CHARS)throw new IOException("EPUB文字内容超过分析限制");out.append(text.getWholeText().replace('\r','\n'));return;}
        if(!(node instanceof Element element))return;
        String tag=local(element);
        if(Set.of("script","style").contains(tag))return;
        if(element.hasAttr("id"))anchors.putIfAbsent(entry+"#"+element.id(),out.length());
        boolean block=Set.of("p","div","section","article","aside","blockquote","h1","h2","h3","h4","h5","h6","li","tr","table","pre").contains(tag);
        if(block&&out.length()>0&&out.charAt(out.length()-1)!='\n')out.append('\n');
        if(tag.equals("br"))out.append('\n');
        for(Node child:element.childNodes())append(child,out,anchors,entry,depth+1);
        if(tag.equals("td")||tag.equals("th"))out.append('\t');
        if(block&&out.length()>0&&out.charAt(out.length()-1)!='\n')out.append('\n');
    }
    private static Map<String,FieldValue> metadata(Element metadata) {
        var fields=new LinkedHashMap<String,FieldValue>();var authors=new ArrayList<String>();var creators=new ArrayList<Map<String,String>>();
        for(Element element:metadata.children()) {
            String name=local(element),value=element.text().trim();if(value.isBlank())continue;
            switch(name) {
                case "title","language","publisher"->fields.putIfAbsent(name,FieldValue.of(value,Confidence.HIGH));
                case "description"->fields.put("summary",FieldValue.of(value,Confidence.HIGH));
                case "date"->fields.putIfAbsent("publishedDate",FieldValue.of(value,Confidence.HIGH));
                case "creator","contributor"->{
                    String role=creatorRole(metadata,element);
                    if(role.equals("aut")||(name.equals("creator")&&role.isBlank())){authors.add(value);creators.add(Map.of("name",value,"role","AUTHOR"));}
                    else if(role.equals("trl")){creators.add(Map.of("name",value,"role","TRANSLATOR"));fields.put("translator",FieldValue.of(value,Confidence.HIGH));}
                    else if(role.equals("edt"))creators.add(Map.of("name",value,"role","EDITOR"));
                    else if(role.equals("ill"))creators.add(Map.of("name",value,"role","ILLUSTRATOR"));
                }
                case "identifier"->{if(element.attr("opf:scheme").equalsIgnoreCase("ISBN")||value.toLowerCase(Locale.ROOT).startsWith("urn:isbn:")) {
                    String isbn=value.replaceFirst("(?i)^urn:isbn:","").replaceAll("[-\\s]","");
                    fields.put("isbn",FieldValue.of(isbn,Confidence.HIGH));
                }}
            }
        }
        if(!authors.isEmpty()){fields.put("author",FieldValue.of(String.join("、",authors),Confidence.HIGH));fields.put("authors",FieldValue.of(List.copyOf(authors),Confidence.HIGH));}
        if(!creators.isEmpty())fields.put("creators",FieldValue.of(creators,Confidence.HIGH));
        return fields;
    }
    private static PackageInfo info(ZipFile zip) throws IOException {
        Document container=xml(zip,"META-INF/container.xml");Element root=first(container,"rootfile");
        if(container.getAllElements().stream().filter(element->local(element).equals("rootfile")).count()!=1)throw new IOException("当前暂不支持多阅读版本的EPUB包");
        if(root==null)throw new IOException("EPUB缺少主出版文档声明");
        String opfPath=resolve("",root.attr("full-path"));Document opf=xml(zip,opfPath);
        Element metadata=first(opf,"metadata"),manifest=first(opf,"manifest"),spine=first(opf,"spine");
        if(metadata==null||manifest==null||spine==null)throw new IOException("EPUB出版结构不完整");
        var items=new LinkedHashMap<String,Item>();
        for(Element item:children(manifest,"item")) {
            String id=item.attr("id"),path=resolve(opfPath,item.attr("href"));
            if(id.isBlank()||zip.getEntry(path)==null||items.putIfAbsent(id,new Item(id,path,item.attr("media-type"),item.attr("properties")))!=null)
                throw new IOException("EPUB资源清单不完整或标识重复");
        }
        return new PackageInfo(opfPath,opf,metadata,manifest,spine,items);
    }
    private static void validate(ZipFile zip) throws IOException {
        if(zip.size()>32768)throw new IOException("EPUB资源数量超过限制");
        if(!new String(bytes(zip,"mimetype",128),StandardCharsets.US_ASCII).trim().equals("application/epub+zip"))throw new IOException("输入不是有效EPUB图书包");
        if(zip.getEntry("META-INF/encryption.xml")!=null)throw new IOException("当前暂不支持包含加密资源的EPUB");
        var names=new HashSet<String>();long expanded=0;
        for(var entry:Collections.list(zip.entries())) {
            String name=entry.getName();safeName(name);
            if(!names.add(name))throw new IOException("EPUB资源地址重复");
            if(entry.isDirectory())continue;
            CRC32 crc=new CRC32();long count=0;
            try(var stream=zip.getInputStream(entry)){byte[] buffer=new byte[65536];int length;
                while((length=stream.read(buffer))!=-1){count+=length;expanded+=length;if(count>512L*1024*1024||expanded>MAX_EXPANDED_BYTES)throw new IOException("EPUB展开资源超过限制");crc.update(buffer,0,length);}}
            if(count!=entry.getSize()||crc.getValue()!=entry.getCrc())throw new IOException("EPUB资源完整性校验失败");
        }
    }
    private static String resolve(String base,String href) throws IOException {
        try {
            URI relative=URI.create(href.replace(" ","%20"));
            if(relative.isAbsolute()||relative.getAuthority()!=null||relative.getQuery()!=null)throw new IllegalArgumentException();
            URI resolved=new URI("epub",null,"/"+base,null).resolve(relative).normalize();
            String path=resolved.getPath();if(path==null||!path.startsWith("/"))throw new IllegalArgumentException();
            String name=path.substring(1);safeName(name);return name;
        }catch(Exception invalid){throw new IOException("EPUB内部资源地址不合法");}
    }
    private static void safeName(String name) throws IOException {
        if(name.isEmpty()||name.length()>4096||name.startsWith("/")||name.contains("//")||name.contains("\\")||name.contains(":"))throw new IOException("EPUB资源地址不合法");
        for(String part:name.split("/",-1))if(part.equals("..")||part.equals(".")||part.chars().anyMatch(c->c<32||c==127))throw new IOException("EPUB资源地址不合法");
    }
    private static byte[] bytes(ZipFile zip,String entry,int limit) throws IOException {
        ZipEntry resource=zip.getEntry(entry);if(resource==null||resource.isDirectory())throw new IOException("EPUB缺少必需资源");
        if(resource.getSize()>limit)throw new IOException("EPUB资源超过读取限制");
        try(var input=zip.getInputStream(resource)){byte[] bytes=input.readNBytes(limit+1);if(bytes.length>limit)throw new IOException("EPUB资源超过读取限制");return bytes;}
    }
    private static Document xml(ZipFile zip,String entry) throws IOException {
        return Jsoup.parse(new ByteArrayInputStream(bytes(zip,entry,MAX_XML_BYTES)),null,"",Parser.xmlParser());
    }
    private static Document html(ZipFile zip,String entry) throws IOException {
        return Jsoup.parse(new ByteArrayInputStream(bytes(zip,entry,MAX_XML_BYTES)),null,"");
    }
    private static String local(Element element){String name=element.tagName();int colon=name.indexOf(':');return colon<0?name:name.substring(colon+1);}
    private static Element first(Element root,String name){for(Element element:root.getAllElements())if(local(element).equals(name))return element;return null;}
    private static List<Element> children(Element root,String name){return root.children().stream().filter(element->local(element).equals(name)).toList();}
}
