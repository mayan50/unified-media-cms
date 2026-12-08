package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.unifiedmedia.cms.organizer.spi.BookSupplementPlugin;
import com.unifiedmedia.cms.security.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Durable at-most-once reservation for optional extensions; uncertain calls are never silently repeated. */
@Service
@Transactional(propagation=Propagation.REQUIRES_NEW)
public class BookSupplementCheckpointStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final SecretCipher cipher;
    public BookSupplementCheckpointStore(JdbcTemplate jdbc,ObjectMapper json,SecretCipher cipher) {
        this.jdbc=jdbc;this.json=json;this.cipher=cipher;
    }
    public record Reservation(UUID callId,BookSupplementPlugin.Result completed) {
        public Reservation { Objects.requireNonNull(callId); }
        @Override public String toString() { return "SupplementReservation"; }
    }
    private record Envelope(UUID runId,UUID taskId,String inputHash,String extensionId,String configurationHash,
                            UUID callId,BookSupplementPlugin.Result result) {}

    public Reservation reserve(BookTaskDrafts.State task,BookSupplementConfiguration.Plan plan) {
        lock(task,true);
        String hash=fingerprint(plan);
        var rows=jdbc.queryForList("SELECT configuration_hash,call_id,state,key_version,nonce,ciphertext FROM organizer_supplement_checkpoints WHERE task_id=? AND input_hash=? AND extension_id=?",
                task.taskId(),task.inputHash(),plan.extensionId());
        if(!rows.isEmpty()) {
            var row=rows.get(0);
            if(!hash.equals(row.get("configuration_hash")))throw new IllegalStateException("资料补充配置已变化，不能重新调用本次插件");
            if(!"COMPLETED".equals(row.get("state")))
                throw new BookSupplementFailure("此前资料补充未完成，为避免重复消耗，本次未再次调用");
            UUID call=(UUID)row.get("call_id");
            var encrypted=new EncryptedSecret(EncryptedSecret.ALGORITHM_AES_256_GCM,((Number)row.get("key_version")).intValue(),
                    (byte[])row.get("nonce"),(byte[])row.get("ciphertext"));
            byte[] bytes=cipher.decrypt(encrypted,aad(task,plan,hash,call));
            try {
                var value=json.readValue(bytes,Envelope.class);
                if(!task.runId().equals(value.runId())||!task.taskId().equals(value.taskId())||!task.inputHash().equals(value.inputHash())
                        ||!plan.extensionId().equals(value.extensionId())||!hash.equals(value.configurationHash())||!call.equals(value.callId()))
                    throw new IllegalStateException("资料补充结果归属不一致");
                return new Reservation(call,Objects.requireNonNull(value.result()));
            } catch(java.io.IOException invalid) { throw new IllegalStateException("资料补充结果无法读取，未再次调用"); }
            finally { Arrays.fill(bytes,(byte)0); }
        }
        UUID call=UUID.randomUUID();
        // Fail before a potentially paid call when its response cannot be protected.
        cipher.encrypt(new byte[]{1},aad(task,plan,hash,call));
        jdbc.update("INSERT INTO organizer_supplement_checkpoints(task_id,input_hash,extension_id,configuration_hash,call_id,state) VALUES(?,?,?,?,?,'IN_FLIGHT')",
                task.taskId(),task.inputHash(),plan.extensionId(),hash,call);
        return new Reservation(call,null);
    }

    /** Preserve an already obtained response even if cancellation arrived before adoption. */
    public void complete(BookTaskDrafts.State task,BookSupplementConfiguration.Plan plan,Reservation reservation,
                         BookSupplementPlugin.Result result) {
        Objects.requireNonNull(result);lock(task,false);
        String hash=fingerprint(plan);byte[] bytes;
        try { bytes=json.writeValueAsBytes(new Envelope(task.runId(),task.taskId(),task.inputHash(),plan.extensionId(),hash,reservation.callId(),result)); }
        catch(Exception invalid) { throw new IllegalStateException("资料补充结果无法保存"); }
        EncryptedSecret encrypted;
        try { encrypted=cipher.encrypt(bytes,aad(task,plan,hash,reservation.callId())); }
        finally { Arrays.fill(bytes,(byte)0); }
        int written=jdbc.update("UPDATE organizer_supplement_checkpoints SET state='COMPLETED',key_version=?,nonce=?,ciphertext=? WHERE task_id=? AND input_hash=? AND extension_id=? AND configuration_hash=? AND call_id=? AND state='IN_FLIGHT'",
                encrypted.getKeyVersion(),encrypted.getNonce(),encrypted.getCiphertext(),task.taskId(),task.inputHash(),plan.extensionId(),hash,reservation.callId());
        if(written!=1)throw new IllegalStateException("资料补充调用已结束或不属于本次结果");
    }

    public void failed(BookTaskDrafts.State task,BookSupplementConfiguration.Plan plan,Reservation reservation) {
        lock(task,false);
        if(jdbc.update("UPDATE organizer_supplement_checkpoints SET state='FAILED' WHERE task_id=? AND input_hash=? AND extension_id=? AND configuration_hash=? AND call_id=? AND state='IN_FLIGHT'",
                task.taskId(),task.inputHash(),plan.extensionId(),fingerprint(plan),reservation.callId())!=1)
            throw new IllegalStateException("资料补充调用已结束或归属已变化");
    }
    private void lock(BookTaskDrafts.State task,boolean starting) {
        var runs=jdbc.queryForList("SELECT status FROM pipeline_runs WHERE id=? FOR UPDATE",task.runId());
        if(runs.size()!=1)throw new IllegalStateException("资料补充所属运行不存在");
        String status=Objects.toString(runs.get(0).get("status"));
        if(starting&&(status.equals("CANCELLING")||status.equals("CANCELLED")))
            throw new com.unifiedmedia.cms.pipeline.run.PipelineCancellationException(task.runId(),
                    com.unifiedmedia.cms.entity.PipelineRunStatus.valueOf(status),"运行已请求取消");
        if(starting&&!status.equals("RUNNING"))throw new IllegalStateException("运行不允许开始资料补充");
        var rows=jdbc.queryForList("SELECT run_id,input_content_hash FROM pipeline_tasks WHERE id=? FOR UPDATE",task.taskId());
        if(rows.size()!=1||!task.runId().equals(rows.get(0).get("run_id"))||!task.inputHash().equals(rows.get(0).get("input_content_hash")))
            throw new IllegalStateException("资料补充与本次输入不一致");
    }
    private String fingerprint(BookSupplementConfiguration.Plan plan) {
        try {
            var fields=new TreeMap<String,Object>();
            fields.put("extension",plan.extensionId());fields.put("plugin",plan.settings().pluginId());
            fields.put("version",plan.settings().version());fields.put("configuration",plan.settings().configurationId());
            fields.put("values",plan.settings().values());fields.put("requirements",plan.requirements().stream().map(Enum::name).sorted().toList());
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                    json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(fields)));
        } catch(Exception invalid) { throw new IllegalArgumentException("资料补充配置无法冻结"); }
    }
    private static byte[] aad(BookTaskDrafts.State task,BookSupplementConfiguration.Plan plan,String hash,UUID call) {
        return ("book-supplement:v1:"+task.runId()+":"+task.taskId()+":"+task.inputHash()+":"+plan.extensionId()+":"+hash+":"+call)
                .getBytes(StandardCharsets.UTF_8);
    }
}
