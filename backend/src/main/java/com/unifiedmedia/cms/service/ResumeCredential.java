package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.PipelineTaskStatus;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 续跑凭据的生命周期 —— 唯一一处定义"什么算用户已经确认了这次等待"。
 *
 * <p><b>为什么需要凭据</b>：任务停在 {@code PENDING_ARBITRATION} 只是"在等用户"，
 * 并不等于"用户已经决定"。旧实现用 {@code scrapeStatus=ARBITRATION_RESOLVED} 判断，
 * 而进入下一等待阶段（封面待选、必填资料待确认）只改 {@code status} 与
 * {@code waiting.kind}，不清这个"已确认"值，于是新的等待阶段被当成"已裁决待续跑"，
 * 任务被自动反复执行 —— 用户的确认与否反而没起作用。
 *
 * <p><b>生命周期</b>（四个动作，缺一不可）：
 * <ol>
 *   <li>{@link #grant} —— 裁决命令在<b>同一事务</b>内写入：这是唯一的产生入口，
 *       且绑定写入时任务真正所处的等待阶段 {@code waiting.kind}；</li>
 *   <li>{@link #holds} —— 读取：凭据存在、有身份、且等待阶段仍是写入时那一个；</li>
 *   <li>{@link #consume} —— 执行被接管（激活）时消费：同一张凭据不可能被领第二次；</li>
 *   <li>{@link #invalidate} —— 进入下一等待阶段、换输入或结束时失效：
 *       上一阶段的确认带不进下一阶段，用户必须对新的等待重新决定。</li>
 * </ol>
 *
 * <p>凭据的身份是一个随机 id，由授权动作产生，因此"新裁决"不再需要靠
 * 更新时间、尝试号或结果哈希去猜。
 */
public final class ResumeCredential {

    private static final String KEY_ID = "id";
    private static final String KEY_WAITING_KIND = "waitingKind";
    public static final String WAITING_KIND_FAILED_RETRY = "FAILED_RETRY";

    private ResumeCredential() {}

    /** 任务行当前所处的等待阶段（{@code organizationOutcome.waiting.kind}）；没有则空串。 */
    public static String waitingKind(PipelineTask task) {
        if (task == null) return "";
        Object waiting = task.getOrganizationOutcome() == null
                ? null : task.getOrganizationOutcome().get("waiting");
        if (!(waiting instanceof Map<?, ?> map)) return "";
        Object kind = map.get("kind");
        return kind == null ? "" : kind.toString();
    }

    /**
     * 用户提交了"当前等待阶段"的裁决 —— 唯一会产生续跑凭据的入口。
     *
     * @return 是否真的发出了凭据；任务已不在待裁决态时不会发出（也就不会续跑）
     */
    public static boolean grant(PipelineTask task) {
        if (task == null || !PipelineTaskStatus.PENDING_ARBITRATION.name().equals(task.getStatus())) return false;
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put(KEY_ID, UUID.randomUUID().toString());
        credential.put(KEY_WAITING_KIND, waitingKind(task));
        task.setResumeRequest(credential);
        return true;
    }

    /**
     * 同批有其他任务在跑时，用户点击失败任务的重试 —— 发出失败重试排队凭据，
     * 待当前持权任务结束后由 {@link RunResumeHandover#drain} 自动接手一次。
     */
    public static boolean grantRetry(PipelineTask task) {
        if (task == null || !PipelineTaskStatus.FAILED.name().equals(task.getStatus())) return false;
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put(KEY_ID, UUID.randomUUID().toString());
        credential.put(KEY_WAITING_KIND, WAITING_KIND_FAILED_RETRY);
        task.setResumeRequest(credential);
        return true;
    }

    /** 执行接管了这次裁决 —— 当场消费，同一个等待阶段不会被领第二次。 */
    public static void consume(PipelineTask task) {
        if (task != null) task.setResumeRequest(null);
    }

    /** 进入下一等待阶段（或换输入、结束）—— 上一阶段的确认一律失效。 */
    public static void invalidate(PipelineTask task) {
        consume(task);
    }

    /** 凭据是否仍然对得上"现在这个等待阶段"（或失败重试排队）。 */
    public static boolean holds(PipelineTask task) {
        if (task == null) return false;
        Map<String, Object> credential = task.getResumeRequest();
        if (credential == null) return false;
        Object id = credential.get(KEY_ID);
        if (id == null || id.toString().isBlank()) return false;
        if (PipelineTaskStatus.FAILED.name().equals(task.getStatus())) {
            return WAITING_KIND_FAILED_RETRY.equals(credential.get(KEY_WAITING_KIND));
        }
        return Objects.equals(Objects.toString(credential.get(KEY_WAITING_KIND), ""), waitingKind(task));
    }

    /** 凭据身份；没有凭据时为 null。只用于"同一张凭据不重复领取"的日志与去重，不参与状态推断。 */
    public static String idOf(PipelineTask task) {
        Map<String, Object> credential = task == null ? null : task.getResumeRequest();
        Object id = credential == null ? null : credential.get(KEY_ID);
        return id == null || id.toString().isBlank() ? null : id.toString();
    }

    /**
     * 领取校验失败：候选凭据已被消费、失效（阶段前移）或被新一轮裁决替换。
     * 激活事务必须因此整体回退 —— 不改任务状态、不清行上新的合法凭据。
     */
    public static final class StaleResumeCredentialException extends RuntimeException {
        public StaleResumeCredentialException(String message) { super(message); }
    }

    /**
     * 权威领取校验 —— 必须在 Job→Run→Task 锁内、任务改 {@code PENDING} 之前调用：
     * 当前行上的凭据<b>仍有效</b>（阶段相符）且<b>正是候选那一张</b>，才消费并放行；
     * 否则抛 {@link StaleResumeCredentialException}，激活整体回退。
     * 队列预读的快照可能已经过时（控制器即时派发先消费、新裁决替换、阶段前移），
     * 不能只凭快照放行，也不能盲消费行上现在的凭据。
     */
    public static void verifyAndConsume(PipelineTask task, String expectedCredentialId) {
        if (task == null
                || !Objects.equals(idOf(task), expectedCredentialId)
                || !holds(task)) {
            throw new StaleResumeCredentialException("续跑凭据已失效或被替换（候选 "
                    + expectedCredentialId + "，当前行 " + idOf(task) + "）");
        }
        consume(task);
    }
}
