package com.unifiedmedia.cms.library.text;

import com.unifiedmedia.cms.entity.CollectionGroup;
import com.unifiedmedia.cms.library.service.CollectionMetadataService;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.CollectionGroupRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;

/** Optional ordinary-import observer; never changes ownership, original bytes or reading choice. */
@Service @RequiredArgsConstructor @Slf4j
public class AutomaticTextComparison {
    private final CollectionGroupRepository groups;
    private final AssetFileRepository files;
    private final TextVariantService variants;
    private final CollectionMetadataService metadata;
    private final EntityManager em;
    private final TransactionTemplate transactions;

    private enum ReportUpdate { STALE, ALREADY_SYNCED, COMPARISON_ONLY, FULL_SYNC }

    /** False means the original import may succeed but its run must retain an explicit comparison warning. */
    public boolean analyze(UUID groupId) {
        long started = System.nanoTime();
        String state="FAILED";boolean success=false;int expectedRevision=-1;boolean reportApplied=false;
        try {
            var initial=groups.findById(groupId).orElseThrow();
            int revision=initial.getMetadataRevision();
            expectedRevision=revision;
            if(initial.getVersionTraits().containsKey("fragment")) {
                state="SKIPPED_FRAGMENT";
                var update=apply(groupId,revision,Map.of("state",state,"items",List.of(),"omittedCandidateCount",0,
                        "message","分段属于同一正文的不同部分，不按重复副本比较。"));
                reportApplied=update!=ReportUpdate.STALE;
                if(!reportApplied){state="STALE";return false;}
                success=sync(groupId,revision,update);
                if(!success)state="SYNC_PENDING";return success;
            }
            var available=variants.candidates(groupId);
            var byGroup=new LinkedHashMap<UUID,List<TextVariantService.Candidate>>();
            for(var candidate:available)byGroup.computeIfAbsent(candidate.groupId(),key->new ArrayList<>()).add(candidate);
            var ordinary=new ArrayList<TextVariantService.Candidate>();
            for(var members:byGroup.values()) {
                var originals=members.stream().filter(this::ordinaryFile).toList();
                ordinary.addAll(originals.isEmpty()?members:originals);
            }
            var own=ordinary.stream().filter(c->c.groupId().equals(groupId)).findFirst();
            if(own.isEmpty()){state="SKIPPED_NO_ORIGINAL_TXT";success=true;return true;}
            var peers=ordinary.stream().filter(c->!c.groupId().equals(groupId))
                    .filter(c->groups.findById(c.groupId()).map(g->!g.getVersionTraits().containsKey("fragment")).orElse(false)).toList();
            var items=new ArrayList<Map<String,Object>>();int failures=0;
            for(var peer:peers.stream().limit(8).toList()) {
                var item=new LinkedHashMap<String,Object>();
                item.put("leftName",safeName(own.get().name()));item.put("leftSha256",Objects.toString(own.get().sha256(),""));
                item.put("rightName",safeName(peer.name()));item.put("rightSha256",Objects.toString(peer.sha256(),""));
                item.put("identityConfirmed",peer.identityConfirmed());
                try {
                    var evidence=variants.compare(groupId,new TextVariantService.Request(own.get().fileId(),peer.fileId())).evidence();
                    item.put("relation",evidence.kind());item.put("leftCharacters",evidence.leftCharacters());item.put("rightCharacters",evidence.rightCharacters());
                    item.put("leftAdLines",evidence.leftAdLines());item.put("rightAdLines",evidence.rightAdLines());
                    item.put("forwardOverlap",evidence.forwardOverlap());item.put("reverseOverlap",evidence.reverseOverlap());
                    item.put("leftExcerpt",evidence.leftExcerpt());item.put("rightExcerpt",evidence.rightExcerpt());
                    item.put("recommendation",evidence.recommendation());item.put("explanation",evidence.explanation());
                } catch(RuntimeException failure) {
                    failures++;item.put("relation","UNAVAILABLE");item.put("explanation","正文尚不能核验，可能内容变化、体积超限或存储暂不可读；原件保留，可显式重新比较。");
                }
                items.add(item);
            }
            state=items.isEmpty()?"NO_COMPARABLE":failures==0?"READY":failures==items.size()?"FAILED":"PARTIAL";
            var report=Map.<String,Object>of("state",state,"items",List.copyOf(items),"omittedCandidateCount",Math.max(0,peers.size()-8));
            var update=apply(groupId,revision,report);
            reportApplied=update!=ReportUpdate.STALE;
            if(!reportApplied){state="STALE";return false;}
            boolean synced=sync(groupId,revision,update);
            success=failures==0&&synced;if(!synced)state="SYNC_PENDING";
            return success;
        } catch(RuntimeException failure) {
            if(reportApplied)state="SYNC_PENDING";
            // Preserve an explicit failed observation when preparation failed, without overwriting a newer edit.
            if(!reportApplied&&expectedRevision>=0)try {
                var update = apply(groupId,expectedRevision,Map.of("state","FAILED","items",List.of(),"omittedCandidateCount",0,
                        "message","自动正文比较暂不可用；原件保留，可在版本详情显式重新比较。"));
                if (update != ReportUpdate.STALE) sync(groupId,expectedRevision,update);
            }catch(RuntimeException unavailable){ /* original job still receives false and retains the warning */ }
            return false;
        } finally {
            log.info("[TextComparison] group={} state={} success={} elapsedMs={}",
                    groupId, state, success, (System.nanoTime()-started)/1_000_000);
        }
    }

    private boolean sync(UUID groupId, int previousRevision, ReportUpdate update) {
        if (update == ReportUpdate.ALREADY_SYNCED) return true;
        var result = update == ReportUpdate.COMPARISON_ONLY
                ? metadata.syncTextComparisonManifest(groupId, previousRevision + 1)
                : metadata.syncManifest(groupId);
        return "SYNCED".equals(result.get("syncState"));
    }

    private ReportUpdate apply(UUID groupId,int revision,Map<String,Object> report) {
        return transactions.execute(status->{
            var current=em.find(CollectionGroup.class,groupId,LockModeType.PESSIMISTIC_WRITE);
            if(current==null)return ReportUpdate.STALE;
            em.refresh(current,LockModeType.PESSIMISTIC_WRITE);
            if(current.getMetadataRevision()!=revision)return ReportUpdate.STALE;
            boolean previouslySynced = "SYNCED".equals(current.getSyncState());
            if (report.equals(current.getVersionTraits().get("textComparison")))
                return previouslySynced ? ReportUpdate.ALREADY_SYNCED : ReportUpdate.FULL_SYNC;
            var traits=new LinkedHashMap<>(current.getVersionTraits());traits.put("textComparison",report);
            current.setVersionTraits(traits);current.setMetadataRevision(revision+1);current.setSyncState("PENDING_SYNC");groups.saveAndFlush(current);
            return previouslySynced ? ReportUpdate.COMPARISON_ONLY : ReportUpdate.FULL_SYNC;
        });
    }
    private boolean ordinaryFile(TextVariantService.Candidate candidate) {
        return files.findById(candidate.fileId()).map(file->!"ASSEMBLED_TEXT".equals(file.getMediaDetails().get("assetRole"))).orElse(false);
    }
    private static String safeName(String name) {
        String value=Objects.toString(name,"").replace('\\','/');int slash=value.lastIndexOf('/');return value.substring(slash+1);
    }
}
