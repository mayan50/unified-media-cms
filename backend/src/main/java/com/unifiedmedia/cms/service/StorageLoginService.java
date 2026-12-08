package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry;
import com.unifiedmedia.cms.plugin.PluginRuntimeGate;
import com.unifiedmedia.cms.security.resolve.SecretFieldUpdate;
import com.unifiedmedia.cms.security.resolve.SecretUpdateAction;
import com.unifiedmedia.cms.storage.spi.*;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;
import java.util.function.BiFunction;
import static com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.*;

/** Bounded ephemeral login sessions. No credentials are returned, serialized, logged or written to disk here. */
@Service
public class StorageLoginService {
    public record View(UUID id,StorageLoginFlow.State state,String account,boolean qrAvailable,Instant expiresAt){}
    private static final Duration LIFE=Duration.ofMinutes(3),POLL=Duration.ofSeconds(2);
    private final StorageProviderRegistry providers;
    private final PluginRuntimeGate gate;
    private final Clock clock;
    private final Map<UUID,Session> sessions=new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String,Deque<Instant>> starts=new HashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger active=new java.util.concurrent.atomic.AtomicInteger();
    @org.springframework.beans.factory.annotation.Autowired
    public StorageLoginService(StorageProviderRegistry providers,PluginRuntimeGate gate){this(providers,gate,Clock.systemUTC());}
    StorageLoginService(StorageProviderRegistry providers,PluginRuntimeGate gate,Clock clock){this.providers=providers;this.gate=gate;this.clock=clock;}
    private static final class Session {
        final UUID id=UUID.randomUUID();final UUID node;final StorageProviderRegistry.Extension owner;final Instant expires;
        final StorageLoginFlow flow;StorageLoginFlow.Snapshot snapshot;Instant polled=Instant.MIN;boolean consumed;
        Session(UUID node,StorageProviderRegistry.Extension owner,Instant expires,StorageLoginFlow flow){this.node=node;this.owner=owner;this.expires=expires;this.flow=flow;}
    }
    public View start(String type,String method,char[] input,UUID node){
        try{return gate.call(()->{
            if(type==null||!type.matches("[A-Z][A-Z0-9_]{1,49}")||method==null||!Set.of("qr","cookie").contains(method))throw new IllegalArgumentException("请选择存储和登录方式");
            var owner=providers.capture().get(type);
            if(owner==null||owner.definition().login()==null||!owner.definition().login().methods().contains(method))throw new IllegalArgumentException("该存储不支持此登录方式");
            sweep();synchronized(starts){
                if(active.get()>=16)throw new StorageProviderException(RATE_LIMITED);
                var times=starts.computeIfAbsent(type,k->new ArrayDeque<>());var now=clock.instant();
                while(!times.isEmpty()&&times.peekFirst().isBefore(now.minusSeconds(60)))times.removeFirst();
                if(times.size()>=6)throw new StorageProviderException(RATE_LIMITED);times.addLast(now);active.incrementAndGet();
            }
            StorageLoginFlow flow=null;
            try{
                flow=safe(()->owner.plugin().beginLogin(method,input));
                var s=new Session(node,owner,clock.instant().plus(LIFE),flow);
                s.snapshot=safe(flow::poll);s.polled=clock.instant();sessions.put(s.id,s);return view(s);
            }catch(RuntimeException e){active.decrementAndGet();if(flow!=null)flow.close();throw e;}
        });}finally{Arrays.fill(input,'\0');}
    }
    public View poll(UUID id){return gate.call(()->{
        var s=find(id);synchronized(s){check(s);
            if(s.snapshot.state()==StorageLoginFlow.State.WAITING||s.snapshot.state()==StorageLoginFlow.State.SCANNED){
                if(!clock.instant().isBefore(s.polled.plus(POLL))){s.snapshot=safe(s.flow::poll);s.polled=clock.instant();}
            }
            return view(s);
        }
    });}
    public byte[] image(UUID id){return gate.call(()->{var s=find(id);synchronized(s){check(s);if(!s.snapshot.qrAvailable())throw new StorageProviderException(NOT_FOUND);var bytes=safe(s.flow::qrImage);if(bytes==null||bytes.length>512*1024)throw new StorageProviderException(INVALID_RESPONSE);return bytes;}});}
    public void cancel(UUID id){gate.call(()->{Session s=sessions.remove(id);if(s!=null){active.decrementAndGet();synchronized(s){s.consumed=true;s.flow.close();}}return null;});}
    public void cancelForNode(UUID node) {
        for (var session : sessions.values()) {
            if (Objects.equals(session.node, node)) cancel(session.id);
        }
    }
    /** The callback performs the existing transactional storage save; failed saves leave the ticket retryable. */
    public <T>T save(UUID ticket,String type,UUID node,Map<String,Object> ordinary,Map<String,SecretFieldUpdate> updates,
                      BiFunction<Map<String,Object>,Map<String,SecretFieldUpdate>,T> save){
        return gate.call(()->{
            var s=find(ticket);synchronized(s){check(s);
                if(!s.owner.definition().type().equals(type)||!Objects.equals(s.node,node)||s.snapshot.state()!=StorageLoginFlow.State.AUTHORIZED)throw new IllegalArgumentException("登录尚未完成或与当前连接不符");
                try(var result=safe(s.flow::credentials)){
                    var spec=s.owner.definition();
                    if(!spec.login().managedFields().containsAll(result.ordinary().keySet())||!spec.login().managedFields().containsAll(result.sensitive().keySet()))throw new StorageProviderException(INVALID_RESPONSE);
                    var sensitive=spec.configuration().fields().stream().filter(f->f.sensitive()).map(f->f.key()).collect(java.util.stream.Collectors.toSet());
                    if(result.ordinary().keySet().stream().anyMatch(sensitive::contains)||!sensitive.containsAll(result.sensitive().keySet()))throw new StorageProviderException(INVALID_RESPONSE);
                    var values=new LinkedHashMap<String,Object>(ordinary==null?Map.of():ordinary);values.putAll(result.ordinary());
                    var secrets=new LinkedHashMap<String,SecretFieldUpdate>(updates==null?Map.of():updates);
                    result.sensitive().forEach((key,value)->secrets.put(key,new SecretFieldUpdate(SecretUpdateAction.REPLACE,new String(value))));
                    T saved=save.apply(values,secrets);s.consumed=true;s.flow.close();if(sessions.remove(ticket,s))active.decrementAndGet();return saved;
                }
            }
        });
    }
    private Session find(UUID id){sweep();var s=sessions.get(id);if(s==null)throw new IllegalArgumentException("登录已过期，请重新登录");return s;}
    private void check(Session s){if(s.consumed||!clock.instant().isBefore(s.expires)||providers.capture().get(s.owner.definition().type())!=s.owner)throw new IllegalArgumentException("登录已过期或插件已更新，请重新登录");}
    private View view(Session s){return new View(s.id,s.snapshot.state(),s.snapshot.account(),s.snapshot.qrAvailable(),s.expires);}
    private void sweep(){var now=clock.instant();for(var s:sessions.values())if(!now.isBefore(s.expires))synchronized(s){if(sessions.remove(s.id,s)){active.decrementAndGet();s.consumed=true;s.flow.close();}}}
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=30000)
    public void expire(){gate.call(()->{sweep();return null;});}
    private static <T>T safe(java.util.function.Supplier<T> operation){try{return operation.get();}catch(StorageProviderException e){throw e;}catch(RuntimeException failure){throw new StorageProviderException(UNAVAILABLE);}}
    @PreDestroy public void close(){sessions.values().forEach(s->{synchronized(s){if(sessions.remove(s.id,s)){active.decrementAndGet();s.consumed=true;s.flow.close();}}});}
}
