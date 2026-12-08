package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import com.unifiedmedia.cms.pipeline.storage.StorageProviderRegistry;
import com.unifiedmedia.cms.plugin.PluginRuntimeGate;
import com.unifiedmedia.cms.storage.spi.*;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;

class StorageLoginServiceTest {
    @Test void deletingNodeInvalidatesOnlyTheSelectedConnectionsPendingTickets() {
        UUID first=UUID.randomUUID(),second=UUID.randomUUID();
        var a=service.start("LOGIN_TEST","cookie",new char[0],first);
        var b=service.start("LOGIN_TEST","cookie",new char[0],second);
        service.cancelForNode(first);
        assertThatThrownBy(()->service.poll(a.id())).isInstanceOf(IllegalArgumentException.class);
        assertThat(service.poll(b.id()).id()).isEqualTo(b.id());
    }
    final AtomicReference<Instant> now=new AtomicReference<>(Instant.parse("2026-10-28T00:00:00Z"));
    final Clock clock=new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return now.get();}};
    final StorageProviderRegistry providers=new StorageProviderRegistry();final AtomicInteger polls=new AtomicInteger(),closed=new AtomicInteger();
    final StorageProviderPlugin plugin=new StorageProviderPlugin(){
        public StorageProviderDefinition definition(){return new StorageProviderDefinition("LOGIN_TEST","测试登录","mdi-cloud-outline",new PluginConfigurationSpec(List.of(ConfigFieldDef.text("accountId","账号",""),ConfigFieldDef.secret("cookie","Cookie")),Set.of("accountId","cookie")),Set.of("accountId"),Set.of(StorageProviderDefinition.Capability.LIST,StorageProviderDefinition.Capability.READ),new StorageLoginDefinition(Set.of("qr","cookie"),Set.of("accountId","cookie")));}
        public StorageAdapter createAdapter(StoragePluginServices services){throw new UnsupportedOperationException();}
        public StorageLoginFlow beginLogin(String method,char[] input){return new StorageLoginFlow(){
            public Snapshot poll(){polls.incrementAndGet();return new Snapshot(method.equals("cookie")?State.AUTHORIZED:State.WAITING,"12345",!method.equals("cookie"));}
            public byte[] qrImage(){return new byte[]{1,2,3};}
            public Credentials credentials(){return new Credentials(Map.of("accountId","12345"),Map.of("cookie","fixture-session-secret".toCharArray()));}
            public void close(){closed.incrementAndGet();}
        };}
    };
    StorageLoginService service;
    @BeforeEach void init(){providers.replaceAll(List.of(new StorageProviderRegistry.Extension("login-test","1",plugin,plugin.definition())));service=new StorageLoginService(providers,new PluginRuntimeGate(),clock);}
    @AfterEach void cleanup(){service.close();}
    @Test void incompleteLoginSelectionFailsBeforeCallingProviderAndWipesInput(){
        char[] input="fixture-cookie".toCharArray();assertThatThrownBy(()->service.start(null,"qr",input,null)).isInstanceOf(IllegalArgumentException.class);assertThat(input).containsOnly('\0');
        assertThatThrownBy(()->service.start("LOGIN_TEST",null,new char[0],null)).isInstanceOf(IllegalArgumentException.class);assertThat(polls.get()).isZero();
    }
    @Test void authorizedTicketKeepsCredentialServerSideAndIsSingleUse()throws Exception{
        char[] input="fixture-cookie".toCharArray();var view=service.start("LOGIN_TEST","cookie",input,null);
        assertThat(input).containsOnly('\0');assertThat(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(view)).doesNotContain("fixture-session-secret","$secretRef");
        var result=service.save(view.id(),"LOGIN_TEST",null,Map.of("accountId","spoofed"),Map.of(),(ordinary,updates)->{assertThat(ordinary).containsEntry("accountId","12345");assertThat(updates.get("cookie").value()).isEqualTo("fixture-session-secret");return "saved";});
        assertThat(result).isEqualTo("saved");assertThatThrownBy(()->service.save(view.id(),"LOGIN_TEST",null,Map.of(),Map.of(),(a,b)->"again")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void failedPersistenceCanRetryButCannotSaveIntoAnotherConnection(){
        UUID node=UUID.randomUUID();var view=service.start("LOGIN_TEST","cookie",new char[0],node);
        assertThatThrownBy(()->service.save(view.id(),"LOGIN_TEST",UUID.randomUUID(),Map.of(),Map.of(),(a,b)->"wrong")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->service.save(view.id(),"LOGIN_TEST",node,Map.of(),Map.of(),(a,b)->{throw new IllegalStateException("save failed");})).isInstanceOf(IllegalStateException.class);
        String retried=service.save(view.id(),"LOGIN_TEST",node,Map.of(),Map.of(),(a,b)->"retry");assertThat(retried).isEqualTo("retry");
    }
    @Test void expirationAndCancellationClosePendingCredentials(){
        var view=service.start("LOGIN_TEST","cookie",new char[0],null);now.set(now.get().plusSeconds(181));service.expire();assertThatThrownBy(()->service.poll(view.id())).isInstanceOf(IllegalArgumentException.class);assertThat(closed.get()).isEqualTo(1);
        var other=service.start("LOGIN_TEST","cookie",new char[0],null);service.cancel(other.id());service.cancel(other.id());assertThatThrownBy(()->service.poll(other.id())).isInstanceOf(IllegalArgumentException.class);assertThat(closed.get()).isEqualTo(2);
    }
    @Test void repeatedPollingIsCoalescedAndReloadInvalidatesTicket(){
        var view=service.start("LOGIN_TEST","qr",new char[0],null);assertThat(polls.get()).isEqualTo(1);service.poll(view.id());service.poll(view.id());assertThat(polls.get()).isEqualTo(1);
        now.set(now.get().plusSeconds(3));service.poll(view.id());assertThat(polls.get()).isEqualTo(2);providers.replaceAll(List.of());assertThatThrownBy(()->service.poll(view.id())).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void pendingQrCannotBeSavedAndStartsHaveBoundedRate(){
        var view=service.start("LOGIN_TEST","qr",new char[0],null);assertThatThrownBy(()->service.save(view.id(),"LOGIN_TEST",null,Map.of(),Map.of(),(a,b)->"wrong")).isInstanceOf(IllegalArgumentException.class);
        for(int i=0;i<5;i++)service.start("LOGIN_TEST","qr",new char[0],null);
        assertThatThrownBy(()->service.start("LOGIN_TEST","qr",new char[0],null)).isInstanceOf(StorageProviderException.class);
    }
}
