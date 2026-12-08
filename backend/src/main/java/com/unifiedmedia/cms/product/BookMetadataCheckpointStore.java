package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.security.EncryptedSecret;
import com.unifiedmedia.cms.security.SecretCipher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Durable, authenticated source outcomes. Source URLs never enter a public task JSON column. */
@Service
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class BookMetadataCheckpointStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final SecretCipher cipher;

    public BookMetadataCheckpointStore(JdbcTemplate jdbc, ObjectMapper json, SecretCipher cipher) {
        this.jdbc = jdbc; this.json = json; this.cipher = cipher;
    }

    public record Envelope(BookMetadataLookupPlan lookup, BookMetadataStage.Checkpoint checkpoint, Map<String,Integer> attempts) {
        public Envelope { attempts = Map.copyOf(attempts); }
        @Override public String toString() { return "MetadataRecoveryEnvelope"; }
    }

    public BookMetadataStage.Checkpoint loadOrCreate(BookMetadataStage.RecoveryScope scope, BookMetadataLookupPlan lookup) {
        requireFingerprint(scope, lookup);
        lockInput(scope);
        var existing = read(scope);
        if (existing != null) {
            validate(existing, scope, lookup);
            return existing.checkpoint();
        }
        var checkpoint = new BookMetadataStage.Checkpoint(scope, List.of());
        write(scope, new Envelope(lookup, checkpoint, Map.of()), true);
        return checkpoint;
    }

    /** Resume reads the original effective inputs, not today's settings or filename inference. */
    public Envelope load(BookMetadataStage.RecoveryScope scope) {
        lockInput(scope);
        var existing = read(scope);
        if (existing == null) throw new IllegalStateException("资料恢复记录不存在，不能重新发起查询");
        validate(existing, scope, existing.lookup());
        return existing;
    }

    /** A manual choice continues the query it resolved, even if a reader fix changes later inference. */
    public Optional<Envelope> decisionResume(BookMetadataStage.RecoveryScope current) {
        lockInput(current);
        var pointer = jdbc.queryForObject("SELECT organization_outcome->'metadataRecovery'->>'inputHash', "
                        + "organization_outcome->'metadataRecovery'->>'configurationHash' FROM pipeline_tasks WHERE id=?",
                (row, index) -> new String[]{row.getString(1), row.getString(2)}, current.taskId());
        if (pointer != null && current.inputHash().equals(pointer[0]) && pointer[1] != null)
            return Optional.of(load(new BookMetadataStage.RecoveryScope(current.runId(), current.taskId(), current.inputHash(), pointer[1])));
        // Older decisions committed the source result but did not save its query pointer.
        // Recover only a unique checkpoint consistent with every completed manual choice.
        // Internet choices have their own durable result and resume boundary. They
        // cannot identify a metadata-plugin query or require such a query to exist.
        var decisions=jdbc.query("SELECT source_id,status FROM pipeline_source_arbitrations WHERE task_id=? AND run_id=? AND source_id<>? AND input_retired=false AND status IN ('RESOLVED','SKIPPED')",
                (row,index)->Map.entry(row.getString(1),row.getString(2)),current.taskId(),current.runId(),OrganizerInternetService.REVIEW_SOURCE);
        if(decisions.isEmpty())return Optional.empty();
        var hashes=jdbc.queryForList("SELECT configuration_hash FROM organizer_metadata_checkpoints WHERE task_id=? AND input_hash=?",
                String.class,current.taskId(),current.inputHash());
        var matches=new ArrayList<Envelope>();
        for(String hash:hashes) {
            var scope=new BookMetadataStage.RecoveryScope(current.runId(),current.taskId(),current.inputHash(),hash);
            var envelope=read(scope);validate(envelope,scope,envelope.lookup());
            if(decisions.stream().allMatch(decision->envelope.checkpoint().sources().stream().anyMatch(source->
                    source.source().sourceId().equals(decision.getKey())&&source.result().status()==
                    ("RESOLVED".equals(decision.getValue())?BookMetadataPlugin.Status.FOUND:BookMetadataPlugin.Status.NOT_FOUND))))
                matches.add(envelope);
        }
        if(matches.size()!=1)throw new IllegalStateException("已完成的来源选择无法唯一对应原查询，请重新处理此文件");
        var saved=matches.get(0);
        jdbc.update("UPDATE pipeline_tasks SET organization_outcome=jsonb_set(COALESCE(organization_outcome,'{}'::jsonb),'{metadataRecovery}',jsonb_build_object('inputHash',?::text,'configurationHash',?::text)) WHERE id=?",
                current.inputHash(),saved.checkpoint().scope().configurationHash(),current.taskId());
        return Optional.of(saved);
    }

    /** Only a committed adoption for this input and frozen lookup can complete source matching. */
    public Set<String> manuallyAdoptedSources(BookMetadataStage.RecoveryScope scope) {
        return Set.copyOf(jdbc.queryForList("""
                SELECT DISTINCT decision.source_id
                FROM pipeline_source_arbitrations decision
                JOIN pipeline_tasks task ON task.id = decision.task_id
                WHERE decision.task_id = ? AND decision.run_id = ? AND decision.status = 'RESOLVED'
                  AND decision.input_retired = false AND decision.source_id <> ?
                  AND task.organization_outcome->'metadataRecovery'->>'inputHash' = ?
                  AND task.organization_outcome->'metadataRecovery'->>'configurationHash' = ?
                """, String.class, scope.taskId(), scope.runId(), OrganizerInternetService.REVIEW_SOURCE,
                scope.inputHash(), scope.configurationHash()));
    }

    /** Adopt a host-validated selection into the frozen lookup, without re-querying that source. */
    @Transactional(propagation = Propagation.REQUIRED)
    public void resolveSelection(BookMetadataStage.RecoveryScope scope,String sourceId,BookMetadataPlugin.Result selected) {
        Objects.requireNonNull(selected);
        if(selected.status()!=BookMetadataPlugin.Status.FOUND&&selected.status()!=BookMetadataPlugin.Status.NOT_FOUND)
            throw new IllegalArgumentException("请选择已有资料或跳过此来源");
        String status=lockInput(scope);
        // A failed sibling makes the batch FAILED while this file still awaits a decision.
        boolean pendingInFailedRun="FAILED".equals(status) && "PENDING_ARBITRATION".equals(
                jdbc.queryForObject("SELECT status FROM pipeline_tasks WHERE id=?",String.class,scope.taskId()));
        if(!Set.of("RUNNING","PENDING_ARBITRATION").contains(status) && !pendingInFailedRun)
            throw new IllegalStateException("当前运行不能采用资料选择");
        var envelope=read(scope);
        if(envelope==null)throw new IllegalStateException("待选资料记录不存在");
        validate(envelope,scope,envelope.lookup());
        var saved=new ArrayList<>(envelope.checkpoint().sources());
        if(saved.isEmpty())throw new IllegalStateException("当前没有待选来源");
        int targetIndex = -1;
        for (int i = saved.size() - 1; i >= 0; i--) {
            if (saved.get(i).source().sourceId().equals(sourceId)) {
                targetIndex = i;
                break;
            }
        }
        if(targetIndex < 0)throw new IllegalStateException("选择不属于当前资料来源");
        var previous=saved.get(targetIndex);
        if(previous.result().status()!=BookMetadataPlugin.Status.NEEDS_SELECTION) {
            if(json.valueToTree(previous.result()).equals(json.valueToTree(selected)))return;
            throw new IllegalStateException("此资料选择已结束，不能覆盖");
        }
        saved.set(targetIndex,new BookMetadataStage.RecordedSource(previous.source(),selected));
        write(scope,new Envelope(envelope.lookup(),new BookMetadataStage.Checkpoint(scope,saved),envelope.attempts()),false);
    }

    /** Joins the decision transaction: adopted manual drafts and query completion cannot diverge. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeDecision(com.unifiedmedia.cms.entity.PipelineTask task,String sourceId,boolean adopted,boolean skipAll) {
        var hashes=jdbc.queryForList("SELECT configuration_hash FROM organizer_metadata_checkpoints WHERE task_id=? AND input_hash=?",
                String.class,task.getId(),task.getInputContentHash());
        var pending=new ArrayList<BookMetadataStage.RecoveryScope>();
        for(String hash:hashes) {
            var candidate=new BookMetadataStage.RecoveryScope(task.getRunId(),task.getId(),task.getInputContentHash(),hash);
            var envelope=read(candidate);
            validate(envelope,candidate,envelope.lookup());
            var sources=envelope.checkpoint().sources();
            if(sources.stream().anyMatch(item->item.source().sourceId().equals(sourceId)
                    && (item.result().status()==BookMetadataPlugin.Status.NEEDS_SELECTION
                        || (adopted && item.result().status()==BookMetadataPlugin.Status.FOUND)))) {
                pending.add(candidate);
            }
        }
        // A retry may change extracted query identity. Completed older queries are history,
        // not competing choices; multiple pending queries must still be rejected.
        if(pending.size()!=1)throw new IllegalStateException("待选资料的冻结查询不存在或不唯一");
        var scope=pending.get(0);
        // Values and accepted cover are already written by the same manual-decision transaction.
        // Do not manufacture another automatic patch or fetch its remote cover a second time.
        var envelope=read(scope);
        var saved=new ArrayList<>(envelope.checkpoint().sources());
        boolean updated = false;
        for (int i = 0; i < saved.size(); i++) {
            var item = saved.get(i);
            if (item.source().sourceId().equals(sourceId) && item.result().status() == BookMetadataPlugin.Status.NEEDS_SELECTION) {
                saved.set(i, new BookMetadataStage.RecordedSource(item.source(),
                        new BookMetadataPlugin.Result(adopted ? BookMetadataPlugin.Status.FOUND : BookMetadataPlugin.Status.NOT_FOUND,
                                Map.of(), null, adopted, List.of(), null)));
                updated = true;
            } else if ((adopted || skipAll) && (item.result().status() == BookMetadataPlugin.Status.NEEDS_SELECTION
                    || (adopted && item.result().status() == BookMetadataPlugin.Status.FOUND))) {
                // 人工已采用或跳过全部：收口同轮其他待选/竞争来源，避免恢复时重复挂起或覆盖已选结果。
                saved.set(i, new BookMetadataStage.RecordedSource(item.source(),
                        new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND,
                                Map.of(), null, false, List.of(), null)));
                updated = true;
            }
        }
        if (skipAll || adopted) {
            for (int i = saved.size(); i < envelope.lookup().queries().size(); i++) {
                saved.add(new BookMetadataStage.RecordedSource(envelope.lookup().queries().get(i).source(),
                        new BookMetadataPlugin.Result(BookMetadataPlugin.Status.NOT_FOUND, Map.of(), null, false, List.of(), null)));
                updated = true;
            }
        }
        if (updated) {
            write(scope, new Envelope(envelope.lookup(), new BookMetadataStage.Checkpoint(scope, saved), envelope.attempts()), false);
        }
        var outcome = new LinkedHashMap<String,Object>(task.getOrganizationOutcome() == null ? Map.of() : task.getOrganizationOutcome());
        outcome.put("metadataRecovery", Map.of("inputHash", scope.inputHash(), "configurationHash", scope.configurationHash()));
        task.setOrganizationOutcome(outcome);
    }

    public void record(BookMetadataStage.RecoveryScope scope, BookMetadataLookupPlan lookup,
                       BookMetadataStage.SourcePlan source, BookMetadataPlugin.Result result) {
        Objects.requireNonNull(result);
        requireFingerprint(scope, lookup);
        var plan = lookup.sources();
        lockInput(scope);
        var envelope = read(scope);
        if (envelope == null) throw new IllegalStateException("资料恢复记录尚未初始化");
        validate(envelope, scope, lookup);
        var saved = envelope.checkpoint().sources();
        int index = plan.sources().indexOf(source);
        if (index < 0 || index > saved.size()) throw new IllegalStateException("资料结果不符合冻结来源顺序");
        if (index < saved.size()) {
            if (!json.valueToTree(saved.get(index).result()).equals(json.valueToTree(result)))
                throw new IllegalStateException("已记录的资料结果不能被重试覆盖");
            return;
        }
        if (!saved.isEmpty() && saved.get(saved.size()-1).result().status() == BookMetadataPlugin.Status.ERROR
                && !saved.get(saved.size()-1).source().continueOnFailure())
            throw new IllegalStateException("资料查询已按失败策略停止");
        var next = new ArrayList<>(saved);
        next.add(new BookMetadataStage.RecordedSource(source, result));
        write(scope, new Envelope(lookup, new BookMetadataStage.Checkpoint(scope, next), envelope.attempts()), false);
    }

    /** Short independent transaction; a crash may consume a call, never replenish its budget. */
    public boolean reserveAttempt(BookMetadataStage.RecoveryScope scope, BookMetadataLookupPlan lookup,
                                  BookMetadataStage.SourcePlan source) {
        requireFingerprint(scope, lookup);
        lockInput(scope);
        var envelope = read(scope);
        if (envelope == null) throw new IllegalStateException("资料恢复记录尚未初始化");
        validate(envelope, scope, lookup);
        var saved = envelope.checkpoint().sources();
        var sources = lookup.sources().sources();
        if (saved.size() >= sources.size() || !sources.get(saved.size()).equals(source))
            throw new IllegalStateException("来源调用不符合冻结顺序");
        if (!saved.isEmpty()) {
            var previous = saved.get(saved.size()-1);
            if (previous.result().status() == BookMetadataPlugin.Status.ERROR && !previous.source().continueOnFailure())
                throw new IllegalStateException("前一来源尚未允许继续");
        }
        int used = envelope.attempts().getOrDefault(source.sourceId(), 0);
        if (used >= source.maxAttempts()) return false;
        var attempts = new LinkedHashMap<>(envelope.attempts());
        attempts.put(source.sourceId(), used+1);
        write(scope, new Envelope(lookup, envelope.checkpoint(), attempts), false);
        return true;
    }

    private String lockInput(BookMetadataStage.RecoveryScope scope) {
        // All fixed task writes follow run -> task. This also serializes cancellation and selection.
        var runs=jdbc.queryForList("SELECT status FROM pipeline_runs WHERE id=? FOR UPDATE",scope.runId());
        if(runs.size()!=1)throw new IllegalStateException("资料恢复所属运行不存在");
        var rows = jdbc.query("SELECT run_id,input_content_hash FROM pipeline_tasks WHERE id=? FOR UPDATE",
                (rs, row) -> Map.entry(rs.getObject("run_id", UUID.class), Objects.toString(rs.getString("input_content_hash"), "")), scope.taskId());
        if (rows.size() != 1 || !scope.runId().equals(rows.get(0).getKey()) || !scope.inputHash().equals(rows.get(0).getValue()))
            throw new IllegalStateException("资料恢复记录与任务文件身份不一致");
        return Objects.toString(runs.get(0).get("status"));
    }

    private Envelope read(BookMetadataStage.RecoveryScope scope) {
        var encrypted = jdbc.query("SELECT key_version,nonce,ciphertext FROM organizer_metadata_checkpoints WHERE task_id=? AND input_hash=? AND configuration_hash=?",
                (rs, row) -> new EncryptedSecret(EncryptedSecret.ALGORITHM_AES_256_GCM,
                        rs.getInt(1), rs.getBytes(2), rs.getBytes(3)), scope.taskId(), scope.inputHash(), scope.configurationHash());
        if (encrypted.isEmpty()) return null;
        byte[] bytes = cipher.decrypt(encrypted.get(0), aad(scope));
        try { return json.readValue(bytes, Envelope.class); }
        catch (Exception failure) { throw new IllegalStateException("资料恢复记录无法读取"); }
        finally { Arrays.fill(bytes, (byte)0); }
    }

    private void write(BookMetadataStage.RecoveryScope scope, Envelope value, boolean insert) {
        byte[] bytes;
        try { bytes = json.writeValueAsBytes(value); }
        catch (Exception failure) { throw new IllegalStateException("资料恢复结果无法编码"); }
        EncryptedSecret encrypted;
        try { encrypted = cipher.encrypt(bytes, aad(scope)); }
        finally { Arrays.fill(bytes, (byte)0); }
        if (insert) jdbc.update("INSERT INTO organizer_metadata_checkpoints(task_id,input_hash,configuration_hash,key_version,nonce,ciphertext) VALUES(?,?,?,?,?,?)",
                scope.taskId(), scope.inputHash(), scope.configurationHash(), encrypted.getKeyVersion(), encrypted.getNonce(), encrypted.getCiphertext());
        else if (jdbc.update("UPDATE organizer_metadata_checkpoints SET key_version=?,nonce=?,ciphertext=? WHERE task_id=? AND input_hash=? AND configuration_hash=?",
                encrypted.getKeyVersion(), encrypted.getNonce(), encrypted.getCiphertext(), scope.taskId(), scope.inputHash(), scope.configurationHash()) != 1)
            throw new IllegalStateException("资料恢复记录已变化");
    }

    private static void validate(Envelope envelope, BookMetadataStage.RecoveryScope scope, BookMetadataLookupPlan lookup) {
        requireFingerprint(scope, lookup);
        if (!scope.equals(envelope.checkpoint().scope()) || !lookup.equals(envelope.lookup()))
            throw new IllegalStateException("资料恢复配置或插件版本不一致");
    }

    private static void requireFingerprint(BookMetadataStage.RecoveryScope scope, BookMetadataLookupPlan lookup) {
        if (!lookup.fingerprint().equals(scope.configurationHash()))
            throw new IllegalStateException("资料恢复配置或插件版本不一致");
    }

    private static byte[] aad(BookMetadataStage.RecoveryScope scope) {
        return ("organizer-metadata:v1:" + scope.runId() + ":" + scope.taskId() + ":" + scope.inputHash()
                + ":" + scope.configurationHash()).getBytes(StandardCharsets.UTF_8);
    }
}
