package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookMetadataLookupPlanTest {
    @Test void arbitraryDeclaredSettingsAndMultipleCredentialsAreFrozenAndLeasedPerCall() throws Exception {
        var references=Map.<String,Map<String,Object>>of("token",Map.of("$secretRef","managed:"+UUID.randomUUID()),
                "tenant",Map.of("$secretRef","managed:"+UUID.randomUUID()));
        var original=new BookMetadataLookupPlan(List.of(new BookMetadataLookupPlan.Query(source,"作品",null,null,null,0,
                Map.of("endpoint","https://fixture.invalid","locale","zh","flags",List.of("a","b")),references)));
        var mapper=new ObjectMapper();
        var restored=mapper.readValue(mapper.writeValueAsBytes(original),BookMetadataLookupPlan.class);
        assertEquals(original.fingerprint(),restored.fingerprint());
        var secrets=new ArrayList<com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret>();
        var resources=new BookMetadataLookupPlan.Resources(MetadataLookupCache.none(),reference->{
            var secret=mock(com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret.class);
            when(secret.copyBytes()).thenReturn(new byte[]{1,2,3});secrets.add(secret);return secret;
        });
        var input=restored.input("a",resources,()->{});
        assertTrue(secrets.isEmpty());
        byte[] borrowed;
        try(var configuration=input.configuration().get()) {
            assertEquals("https://fixture.invalid",configuration.values().get("endpoint"));
            borrowed=configuration.secret("tenant");assertArrayEquals(new byte[]{1,2,3},borrowed);
            assertEquals(2,secrets.size());secrets.forEach(secret->verify(secret).close());
        }
        assertArrayEquals(new byte[3],borrowed);
        try(var configuration=input.configuration().get()) { assertArrayEquals(new byte[]{1,2,3},configuration.secret("tenant")); }
        assertEquals(4,secrets.size());
        var changed=new BookMetadataLookupPlan(List.of(new BookMetadataLookupPlan.Query(source,"作品",null,null,null,0,
                Map.of("endpoint","https://other.invalid","locale","zh","flags",List.of("a","b")),references)));
        assertNotEquals(original.fingerprint(),changed.fingerprint());
    }

    @Test void cancellationBeforeConfigurationLeaseDoesNotReadAnySecret() {
        var plan=new BookMetadataLookupPlan(List.of(new BookMetadataLookupPlan.Query(source,"作品",null,null,null,0,
                Map.of(),Map.of("token",Map.of("$secretRef","managed:"+UUID.randomUUID())))));
        var resources=new BookMetadataLookupPlan.Resources(MetadataLookupCache.none(),reference->{fail("No secret read after cancellation");return null;});
        var input=plan.input("a",resources,()->{throw new java.util.concurrent.CancellationException();});
        assertThrows(java.util.concurrent.CancellationException.class,()->input.configuration().get());
    }

    private final BookMetadataStage.SourcePlan source = new BookMetadataStage.SourcePlan("a", "plugin-a", "1");
    private BookMetadataLookupPlan lookup(String title, String author, String isbn, String id) {
        return new BookMetadataLookupPlan(List.of(new BookMetadataLookupPlan.Query(source,title,author,isbn,id,0,Map.of())));
    }

    @Test void serializationPreservesFrozenInputsAndFingerprint() throws Exception {
        var original = lookup("作品", "作者", "9780000000000", "42");
        var mapper = new ObjectMapper();
        var restored = mapper.readValue(mapper.writeValueAsBytes(original), BookMetadataLookupPlan.class);
        assertEquals(original, restored);
        assertEquals(original.fingerprint(), restored.fingerprint());
    }
    @Test void credentialReferenceAndPriorityAreFrozenAndBindRecoveryIdentity() throws Exception {
        var reference=new HashMap<String,Object>(Map.of("$secretRef","managed:"+UUID.randomUUID()));
        var plan=new BookMetadataLookupPlan(List.of(new BookMetadataLookupPlan.Query(source,"作品",null,null,null,4,reference)));
        var expected=Map.copyOf(reference);reference.clear();
        var mapper=new ObjectMapper();
        var restored=mapper.readValue(mapper.writeValueAsBytes(plan),BookMetadataLookupPlan.class);
        assertEquals(plan,restored);assertEquals(plan.fingerprint(),restored.fingerprint());
        var seen=new ArrayList<Map<String,Object>>();
        var lease=mock(com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret.class);
        var resources=new BookMetadataLookupPlan.Resources(MetadataLookupCache.none(),ref->{seen.add(ref);return lease;});
        var input=restored.input("a",resources,()->{});
        assertTrue(seen.isEmpty()); // No credential resolution until the source borrows it.
        assertSame(lease,input.credential().get());assertEquals(List.of(expected),seen);
        assertNotEquals(plan.fingerprint(),new BookMetadataLookupPlan(List.of(
                new BookMetadataLookupPlan.Query(source,"作品",null,null,null,5,expected))).fingerprint());
        assertNotEquals(plan.fingerprint(),new BookMetadataLookupPlan(List.of(
                new BookMetadataLookupPlan.Query(source,"作品",null,null,null,4,Map.of("$secretRef","managed:"+UUID.randomUUID())))).fingerprint());
        assertThrows(UnsupportedOperationException.class,()->restored.queries().get(0).credentials().get("cookie").clear());
        assertFalse(restored.toString().contains("managed:"));
        assertThrows(IllegalArgumentException.class,()->new BookMetadataLookupPlan.Query(source,"作品",null,null,null,0,Map.of("cookie","plaintext")));
    }

    @Test void anonymousSourceNeverConsultsCurrentCredentials() {
        var resources=new BookMetadataLookupPlan.Resources(MetadataLookupCache.none(),ref->{fail("anonymous must stay anonymous");return null;});
        assertNull(lookup("作品",null,null,null).input("a",resources,()->{}).credential().get());
    }

    @Test void everyEffectiveInputAndPluginIdentityAffectsFingerprint() {
        var original = lookup("作品", "作者", "isbn", "id");
        var changed = new ArrayList<>(List.of(lookup("另一本", "作者", "isbn", "id"),
                lookup("作品", "另一位", "isbn", "id"), lookup("作品", "作者", "other", "id"),
                lookup("作品", "作者", "isbn", "other")));
        for (var replacement : List.of(new BookMetadataStage.SourcePlan("b","plugin-a","1"),
                new BookMetadataStage.SourcePlan("a","plugin-b","1"),new BookMetadataStage.SourcePlan("a","plugin-a","2"))) {
            changed.add(new BookMetadataLookupPlan(List.of(new BookMetadataLookupPlan.Query(replacement,"作品","作者","isbn","id",0,Map.of()))));
        }
        for (var other : changed) assertNotEquals(original.fingerprint(), other.fingerprint());
        assertNotEquals(lookup("ab","c",null,null).fingerprint(), lookup("a","bc",null,null).fingerprint());
        assertNotEquals(lookup("作品",null,null,null).fingerprint(), lookup("作品","",null,null).fingerprint());
    }

    @Test void sourceOrderIsFrozenAndDefensive() {
        var a = lookup("作品",null,null,null).queries().get(0);
        var b = new BookMetadataLookupPlan.Query(new BookMetadataStage.SourcePlan("b","b","1"),"作品",null,null,null,0,Map.of());
        var mutable = new ArrayList<>(List.of(a,b));
        var frozen = new BookMetadataLookupPlan(mutable); mutable.clear();
        assertEquals(2, frozen.queries().size());
        assertNotEquals(frozen.fingerprint(), new BookMetadataLookupPlan(List.of(b,a)).fingerprint());
        assertThrows(IllegalArgumentException.class, () -> new BookMetadataLookupPlan(List.of(a,a)));
    }

    @Test void runtimeServicesCannotChangeQueryOrCancellation() {
        var frozen = lookup("作品","作者","isbn","id");
        Runnable cancel = () -> {};
        var resources = new BookMetadataLookupPlan.Resources(MetadataLookupCache.none(), reference -> null);
        var input = frozen.input("a", resources, cancel);
        assertEquals("作品",input.title()); assertEquals("作者",input.author());
        assertEquals("isbn",input.isbn()); assertEquals("id",input.externalId());
        assertSame(cancel,input.cancellationCheckpoint());
        assertThrows(IllegalArgumentException.class, () -> frozen.input("b",resources,cancel));
        assertFalse(frozen.toString().contains("作品"));
        assertFalse(frozen.queries().get(0).toString().contains("作者"));
    }

    @Test void mismatchedFingerprintFailsBeforePersistenceOrPluginAccess() {
        var stage=mock(BookMetadataStage.class); var store=mock(BookMetadataCheckpointStore.class);
        var recovery=new BookMetadataRecovery(stage,store,MetadataLookupCache.none(),ref->{throw new AssertionError("must not lease credentials");});
        var original=lookup("作品",null,null,null);
        var scope=original.scope(UUID.randomUUID(),UUID.randomUUID(),"a".repeat(64));
        assertThrows(IllegalArgumentException.class,()->recovery.execute(lookup("另一本",null,null,null),scope,()->{}));
        verifyNoInteractions(stage,store);
    }

    @Test void resumeWithoutStoredConfigurationNeverStartsNewLookup() {
        var stage=mock(BookMetadataStage.class); var store=mock(BookMetadataCheckpointStore.class);
        var recovery=new BookMetadataRecovery(stage,store,MetadataLookupCache.none(),ref->{throw new AssertionError("must not lease credentials");});
        var scope=lookup("作品",null,null,null).scope(UUID.randomUUID(),UUID.randomUUID(),"a".repeat(64));
        when(store.load(scope)).thenThrow(new IllegalStateException("missing frozen lookup"));
        assertThrows(IllegalStateException.class,()->recovery.resume(scope,()->{}));
        verify(store).load(scope); verifyNoMoreInteractions(store); verifyNoInteractions(stage);
    }

    @Test void cancelledResumeDoesNotReadOrInitializeConfiguration() {
        var stage=mock(BookMetadataStage.class); var store=mock(BookMetadataCheckpointStore.class);
        var recovery=new BookMetadataRecovery(stage,store,MetadataLookupCache.none(),ref->{throw new AssertionError("must not lease credentials");});
        var scope=lookup("作品",null,null,null).scope(UUID.randomUUID(),UUID.randomUUID(),"a".repeat(64));
        assertThrows(java.util.concurrent.CancellationException.class,()->recovery.resume(scope,
                ()->{throw new java.util.concurrent.CancellationException();}));
        verifyNoInteractions(store,stage);
    }
}
