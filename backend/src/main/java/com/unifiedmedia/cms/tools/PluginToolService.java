package com.unifiedmedia.cms.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.storage.spi.StorageProviderException;
import com.unifiedmedia.cms.tools.spi.ToolPlugin;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.file.StandardOpenOption.*;

/** Durable standalone jobs. Journals contain user inputs/results, never connection configuration or credentials. */
@Service
public class PluginToolService {
    private final Pf4jPluginManager plugins;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final StorageProviderRegistry providers;
    private final PluginRuntimeGate gate;
    private final ObjectMapper json;
    private final Path root;
    private final Map<UUID,Job> jobs=new ConcurrentHashMap<>();
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"plugin-tools");t.setDaemon(true);return t;});
    public record Start(UUID requestId,UUID nodeId,String directory,String text,String directoryLabel,boolean batchAcceleration) {
        public Start(UUID requestId,UUID nodeId,String directory,String text){this(requestId,nodeId,directory,text,null);}
        public Start(UUID requestId,UUID nodeId,String directory,String text,String directoryLabel){this(requestId,nodeId,directory,text,directoryLabel,false);}
    }
    public record Saved(UUID id,String toolId,String version,UUID nodeId,String directory,Map<String,Object> identity,
                        List<ToolPlugin.Item> items,String text,String state,String message,Instant created,String directoryLabel,boolean batchAcceleration) {
        public Saved(UUID id,String toolId,String version,UUID nodeId,String directory,Map<String,Object> identity,List<ToolPlugin.Item> items,String text,String state,String message,Instant created,String directoryLabel){this(id,toolId,version,nodeId,directory,identity,items,text,state,message,created,directoryLabel,false);}
    }
    public record Event(int index,ToolPlugin.Result result) { }
    private static final class Job {
        Saved saved;
        final Map<Integer,ToolPlugin.Result> results=new LinkedHashMap<>();
        volatile boolean pause;
        boolean scheduled;
        Job(Saved saved){this.saved=saved;}
    }
    public PluginToolService(Pf4jPluginManager plugins,StorageNodeRepository nodes,StorageAdapterRegistry adapters,
            StorageProviderRegistry providers,PluginRuntimeGate gate,ObjectMapper json,
            @Value("${cms.tools.root:${cms.data-root}/plugin-tools}") String root){
        this.plugins=plugins;this.nodes=nodes;this.adapters=adapters;this.providers=providers;this.gate=gate;this.json=json;this.root=Path.of(root).toAbsolutePath();
    }
    @PostConstruct public void restore()throws IOException{
        Files.createDirectories(root);
        try(var files=Files.list(root)){
            for(var file:files.filter(p->p.getFileName().toString().matches("[0-9a-f-]{36}\\.json")).toList()){
                var saved=json.readValue(file.toFile(),Saved.class);var job=new Job(saved);
                Path journal=root.resolve(saved.id()+".jsonl");
                boolean incomplete=false;
                if(Files.exists(journal))try(var reader=Files.newBufferedReader(journal)){
                    for(String line;(line=reader.readLine())!=null;){
                        // An interrupted final append is not a completed item; resume verifies the destination before import.
                        try{var event=json.readValue(line,Event.class);job.results.put(event.index(),event.result());}
                        catch(com.fasterxml.jackson.core.JsonProcessingException partial){incomplete=true;break;}
                    }
                }
                if(incomplete){
                    var complete=new StringBuilder();for(var event:job.results.entrySet())complete.append(json.writeValueAsString(new Event(event.getKey(),event.getValue()))).append('\n');
                    Files.writeString(journal,complete.toString(),TRUNCATE_EXISTING);
                }
                jobs.put(saved.id(),job);
                if(Set.of("RUNNING","QUEUED","PAUSING").contains(saved.state()))state(job,"PAUSED","服务已重启，已保留完成项；可继续未完成部分");
            }
        }
    }
    public List<Map<String,Object>> tools(){return gate.call(()->plugins.captureTools().values().stream().map(entry->{
        var d=entry.definition();var view=new LinkedHashMap<String,Object>();
        view.put("id",d.id());view.put("name",d.name());view.put("description",d.description());view.put("inputLabel",d.inputLabel());view.put("example",d.example());
        // LIBRARY-01 插件工具入口纠偏：页面明示工具所属插件，用户始终知道当前在使用哪个插件。
        view.put("pluginId",entry.pluginId());view.put("pluginVersion",entry.version());
        var connections=new ArrayList<Map<String,Object>>();
        for(var node:nodes.findAll()){
            var provider=providers.find(node.getProviderType());
            if(provider.isEmpty()||provider.get().capabilities().stream().noneMatch(c->c.name().equals(d.storageCapability())))continue;
            connections.add(Map.of("id",node.getId(),"name",node.getName(),"readonly",Boolean.TRUE.equals(node.getIsReadonly()),"maintaining",Boolean.TRUE.equals(node.getIsMaintaining()),"batchImport",adapters.getAdapter(node.getProviderType()).supportsHashImportBatch()));
        }
        view.put("connections",connections);return (Map<String,Object>)view;
    }).toList());}
    private Pf4jPluginManager.ToolEntry tool(String id){var tool=plugins.captureTools().get(id);if(tool==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"工具插件未安装或不可用");return tool;}
    public Map<String,Object> preview(String id,String text){return gate.call(()->{
        var items=tool(id).plugin().parse(text);
        long valid=items.stream().filter(i->i.problem()==null).count();
        return Map.of("total",items.size(),"valid",valid,"skipped",items.size()-valid,"items",items.stream().limit(100).toList());
    });}
    private Map<String,Object> identity(com.unifiedmedia.cms.entity.StorageNode node){
        var fields=providers.require(node.getProviderType()).identityFields();var identity=new TreeMap<String,Object>();
        identity.put("providerType",node.getProviderType());for(var key:fields)identity.put(key,node.getConfig().get(key));return Collections.unmodifiableMap(identity);
    }
    private com.unifiedmedia.cms.entity.StorageNode connection(UUID id){
        if(id==null)throw new IllegalArgumentException("请选择已登录的存储连接");
        var node=nodes.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"存储连接已不存在"));
        if(Boolean.TRUE.equals(node.getIsReadonly())||Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalArgumentException("连接当前只读或维护中，不能导入");
        if(!adapters.getAdapter(node.getProviderType()).supportsHashImport())throw new IllegalArgumentException("该连接不支持此工具需要的能力");return node;
    }
    public synchronized Map<String,Object> start(String id,Start request){return gate.call(()->{
        if(request.requestId()==null||request.directory()==null||!request.directory().startsWith("/")||request.directory().length()>16384)throw new IllegalArgumentException("请选择有效的目标目录");
        var previous=jobs.get(request.requestId());
        if(previous!=null){
            var s=previous.saved;if(!s.toolId().equals(id)||!s.nodeId().equals(request.nodeId())||!s.directory().equals(request.directory())||!s.text().equals(request.text())||s.batchAcceleration()!=request.batchAcceleration())throw new IllegalArgumentException("提交标识已用于其他任务");
            return view(previous,0,100);
        }
        var tool=tool(id);var node=connection(request.nodeId());var items=tool.plugin().parse(request.text());
        if(request.batchAcceleration()&&!adapters.getAdapter(node.getProviderType()).supportsHashImportBatch())throw new IllegalArgumentException("该连接不支持批量加速");
        String label=request.directoryLabel();if(label!=null&&label.length()>16384)throw new IllegalArgumentException("目录显示名称过长");
        var account=identity(node);
        for(var existing:jobs.values().stream().sorted(Comparator.comparing((Job j)->j.saved.created()).reversed()).toList()){
            synchronized(existing){
                var s=existing.saved;
                if(s.state().equals("COMPLETED")||!s.toolId().equals(id)||!s.version().equals(tool.version())
                        ||!s.nodeId().equals(node.getId())||!s.directory().equals(request.directory())||!s.identity().equals(account)
                        ||s.items().size()!=items.size())continue;
                boolean same=true;
                for(int i=0;i<items.size();i++){
                    var left=s.items().get(i);var right=items.get(i);
                    if(!Objects.equals(left.name(),right.name())||!Objects.equals(left.directory(),right.directory())
                            ||!left.values().equals(right.values())||!Objects.equals(left.problem(),right.problem())){same=false;break;}
                }
                if(same){var result=view(existing,0,100);result.put("reused",true);return result;}
            }
        }
        var saved=new Saved(request.requestId(),id,tool.version(),node.getId(),request.directory(),account,items,request.text(),"QUEUED","等待执行",Instant.now(),label,request.batchAcceleration());
        var job=new Job(saved);save(job);jobs.put(saved.id(),job);schedule(job);return view(job,0,100);
    });}
    private void schedule(Job job){synchronized(job){if(job.scheduled)return;job.scheduled=true;job.pause=false;}worker.submit(()->run(job));}
    private void run(Job job){
        try{gate.call(()->{
            var entry=tool(job.saved.toolId());
            if(!entry.version().equals(job.saved.version())){state(job,"PAUSED","工具版本已变化，请保留记录并重新预览未完成链接");return null;}
            state(job,"RUNNING","正在执行");
            for(int i=0;i<job.saved.items().size();){
                if(job.pause||Thread.currentThread().isInterrupted()){state(job,"PAUSED","已暂停，完成项已保留");return null;}
                synchronized(job){var done=job.results.get(i);if(done!=null){i++;continue;}}
                var node=connection(job.saved.nodeId());
                if(!identity(node).equals(job.saved.identity())){state(job,"PAUSED","连接账号已变化，已停止导入；请恢复原账号");return null;}
                var adapter=adapters.getAdapter(node.getProviderType());
                boolean accelerated=job.saved.batchAcceleration();int end=Math.min(i+(accelerated?10:1),job.saved.items().size());
                var buffered=new ArrayList<Event>();int current=-1;boolean accountChanged=false;
                try(var batch=accelerated?adapter.openHashImportBatch(node,job.saved.directory()):null){
                    for(;i<end;i++){
                        if(job.pause||Thread.currentThread().isInterrupted())break;
                        synchronized(job){var done=job.results.get(i);if(done!=null)continue;}
                        var currentNode=connection(job.saved.nodeId());
                        if(!identity(currentNode).equals(job.saved.identity())){accountChanged=true;throw new StorageProviderException(StorageProviderException.Code.AUTH_REQUIRED);}
                        current=i;
                        var result=entry.plugin().execute(job.saved.items().get(i),request->batch==null?adapter.importByHash(currentNode,job.saved.directory(),request):batch.importByHash(request));
                        var event=new Event(i,result);if(batch==null)append(job,event);else buffered.add(event);
                        current=-1;
                    }
                    if(batch!=null)batch.verify();
                    for(var event:buffered)append(job,event);
                }catch(StorageProviderException failure){
                    boolean connectionUnavailable=failure.connectionFailure()!=StorageProviderException.ConnectionFailure.NONE;
                    boolean global=connectionUnavailable||failure.code()==StorageProviderException.Code.AUTH_REQUIRED||failure.code()==StorageProviderException.Code.RATE_LIMITED
                            ||current<0&&buffered.isEmpty();
                    String message=switch(failure.code()){
                        case AUTH_REQUIRED->accountChanged?"连接账号已变化，已停止导入；请恢复原账号":"登录已失效，请在存储连接中重新登录后继续";
                        case RATE_LIMITED->"存储服务请求受限，请稍后继续";
                        case CONFLICT->"目标文件发生冲突，已记录";
                        case NOT_FOUND->"目标文件或目录不存在，已记录";
                        case INVALID_RESPONSE->"存储服务返回的数据无法识别，本条结果待核对";
                        case UNAVAILABLE->connectionUnavailable?"无法连接存储服务，已暂停；请检查网络后继续":"请求超时或连接中断，本条结果待核对";
                        default->"本条结果待核对，未计为成功";
                    };
                    for(var event:buffered){
                        var result=event.result();
                        if(result.status()==ToolPlugin.Status.IMPORTED||result.status()==ToolPlugin.Status.EXISTS)result=new ToolPlugin.Result(ToolPlugin.Status.UNKNOWN,message,null);
                        append(job,new Event(event.index(),result));
                    }
                    if(global){state(job,"PAUSED",message);return null;}
                    if(current>=0){
                        var status=switch(failure.code()){
                            case CONFLICT->ToolPlugin.Status.CONFLICT;
                            case NOT_FOUND->ToolPlugin.Status.NOT_FOUND;
                            default->ToolPlugin.Status.UNKNOWN;
                        };
                        append(job,new Event(current,new ToolPlugin.Result(status,message,null)));
                        i=current+1;
                    }
                    // Recorded uncertain writes are left for review; continuing must not replay them.
                }
            }
            state(job,"COMPLETED","本批已处理完成，请查看逐项结果");return null;
        });}
        catch(RuntimeException failure){state(job,"PAUSED","工具或连接暂不可用，完成项已保留，请检查后继续");}
        finally{synchronized(job){job.scheduled=false;}}
    }
    private void append(Job job,Event event){synchronized(job){
        try{Files.writeString(root.resolve(job.saved.id()+".jsonl"),json.writeValueAsString(event)+"\n",CREATE,APPEND);job.results.put(event.index(),event.result());}
        catch(IOException failure){throw new IllegalStateException("工具进度保存失败，已停止执行");}
    }}
    private void state(Job job,String state,String message){synchronized(job){var s=job.saved;
        job.saved=new Saved(s.id(),s.toolId(),s.version(),s.nodeId(),s.directory(),s.identity(),s.items(),s.text(),state,message,s.created(),s.directoryLabel(),s.batchAcceleration());save(job);
    }}
    private void save(Job job){
        try{Path temporary=root.resolve(job.saved.id()+".tmp");json.writeValue(temporary.toFile(),job.saved);Files.move(temporary,root.resolve(job.saved.id()+".json"),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
        catch(IOException failure){throw new IllegalStateException("工具记录保存失败，未继续执行");}
    }
    private Job require(UUID id){var job=jobs.get(id);if(job==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"工具任务不存在");return job;}
    public Map<String,Object> get(UUID id,int offset,int limit){return get(id,offset,limit,false);}
    public Map<String,Object> get(UUID id,int offset,int limit,boolean unsuccessful){return view(require(id),offset,limit,unsuccessful);}
    public List<Map<String,Object>> list(){return jobs.values().stream().sorted(Comparator.comparing((Job j)->j.saved.created()).reversed()).map(j->view(j,0,0)).toList();}
    public Map<String,Object> pause(UUID id){var job=require(id);synchronized(job){if(job.scheduled){job.pause=true;state(job,"PAUSING",job.saved.batchAcceleration()?"当前批次核对结束后暂停":"当前请求结束后暂停");}return view(job,0,100);}}
    public Map<String,Object> resume(UUID id){return resume(id,null);}
    public Map<String,Object> resume(UUID id,Boolean batchAcceleration){var job=require(id);synchronized(job){
        if(!job.scheduled&&!job.saved.state().equals("COMPLETED")){
            if(batchAcceleration!=null&&batchAcceleration!=job.saved.batchAcceleration()){
                var s=job.saved;var node=connection(s.nodeId());
                if(!identity(node).equals(s.identity()))throw new IllegalArgumentException("连接账号已变化，请恢复原账号");
                if(batchAcceleration&&!adapters.getAdapter(node.getProviderType()).supportsHashImportBatch())throw new IllegalArgumentException("该连接不支持批量加速");
                job.saved=new Saved(s.id(),s.toolId(),s.version(),s.nodeId(),s.directory(),s.identity(),s.items(),s.text(),s.state(),s.message(),s.created(),s.directoryLabel(),batchAcceleration);
            }
            state(job,"QUEUED","等待继续");schedule(job);
        }
        return view(job,0,100);
    }}
    private Map<String,Object> view(Job job,int offset,int limit){return view(job,offset,limit,false);}
    private Map<String,Object> view(Job job,int offset,int limit,boolean unsuccessful){synchronized(job){
        var indexes=new ArrayList<Integer>();
        for(int i=0;i<job.saved.items().size();i++){
            var result=job.results.get(i);
            if(!unsuccessful||result!=null&&result.status()!=ToolPlugin.Status.IMPORTED&&result.status()!=ToolPlugin.Status.EXISTS)indexes.add(i);
        }
        offset=Math.max(0,Math.min(offset,indexes.size()));limit=Math.max(0,Math.min(limit,200));
        var counts=new LinkedHashMap<String,Long>();job.results.values().forEach(r->counts.merge(r.status().name(),1L,Long::sum));
        var rows=new ArrayList<Map<String,Object>>();
        for(int at=offset;at<Math.min(offset+limit,indexes.size());at++){
            int i=indexes.get(at);var item=job.saved.items().get(i);var r=job.results.get(i);var row=new LinkedHashMap<String,Object>();
            row.put("index",i);row.put("line",item.line());row.put("name",item.name());row.put("directory",item.directory());
            row.put("status",r==null?"PENDING":r.status().name());row.put("message",r==null?Objects.requireNonNullElse(item.problem(),""):r.message());row.put("path",r==null?null:r.path());rows.add(row);
        }
        var s=job.saved;var view=new LinkedHashMap<String,Object>(Map.of("id",s.id(),"toolId",s.toolId(),"nodeId",s.nodeId(),"directory",s.directory(),"state",s.state(),"message",s.message(),"total",s.items().size(),"processed",job.results.size(),"counts",counts,"items",rows));
        view.put("matchingTotal",indexes.size());view.put("directoryLabel",Objects.requireNonNullElse(s.directoryLabel(),s.directory()));view.put("batchAcceleration",s.batchAcceleration());return view;
    }}
    public String remaining(UUID id){var job=require(id);synchronized(job){
        var lines=job.saved.text().replace("\uFEFF","").split("\\R",-1);var out=new StringBuilder();
        for(int i=0;i<job.saved.items().size();i++){
            var r=job.results.get(i);if(r!=null&&Set.of(ToolPlugin.Status.IMPORTED,ToolPlugin.Status.EXISTS).contains(r.status()))continue;
            out.append(lines[job.saved.items().get(i).line()-1]).append('\n');
        }return out.toString();
    }}
    @PreDestroy public void close(){jobs.values().forEach(j->j.pause=true);worker.shutdownNow();}
}
