package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import java.util.*;

/** The shared host boundary for all direct supplement implementations. */
final class BookSupplementAcceptance {
    private BookSupplementAcceptance() {}
    static OrganizerMetadataView view(BookTaskDrafts.State state) {
        var snapshot=BookMetadataResolution.snapshotFinalValues(state.asset(),state.book(),ResolvedMetadata.of(Map.of()));
        var values=new LinkedHashMap<String,Object>();
        for(var field:List.of("title","author","summary","categories","tags","characters","publisher","language")) {
            var value=snapshot.get(field);
            values.put(field,value instanceof Set<?> set?List.copyOf(set):value);
        }
        var locks=new HashSet<String>();
        values.keySet().forEach(key->{if(state.asset().isFieldLocked(key)||state.book().isFieldLocked(key))locks.add(key);});
        if(state.asset().isFieldLocked("creators"))locks.add("author");
        return new OrganizerMetadataView(values,locks,state.asset().isAutomationLocked());
    }
    record Result(BookTaskDrafts.State state,Set<String> fields) {}
    static Result commit(BookTaskDrafts drafts,BookTaskDrafts.State state,OrganizerMetadataView view,
                         EnrichmentResult proposal,String source,Runnable cancellation) {
        cancellation.run();
        var accepted=view.accept(proposal,source);
        if(accepted.fields().isEmpty())return new Result(state,Set.of());
        BookMetadataResolution.resolve(List.of(accepted),state.asset(),state.book(),List.of(),false);
        cancellation.run();
        var committed=drafts.commit(state);
        var actual=BookMetadataResolution.snapshotFinalValues(committed.asset(),committed.book(),ResolvedMetadata.of(Map.of()));
        var fields=new HashSet<String>();
        accepted.fields().forEach((field,value)->{
            if(!committed.asset().isAutomationLocked()&&!committed.asset().isFieldLocked(field)
                    &&!committed.book().isFieldLocked(field)
                    &&!(field.equals("author")&&committed.asset().isFieldLocked("creators"))) {
                Object saved=actual.get(field);
                if(saved instanceof Set<?> set&&value.value() instanceof List<?> list) {
                    if(set.equals(new HashSet<>(list)))fields.add(field);
                } else if(Objects.equals(saved,value.value()))fields.add(field);
            }
        });
        return new Result(committed,Set.copyOf(fields));
    }
}
