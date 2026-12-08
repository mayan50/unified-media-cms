package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.repository.*;
import com.unifiedmedia.cms.pipeline.engine.JobSourceScanner;
import com.unifiedmedia.cms.pipeline.run.PipelineRunExecutor;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.service.StorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.time.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Automatic triggers feed the ordinary organizer; never re-run a submitted observation. */
@Service @RequiredArgsConstructor
public class OrganizerDirectoryWatchService {
    private final JdbcTemplate jdbc;
    private final StorageNodeRepository nodes;
    private final JobSourceScanner scanner;
    private final BuiltInProductCatalog catalog;
    private final OrganizerBatchSubmissionService batches;
    private final PipelineRunExecutor executor;
    private final TransactionTemplate transactions;
    private final StorageAdapterRegistry adapters;
    private final OrganizerDirectoryEvents events;
    private final StorageService storage;
    private final OrganizerManualExecutionService manual;
    @org.springframework.beans.factory.annotation.Value("${cms.organizer.automation-enabled:true}")
    private boolean backgroundEnabled=true;
    private final Object nativeWatchLock=new Object();
    private final Set<UUID> inFlightRules=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<UUID,Instant> nativeRetry=new HashMap<>();
    public enum Mode { INTERVAL, DAILY, WATCH, CRON }
    public record Capability(List<Mode> modes) {}
    public record Watch(UUID id,UUID storageNodeId,String path,int intervalMinutes,boolean enabled,boolean initialized,
                        Instant lastScanAt,String lastError,long waiting,long submitted,Mode triggerMode,String dailyTime,
                        String timeZone,Instant nextScanAt,Instant nextCheckAt,String cronExpression,boolean manualRunning,String manualError,
                        boolean includeExisting,boolean watching,long processing,long attention,long completed,UUID targetLibraryId) {
        public Watch(UUID id,UUID storageNodeId,String path,int intervalMinutes,boolean enabled,boolean initialized,
                     Instant lastScanAt,String lastError,long waiting,long submitted,Mode triggerMode,String dailyTime,
                     String timeZone,Instant nextScanAt,Instant nextCheckAt,String cronExpression,boolean manualRunning,String manualError,
                     boolean includeExisting,boolean watching,long processing,long attention,long completed) {
            this(id,storageNodeId,path,intervalMinutes,enabled,initialized,lastScanAt,lastError,waiting,submitted,triggerMode,dailyTime,
                    timeZone,nextScanAt,nextCheckAt,cronExpression,manualRunning,manualError,includeExisting,watching,processing,attention,completed,null);
        }
    }
    public record Update(UUID id,UUID storageNodeId,String path,int intervalMinutes,boolean enabled,Mode triggerMode,String dailyTime,String timeZone,String cronExpression,Boolean includeExisting,UUID targetLibraryId) {
        public Update(UUID id,UUID node,String path,int minutes,boolean enabled,Mode mode,String time,String zone,String cron,Boolean includeExisting){this(id,node,path,minutes,enabled,mode,time,zone,cron,includeExisting,null);}
        public Update(UUID id,UUID node,String path,int minutes,boolean enabled,Mode mode,String time,String zone,String cron){this(id,node,path,minutes,enabled,mode,time,zone,cron,null,null);}
        public Update(UUID id,UUID node,String path,int minutes,boolean enabled,Mode mode,String time,String zone){this(id,node,path,minutes,enabled,mode,time,zone,"0 */5 * * * *",null,null);}
        public Update(UUID id,UUID node,String path,int minutes,boolean enabled){this(id,node,path,minutes,enabled,Mode.INTERVAL,"02:00","Asia/Shanghai");}
    }
    public record History(UUID jobId,UUID runId,String fileName,String status,Instant createdAt,long fileCount) {}
    public Capability capabilities(UUID nodeId) {
        var node=nodes.findById(nodeId).orElseThrow(()->new IllegalArgumentException("输入连接不存在"));
        return new Capability(adapters.getAdapter(node.getProviderType()).supportsDirectoryWatch()?List.of(Mode.INTERVAL,Mode.CRON,Mode.WATCH):List.of(Mode.INTERVAL,Mode.CRON));
    }
    private static Instant instant(java.sql.ResultSet rs,String name)throws java.sql.SQLException {var v=rs.getTimestamp(name);return v==null?null:v.toInstant();}
    private Watch row(java.sql.ResultSet rs)throws java.sql.SQLException {
        return new Watch(rs.getObject("id",UUID.class),rs.getObject("storage_node_id",UUID.class),rs.getString("path"),rs.getInt("interval_minutes"),rs.getBoolean("enabled"),rs.getBoolean("initialized"),instant(rs,"last_scan_at"),rs.getString("last_error"),rs.getLong("waiting"),rs.getLong("submitted"),Mode.valueOf(rs.getString("trigger_mode")),rs.getString("daily_time"),rs.getString("time_zone"),instant(rs,"next_scan_at"),instant(rs,"next_check_at"),rs.getString("cron_expression"),rs.getBoolean("manual_running"),rs.getString("manual_error"),rs.getBoolean("include_existing"),events.isWatching(rs.getObject("id",UUID.class)),rs.getLong("processing"),rs.getLong("attention"),rs.getLong("completed"),rs.getObject("target_library_id",UUID.class));
    }
    private static final String COUNTS="SELECT w.*,(w.manual_due_at IS NOT NULL OR "+OrganizerManualExecutionService.ACTIVE_RUNS+") AS manual_running,((SELECT count(*) FROM organizer_directory_observations o WHERE o.watch_id=w.id AND o.state='WAITING')+(SELECT count(*) FROM organizer_manual_inputs mi WHERE mi.watch_id=w.id AND w.manual_due_at IS NOT NULL AND NOT EXISTS(SELECT 1 FROM organizer_directory_observations mo WHERE mo.watch_id=w.id AND mo.path_hash=mi.path_hash AND mo.state='WAITING'))) AS waiting,(SELECT count(*) FROM organizer_directory_observations o WHERE o.watch_id=w.id AND o.state='SUBMITTED') AS submitted,"
        +fileCount("'PENDING','QUEUED','RUNNING','CANCELLING'")+" AS processing,"
        +fileCount("'FAILED','PENDING_ARBITRATION'")+" AS attention,"
        +fileCount("'SUCCESS','WARN'")+" AS completed FROM organizer_directory_watches w";
    private static String fileCount(String statuses){return "(SELECT count(*) FROM organizer_directory_observations o JOIN pipeline_runs r ON r.id=o.run_id LEFT JOIN LATERAL (SELECT status FROM pipeline_tasks WHERE run_id=o.run_id AND file_path=o.path ORDER BY created_at DESC LIMIT 1) t ON true WHERE o.watch_id=w.id AND COALESCE(t.status,CASE WHEN r.status='PENDING_ARBITRATION' THEN 'PENDING' ELSE r.status END) IN ("+statuses+"))";}
    public List<Watch> list(){return jdbc.query(COUNTS+" ORDER BY w.created_at DESC,w.id",(rs,n)->row(rs));}
    private Watch watch(UUID id){return jdbc.query(COUNTS+" WHERE w.id=?",(rs,n)->row(rs),id).stream().findFirst().orElseThrow(()->new IllegalArgumentException("自动整理规则不存在"));}
    public List<History> history(UUID id) {
        return jdbc.query("SELECT o.job_id,o.run_id,min(o.path) AS path,r.status,r.created_at,count(*) AS file_count FROM organizer_directory_observations o JOIN pipeline_runs r ON r.id=o.run_id WHERE o.watch_id=? GROUP BY o.job_id,o.run_id,r.status,r.created_at ORDER BY r.created_at DESC LIMIT 30",(rs,n)->new History(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getString(4),instant(rs,"created_at"),rs.getLong("file_count")),id);
    }
    public static Instant nextSchedule(Mode mode,int minutes,String dailyTime,String zone,Instant now) {
        return nextSchedule(mode,minutes,dailyTime,zone,"0 */5 * * * *",now);
    }
    public static Instant nextSchedule(Mode mode,int minutes,String dailyTime,String zone,String cron,Instant now) {
        if(mode==Mode.CRON)return OrganizerCronSchedule.next(cron,zone,now);
        if(mode!=Mode.DAILY)return now.plusSeconds(minutes*60L);
        var time=LocalTime.parse(dailyTime);var local=now.atZone(ZoneId.of(zone));
        var next=local.toLocalDate().atTime(time).atZone(local.getZone());
        if(!next.toInstant().isAfter(now))next=local.toLocalDate().plusDays(1).atTime(time).atZone(local.getZone());
        return next.toInstant(); // One next occurrence, never replay every missed day after downtime.
    }
    /** Schedules wait for their next occurrence after a restart; native watches reconcile on registration. */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void restoreSchedules() {
        transactions.executeWithoutResult(status->{
            for(var w:list())if(w.enabled()&&w.triggerMode()!=Mode.WATCH) {
                Instant next=w.nextScanAt().isAfter(Instant.now())?w.nextScanAt():nextSchedule(w.triggerMode(),w.intervalMinutes(),w.dailyTime(),w.timeZone(),w.cronExpression(),Instant.now());
                jdbc.update("UPDATE organizer_directory_watches SET next_scan_at=?,next_check_at=NULL WHERE id=?",java.sql.Timestamp.from(next),w.id());
                jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP WHERE watch_id=? AND state='WAITING'",w.id());
            }
        });
    }
    public UUID save(Update update) {
        if(update==null||update.storageNodeId()==null||update.path()==null||update.path().isBlank())throw new IllegalArgumentException("请选择整理目录");
        Mode mode=update.triggerMode()==null?Mode.INTERVAL:update.triggerMode();
        int minutes=update.intervalMinutes();
        if(minutes<1||minutes>10080){if(mode==Mode.INTERVAL)throw new IllegalArgumentException("间隔须为1～10080分钟");minutes=5;}
        final int interval=minutes;
        String time=update.dailyTime()==null?"02:00":update.dailyTime(),zone=update.timeZone()==null?"Asia/Shanghai":update.timeZone();
        try{if(!time.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")||zone.length()>80)throw new IllegalArgumentException();ZoneId.of(zone);}catch(RuntimeException invalid){throw new IllegalArgumentException("请选择有效的执行时间和时区");}
        String cron=update.cronExpression()==null?"0 */5 * * * *":update.cronExpression().trim();
        if(cron.length()>200)throw new IllegalArgumentException("Cron 表达式不能超过200个字符");
        if(mode==Mode.CRON)OrganizerCronSchedule.preview(cron,zone,Instant.now());
        UUID id=update.id()==null?UUID.randomUUID():update.id();
        return transactions.execute(status->{
            var node=nodes.lockResourceConnection(update.storageNodeId()).orElseThrow(()->new IllegalArgumentException("输入连接不存在"));
            var adapter=adapters.getAdapter(node.getProviderType());
            if(mode==Mode.WATCH&&!adapter.supportsDirectoryWatch()&&(update.enabled()||update.id()==null))throw new IllegalArgumentException("此存储不支持目录监听，请选择定时整理");
            if(update.enabled()&&Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalArgumentException("输入连接正在维护");
            String path=StoragePaths.directory(node,update.path());
            var old=jdbc.query(COUNTS+" WHERE w.id=? FOR UPDATE",(rs,n)->row(rs),id);
            if(update.id()!=null&&old.isEmpty())throw new IllegalArgumentException("自动整理规则不存在");
            boolean includeExisting=update.includeExisting()==null?!old.isEmpty()&&old.get(0).includeExisting():update.includeExisting();
            String originalPath=path;
            if("LOCAL".equals(node.getProviderType())&&(update.enabled()||update.id()==null||Files.exists(StoragePaths.local(path)))){try{path=StoragePaths.local(path).toRealPath().toString();if(!Files.isDirectory(StoragePaths.local(path)))throw new IllegalArgumentException();}catch(Exception invalid){throw new IllegalArgumentException("请选择存在且可访问的目录");}}
            if(!old.isEmpty()&&old.get(0).path().equals(originalPath))path=originalPath; // Existing rules retain their durable path identity, including /tmp aliases.
            if(update.enabled()){
                if(mode==Mode.WATCH){try(var probe=FileSystems.getDefault().newWatchService()){adapter.directoryWatchPath(node,path).register(probe,StandardWatchEventKinds.ENTRY_CREATE);}catch(Exception invalid){throw new IllegalArgumentException("此目录无法监听，请检查权限或选择定时整理");}}
                else storage.browseNode(node.getId(),path); // No remote calls are needed to pause a rule.
            }
            boolean locationChanged=!old.isEmpty()&&(!old.get(0).storageNodeId().equals(node.getId())||!old.get(0).path().equals(path));
            boolean scopeChanged=!old.isEmpty()&&old.get(0).includeExisting()!=includeExisting;
            if(locationChanged&&Boolean.TRUE.equals(jdbc.queryForObject("SELECT manual_due_at IS NOT NULL FROM organizer_directory_watches WHERE id=?",Boolean.class,id)))throw new IllegalArgumentException("本次手动整理正在收集文件，提交完成后可更换目录");
            if(locationChanged||scopeChanged)jdbc.update("DELETE FROM organizer_directory_observations WHERE watch_id=? AND state<>'SUBMITTED'",id);
            UUID targetLibraryId=update.targetLibraryId();
            if(targetLibraryId!=null) {
                var targetDirs=jdbc.queryForList("""
                        SELECT d.storage_node_id, d.root_path, n.is_readonly, n.is_maintaining
                        FROM media_library_directories d
                        JOIN storage_nodes n ON n.id = d.storage_node_id
                        WHERE d.library_id = ? AND d.role = 'MEDIA_FORMAL'
                        ORDER BY d.id ASC LIMIT 1
                        """,targetLibraryId);
                if(targetDirs.isEmpty())throw new IllegalArgumentException("所选目标资源库尚未配置正式存储目录");
                if(update.enabled()&&(Boolean.TRUE.equals(targetDirs.get(0).get("is_readonly"))||Boolean.TRUE.equals(targetDirs.get(0).get("is_maintaining"))))
                    throw new IllegalArgumentException("所选目标资源库的存储连接只读或正在维护");
            }
            if(!jdbc.queryForList("SELECT id FROM organizer_directory_watches WHERE storage_node_id=? AND path=? AND id<>?",UUID.class,node.getId(),path,id).isEmpty())throw new IllegalArgumentException("此目录已有规则，请编辑现有规则");
            jdbc.update("""
                INSERT INTO organizer_directory_watches(id,storage_node_id,path,interval_minutes,enabled,next_scan_at,trigger_mode,daily_time,time_zone,cron_expression,next_check_at,include_existing,target_library_id)
                VALUES(?,?,?,?,?,?,?,?,?,?,NULL,?,?) ON CONFLICT(id) DO UPDATE SET storage_node_id=EXCLUDED.storage_node_id,path=EXCLUDED.path,interval_minutes=EXCLUDED.interval_minutes,enabled=EXCLUDED.enabled,
                next_scan_at=EXCLUDED.next_scan_at,trigger_mode=EXCLUDED.trigger_mode,daily_time=EXCLUDED.daily_time,time_zone=EXCLUDED.time_zone,cron_expression=EXCLUDED.cron_expression,next_check_at=NULL,last_error=NULL,include_existing=EXCLUDED.include_existing,target_library_id=EXCLUDED.target_library_id,initialized=CASE WHEN ? THEN false ELSE organizer_directory_watches.initialized END
                """,id,node.getId(),path,interval,update.enabled(),java.sql.Timestamp.from(nextSchedule(mode,interval,time,zone,cron,Instant.now())),mode.name(),time,zone,cron,includeExisting,targetLibraryId,locationChanged||scopeChanged);
            if(update.enabled()&&mode==Mode.WATCH&&(old.isEmpty()||!old.get(0).initialized()||locationChanged||scopeChanged)){
                for(var file:scan(node,path)){
                    observe(id,file,includeExisting?"WAITING":"BASELINE");
                    if(scopeChanged)jdbc.update("UPDATE organizer_directory_observations SET state=?,stable_since=CURRENT_TIMESTAMP WHERE watch_id=? AND path_hash=? AND state<>'SUBMITTED'",includeExisting?"WAITING":"BASELINE",id,pathHash(node.getId(),file.getRemotePath()));
                }
                jdbc.update("UPDATE organizer_directory_watches SET initialized=true,last_scan_at=CURRENT_TIMESTAMP WHERE id=?",id);
            }
            if(update.enabled()&&mode==Mode.WATCH)jdbc.update("UPDATE organizer_directory_watches SET next_check_at=CURRENT_TIMESTAMP WHERE id=?",id);
            return id;
        });
    }
    public void remove(UUID id){transactions.executeWithoutResult(status->jdbc.update("DELETE FROM organizer_directory_watches WHERE id=?",id));synchronized(nativeWatchLock){events.retain(enabledNativeIds());nativeRetry.remove(id);}}
    private Set<UUID> enabledNativeIds(){return Set.copyOf(jdbc.queryForList("SELECT id FROM organizer_directory_watches WHERE enabled AND trigger_mode='WATCH'",UUID.class));}
    @Scheduled(fixedDelay=1000,initialDelay=5000)
    public void scheduledScan(){if(backgroundEnabled)tick();}
    /** Actual events or due schedules only. Public for deterministic lifecycle tests, not an HTTP polling substitute. */
    public void tick(){
        manual.tick();
        var changed=new HashSet<UUID>();var unavailable=new HashSet<UUID>();
        synchronized(nativeWatchLock){
            var active=enabledNativeIds();events.retain(active);nativeRetry.keySet().retainAll(active);changed.addAll(events.changed());
            for(UUID id:active)try{
                if(nativeRetry.containsKey(id)&&nativeRetry.get(id).isAfter(Instant.now())){unavailable.add(id);continue;}
                var watch=watch(id);
                var node=nodes.findById(watch.storageNodeId()).orElseThrow();var adapter=adapters.getAdapter(node.getProviderType());
                if(!adapter.supportsDirectoryWatch()||Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalStateException();
                if(events.ensure(id,adapter.directoryWatchPath(node,watch.path()))){
                    changed.add(id); // Restart / overflow reconciliation, not steady-state listing.
                    jdbc.update("UPDATE organizer_directory_observations SET stable_since=CURRENT_TIMESTAMP WHERE watch_id=? AND state='WAITING'",id);
                }
                nativeRetry.remove(id);
            }catch(RuntimeException failure){reportFailure(id,"目录监听不可用，请检查连接与目录，或改为定时整理");nativeRetry.put(id,Instant.now().plusSeconds(30));unavailable.add(id);changed.remove(id);}
        }
        var due=jdbc.queryForList("SELECT id FROM organizer_directory_watches WHERE enabled AND ((trigger_mode<>'WATCH' AND next_scan_at<=CURRENT_TIMESTAMP) OR next_check_at<=CURRENT_TIMESTAMP)",UUID.class);
        var ids=new LinkedHashSet<>(due);ids.addAll(changed);ids.removeAll(unavailable);
        for(UUID id:ids)try{scanOnce(id);}catch(RuntimeException failure){reportFailure(id,"扫描或整理启动失败，请检查目录连接及整理设置");}
    }
    public void scanOnce(UUID id){
        if(!inFlightRules.add(id))return;
        try{
            record Snapshot(Watch watch,StorageNode node){}
            var snapshot=transactions.execute(status->{
                var values=jdbc.query(COUNTS+" WHERE w.id=?",(rs,n)->row(rs),id);
                if(values.isEmpty()||!values.get(0).enabled())return null;
                var w=values.get(0);var node=nodes.findById(w.storageNodeId()).orElseThrow();
                if(w.triggerMode()==Mode.WATCH&&!adapters.getAdapter(node.getProviderType()).supportsDirectoryWatch())throw new IllegalArgumentException("此存储不支持目录监听");
                return new Snapshot(w,node);
            });
            if(snapshot==null)return;
            // Perform potentially slow remote directory listing outside any database transaction/row lock.
            var scanned=scan(snapshot.node(),snapshot.watch().path());
            var submission=transactions.execute(status->{
                var connection=jdbc.queryForList("SELECT storage_node_id FROM organizer_directory_watches WHERE id=?",UUID.class,id);
                if(connection.isEmpty())return null;
                nodes.lockResourceConnection(connection.get(0)).orElseThrow(); // Same connection -> rule lock order as save/start.
                var values=jdbc.query(COUNTS+" WHERE w.id=? FOR UPDATE",(rs,n)->row(rs),id);
                if(values.isEmpty()||!values.get(0).enabled())return null;
                var w=values.get(0);
                // If the rule was moved to another node/path while the remote scan was in flight, discard stale listing.
                if(!w.storageNodeId().equals(snapshot.watch().storageNodeId())||!w.path().equals(snapshot.watch().path()))return null;
                var node=nodes.findById(w.storageNodeId()).orElseThrow();
                if(w.triggerMode()==Mode.WATCH&&!adapters.getAdapter(node.getProviderType()).supportsDirectoryWatch())throw new IllegalArgumentException("此存储不支持目录监听");
                var readyFiles=new ArrayList<VfsFile>();boolean waiting=false,incomplete=false;
                var present=new HashSet<String>();for(var file:scanned)present.add(pathHash(node.getId(),file.getRemotePath()));
                for(String missing:jdbc.queryForList("SELECT path_hash FROM organizer_directory_observations WHERE watch_id=? AND state='WAITING'",String.class,id))
                    if(!present.contains(missing))jdbc.update("DELETE FROM organizer_directory_observations WHERE watch_id=? AND path_hash=? AND state='WAITING'",id,missing);
                for(var file:scanned){
                    if(file.getSize()==null||file.getLastModifiedTime()==null||file.getLastModifiedTime()<=0){incomplete=true;continue;}
                    var observed=jdbc.queryForList("SELECT * FROM organizer_directory_observations WHERE watch_id=? AND path_hash=? FOR UPDATE",id,pathHash(node.getId(),file.getRemotePath()));
                    if(observed.isEmpty()){boolean eligible=w.initialized()||w.triggerMode()!=Mode.WATCH||w.includeExisting();observe(id,file,eligible?"WAITING":"BASELINE");waiting|=eligible;continue;}
                    var old=observed.get(0);if(!file.getRemotePath().equals(old.get("path")))throw new IllegalStateException("输入路径身份冲突");
                    if(!"WAITING".equals(old.get("state")))continue;
                    waiting=true;
                    if(file.getSize().longValue()!=((Number)old.get("size_bytes")).longValue()||file.getLastModifiedTime().longValue()!=((Number)old.get("modified_millis")).longValue()){
                        jdbc.update("UPDATE organizer_directory_observations SET size_bytes=?,modified_millis=?,stable_since=CURRENT_TIMESTAMP WHERE watch_id=? AND path_hash=?",file.getSize(),file.getLastModifiedTime(),id,pathHash(node.getId(),file.getRemotePath()));continue;
                    }
                    var since=jdbc.queryForObject("SELECT stable_since FROM organizer_directory_observations WHERE watch_id=? AND path_hash=?",java.sql.Timestamp.class,id,pathHash(node.getId(),file.getRemotePath())).toInstant();
                    if(file.getSize()>0&&since.plusSeconds(10).isBefore(Instant.now()))readyFiles.add(file);
                }
                Instant next=w.nextScanAt();if(!next.isAfter(Instant.now()))next=nextSchedule(w.triggerMode(),w.intervalMinutes(),w.dailyTime(),w.timeZone(),w.cronExpression(),Instant.now());
                jdbc.update("UPDATE organizer_directory_watches SET initialized=true,last_scan_at=CURRENT_TIMESTAMP,next_scan_at=?,next_check_at=?,last_error=? WHERE id=?",java.sql.Timestamp.from(next),waiting?java.sql.Timestamp.from(Instant.now().plusSeconds(10)):null,incomplete?"部分文件缺少稳定性信息，尚未提交":null,id);
                if(readyFiles.isEmpty())return null;
                var trigger=switch(w.triggerMode()){case WATCH->RunTriggerType.WATCH;case DAILY,CRON->RunTriggerType.CRON;case INTERVAL->RunTriggerType.INTERVAL;};
                return batches.submit(id,node,w.path(),List.copyOf(readyFiles),trigger);
            });
            if(submission!=null)executor.dispatch("automatic-organizer",submission.runId(),null,()->executor.executeRun(submission.runId()));
        }catch(RuntimeException failure){
            if(failure instanceof IllegalArgumentException)throw failure;
            reportFailure(id,"部分文件未能创建整理记录，请检查整理设置后重新检查");
        }finally{
            inFlightRules.remove(id);
        }
    }
    public void checkNow(UUID id){if(jdbc.queryForObject("SELECT count(*) FROM organizer_directory_watches WHERE id=? AND enabled",Integer.class,id)!=1)throw new IllegalArgumentException("请先启用这条自动整理规则");scanOnce(id);}
    private void reportFailure(UUID id,String message){
        var found=jdbc.query(COUNTS+" WHERE w.id=?",(rs,n)->row(rs),id);if(found.isEmpty())return;var rule=found.get(0);
        Instant next=rule.nextScanAt().isAfter(Instant.now())?rule.nextScanAt():nextSchedule(rule.triggerMode(),rule.intervalMinutes(),rule.dailyTime(),rule.timeZone(),rule.cronExpression(),Instant.now());
        jdbc.update("UPDATE organizer_directory_watches SET last_error=?,last_scan_at=CURRENT_TIMESTAMP,next_scan_at=?,next_check_at=CURRENT_TIMESTAMP+INTERVAL '30 seconds' WHERE id=?",message,java.sql.Timestamp.from(next),id);
    }
    private List<VfsFile> scan(StorageNode node,String path){if(Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalArgumentException("输入连接正在维护");return scanner.scanFiles(node,path).stream().filter(f->f.getRemotePath()!=null&&catalog.inputFormats().contains(f.getFormat())).toList();}
    private void observe(UUID id,VfsFile file,String state){if(file.getRemotePath()==null)return;jdbc.update("INSERT INTO organizer_directory_observations(watch_id,path_hash,path,size_bytes,modified_millis,state) VALUES(?,?,?,?,?,?) ON CONFLICT DO NOTHING",id,pathHash(file.getStorageNodeId(),file.getRemotePath()),file.getRemotePath(),file.getSize()==null?-1:file.getSize(),file.getLastModifiedTime()==null?-1:file.getLastModifiedTime(),state);}
    static String pathHash(UUID nodeId,String path){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((nodeId+":"+path).getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException failure){throw new IllegalStateException(failure);}}
}
