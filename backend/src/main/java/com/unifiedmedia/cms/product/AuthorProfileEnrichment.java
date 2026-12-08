package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

/** Reuse accepted author facts across works before asking a public source for missing facts. No DB transaction around HTTP. */
@Service @RequiredArgsConstructor
public class AuthorProfileEnrichment {
    private final BookWorkMetadataRepository works;
    private final ObjectMapper json;
    private final Pf4jPluginManager plugins;
    private final MetadataLookupCache cache;
    private final com.unifiedmedia.cms.content.AuthorProfileStore profilesStore;
    private final com.unifiedmedia.cms.plugin.PluginRuntimeGate runtime;

    public BookMetadataPlugin.Result complete(String source,BookMetadataPlugin.Result result,Runnable cancellation) {
        if(result.status()!=BookMetadataPlugin.Status.FOUND||!result.fields().containsKey("authorProfiles"))return result;
        var field=result.fields().get("authorProfiles");
        var profiles=complete(source,field.value(),cancellation);
        var fields=new LinkedHashMap<>(result.fields());
        fields.put("authorProfiles",new FieldValue(profiles,field.confidence(),field.sourceUrl(),field.locked()));
        return new BookMetadataPlugin.Result(result.status(),fields,result.coverUrl(),result.complete(),result.warnings(),result.selection());
    }
    public void completeDraft(String source,AssetDraft asset,MediaDetailDraft detail,Runnable cancellation) {
        if(!(detail instanceof BookDetailDraft book)||book.getExtraData()==null||asset==null||asset.isAutomationLocked()
                ||book.isFieldLocked("authorProfiles"))return;
        var names=asset.getPendingCreators().getOrDefault(CreatorRole.AUTHOR,
                asset.getCurrentCreators().getOrDefault(CreatorRole.AUTHOR,List.of())).stream().map(AuthorProfiles::nameKey).collect(java.util.stream.Collectors.toSet());
        var profiles=complete(source,AuthorProfiles.read(book.getExtraData().get("authorProfiles")).stream()
                .filter(p->names.contains(AuthorProfiles.nameKey(p.get("name")))).toList(),cancellation);
        if(!profiles.isEmpty()) {
            var extra=new LinkedHashMap<String,Object>(book.getExtraData());extra.put("authorProfiles",profiles);book.setExtraData(extra);
        }
    }
    private List<Map<String,String>> complete(String source,Object raw,Runnable cancellation) {return runtime.call(()->completeWithPlugins(source,raw,cancellation));}
    private List<Map<String,String>> completeWithPlugins(String source,Object raw,Runnable cancellation) {
        var profiles=new ArrayList<Map<String,String>>();
        for(var incoming:AuthorProfiles.read(raw)) {
            cancellation.run();
            if(!source.equals(incoming.get("source"))){profiles.add(incoming);continue;}
            Map<String,String> profile=incoming;boolean hasStoredProfile=false;
            String id=incoming.get("sourceId");
            if(id!=null) {
                try {
                    var cached=profilesStore.find(source,id);
                    if(cached.isPresent()&&sameIdentity(incoming,cached.get())){profile=fillMissing(profile,cached.get());hasStoredProfile=true;}
                    if(!hasStoredProfile)for(String saved:works.findSavedAuthorProfiles(source,id)) {
                        var values=AuthorProfiles.read(List.of(json.readValue(saved,Map.class)));
                        if(!values.isEmpty()&&sameIdentity(incoming,values.get(0))) {
                            profile=fillMissing(profile,values.get(0));
                        }
                    }
                }catch(java.util.concurrent.CancellationException cancelled){throw cancelled;}
                catch(Exception unavailable){/* Optional saved facts must not block book scraping. */}
            }
            cancellation.run();
            if(id!=null) {
                boolean lookedUp=false;
                try {
                    var provider=Optional.ofNullable(plugins.captureAuthorProfiles().get(source)).map(com.unifiedmedia.cms.plugin.Pf4jPluginManager.AuthorCapability::provider);
                    String version=provider.map(AuthorProfileProvider::profileVersion).orElse(null);
                    boolean missing=!profile.containsKey("biography")||version!=null&&!version.equals(profile.get("profileVersion"));
                    if(provider.isPresent()&&missing) {
                        var values=runtime.call(()->AuthorProfiles.read(List.of(provider.get().lookupAuthor(incoming.get("name"),id,cache,cancellation))));
                        if(!values.isEmpty()&&sameIdentity(incoming,values.get(0))) {
                            lookedUp=true;
                            var completed=new LinkedHashMap<>(fillMissing(profile,values.get(0)));
                            if(values.get(0).containsKey("profileVersion"))completed.put("profileVersion",values.get(0).get("profileVersion"));
                            profile=Map.copyOf(completed);
                        }
                    }
                    if(lookedUp||!hasStoredProfile)profilesStore.save(profile,false,lookedUp,cancellation);
                }catch(java.util.concurrent.CancellationException cancelled){throw cancelled;}
                catch(RuntimeException unavailable){cancellation.run();}
            }
            cancellation.run();profiles.add(profile);
        }
        return AuthorProfiles.read(profiles);
    }
    private static Map<String,String> fillMissing(Map<String,String> existing,Map<String,String> extra) {
        var result=new LinkedHashMap<>(extra);result.putAll(existing);return Map.copyOf(result);
    }
    private static boolean sameIdentity(Map<String,String> a,Map<String,String> b) {
        return Objects.equals(a.get("source"),b.get("source"))&&Objects.equals(a.get("sourceId"),b.get("sourceId"))
                &&AuthorProfiles.nameKey(a.get("name")).equals(AuthorProfiles.nameKey(b.get("name")));
    }
}
