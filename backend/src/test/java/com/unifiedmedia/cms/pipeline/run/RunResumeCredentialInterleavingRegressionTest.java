package com.unifiedmedia.cms.pipeline.run;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetAttachment;
import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.entity.PipelineRun;
import com.unifiedmedia.cms.entity.PipelineRunStatus;
import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.entity.Tag;
import com.unifiedmedia.cms.plugin.PluginRuntimeGate;
import com.unifiedmedia.cms.repository.PipelineJobRepository;
import com.unifiedmedia.cms.repository.PipelineRunRepository;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.service.ResumeCredential;
import jakarta.persistence.EntityManager;
import org.hibernate.cfg.Configuration;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 续跑凭据领取端一级缓存交错回归（2026-11-16 复核 P2 的闭环验证）。
 *
 * <p>缺陷：旧实现 activateRunForResume 在 Job 锁前调用 taskRepository.findById，
 * Task 提前水合进本事务持久化上下文；随后 lockById 即使取得行锁，仍返回一级缓存
 * 里的旧实体，锁内 verifyAndConsume 校验的是并发事务提交前的旧 SOURCE/C1。
 * mock 返回新对象不足以复现 —— 必须用<b>真实 Hibernate 持久化上下文</b>。
 *
 * <p>本测试复用归档纯内存探针（data/local-preview/evidence/book-flow-resume-credential-guard-review-20261116/
 * CredentialJpaProbe.java）：真实 Hibernate SessionFactory（H2 PostgreSQL 兼容模式）、
 * 生产 PipelineTask 映射、真实 Spring Data Task 仓库和真实 activateRunForResume；
 * 仅 Run/Job 仓库用 mock 在 Job 锁调用点注入"B 在另一事务提交"的交错。A 事务回滚，
 * 不覆盖 B 的已提交状态，无持久数据库副作用。
 */
class RunResumeCredentialInterleavingRegressionTest {

    private static final UUID JOB_ID = UUID.randomUUID();
    private static final UUID RUN_ID = UUID.randomUUID();

    private static SessionFactory sessionFactory;

    @BeforeAll
    static void boot() {
        var cfg = new Configuration()
                .addAnnotatedClass(PipelineTask.class)
                .addAnnotatedClass(PipelineRun.class)
                .addAnnotatedClass(AssetFile.class)
                .addAnnotatedClass(AssetAttachment.class)
                .addAnnotatedClass(Asset.class)
                .addAnnotatedClass(StorageNode.class)
                .addAnnotatedClass(Tag.class)
                .addAnnotatedClass(Category.class);
        cfg.setProperty("hibernate.connection.url",
                "jdbc:h2:mem:umc_resume_interleaving_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE");
        cfg.setProperty("hibernate.connection.driver_class", "org.h2.Driver");
        cfg.setProperty("hibernate.connection.username", "sa");
        cfg.setProperty("hibernate.connection.password", "");
        cfg.setProperty("hibernate.hbm2ddl.auto", "create");
        cfg.setProperty("hibernate.show_sql", "false");
        sessionFactory = cfg.buildSessionFactory();
    }

    @AfterAll
    static void shutdown() {
        if (sessionFactory != null) sessionFactory.close();
    }

    /** 断言 B 提交后的数据库行状态（新 EntityManager，不经过 A 的持久化上下文）。 */
    private Map<String, Object> committedRow(UUID taskId) {
        try (EntityManager fresh = sessionFactory.createEntityManager()) {
            PipelineTask row = fresh.find(PipelineTask.class, taskId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", row.getStatus());
            out.put("waitingKind", ResumeCredential.waitingKind(row));
            out.put("credential", ResumeCredential.idOf(row));
            return out;
        }
    }

    private PipelineTask seedTask() {
        PipelineTask seed = PipelineTask.builder().jobId(JOB_ID).runId(RUN_ID)
                .status("PENDING_ARBITRATION").filePath("/synthetic/neutral.txt")
                .organizationOutcome(Map.of("waiting", Map.of("kind", "SOURCE"))).build();
        ResumeCredential.grant(seed);
        try (EntityManager em = sessionFactory.createEntityManager()) {
            em.getTransaction().begin();
            em.persist(seed);
            em.getTransaction().commit();
        }
        return seed;
    }

    /** Run 仓库 mock：lockJobForUpdate 处让 B 在另一事务提交 interleave 指定的变更。 */
    private PipelineRunRepository runRepositoryInterleaving(UUID taskId, Runnable interleave) {
        PipelineRunRepository runs = mock(PipelineRunRepository.class);
        PipelineRun run = PipelineRun.builder().id(RUN_ID).jobId(JOB_ID).bookPlan(Map.of())
                .status(PipelineRunStatus.PENDING_ARBITRATION).build();
        when(runs.lockById(RUN_ID)).thenReturn(Optional.of(run));
        when(runs.existsByJobIdAndStatusIn(JOB_ID, PipelineRunStatus.activeStatusNames())).thenReturn(false);
        when(runs.lockJobForUpdate(JOB_ID)).thenAnswer(call -> {
            // A 已进入锁序列；B 在另一事务提交新状态后，A 才继续。
            interleave.run();
            return Optional.of(com.unifiedmedia.cms.entity.PipelineJob.builder().id(JOB_ID).build());
        });
        return runs;
    }

    private PipelineRunService service(PipelineRunRepository runs, PipelineTaskRepository tasks) {
        return new PipelineRunService(runs, mock(PipelineJobRepository.class), tasks,
                List.of(), null, new PluginRuntimeGate());
    }

    @Test
    void consumedCandidateAdvancedToUnconfirmedCoverIsRejectedNotReplayed() {
        PipelineTask seed = seedTask();
        String c1 = ResumeCredential.idOf(seed);
        AtomicReference<PipelineTask> committed = new AtomicReference<>();
        try (EntityManager em = sessionFactory.createEntityManager()) {
            PipelineTaskRepository tasks = new JpaRepositoryFactory(em).getRepository(PipelineTaskRepository.class);
            PipelineRunRepository runs = runRepositoryInterleaving(seed.getId(), () -> {
                try (EntityManager other = sessionFactory.createEntityManager()) {
                    other.getTransaction().begin();
                    PipelineTask newer = other.find(PipelineTask.class, seed.getId());
                    ResumeCredential.invalidate(newer);
                    newer.setOrganizationOutcome(Map.of("waiting", Map.of("kind", "COVER")));
                    committed.set(newer);
                    other.getTransaction().commit();
                }
            });
            PipelineRunService svc = service(runs, tasks);
            em.getTransaction().begin();
            boolean accepted = false;
            try {
                svc.activateRunForResume(seed.getId(), task -> {
                    ResumeCredential.verifyAndConsume(task, c1);
                    task.setStatus("PENDING");
                });
                accepted = true;
            } catch (ResumeCredential.StaleResumeCredentialException expected) {
                // 修复后的正确结果：旧 C1 被拒绝
            } finally {
                em.getTransaction().rollback();
            }
            assertThat(accepted)
                    .as("B 已消费 C1 并进入未确认 COVER：旧候选不得激活（一级缓存陈旧实体不得放行）")
                    .isFalse();
        }
        Map<String, Object> row = committedRow(seed.getId());
        assertThat(row.get("status")).isEqualTo("PENDING_ARBITRATION");
        assertThat(row.get("waitingKind")).isEqualTo("COVER");
        assertThat(row.get("credential")).isNull();
    }

    @Test
    void replacedCandidateIsRejectedAndTheNewCredentialSurvives() {
        PipelineTask seed = seedTask();
        String c1 = ResumeCredential.idOf(seed);
        AtomicReference<String> c2 = new AtomicReference<>();
        try (EntityManager em = sessionFactory.createEntityManager()) {
            PipelineTaskRepository tasks = new JpaRepositoryFactory(em).getRepository(PipelineTaskRepository.class);
            PipelineRunRepository runs = runRepositoryInterleaving(seed.getId(), () -> {
                try (EntityManager other = sessionFactory.createEntityManager()) {
                    other.getTransaction().begin();
                    PipelineTask newer = other.find(PipelineTask.class, seed.getId());
                    ResumeCredential.invalidate(newer);
                    newer.setOrganizationOutcome(Map.of("waiting", Map.of("kind", "COVER")));
                    ResumeCredential.grant(newer);
                    c2.set(ResumeCredential.idOf(newer));
                    other.getTransaction().commit();
                }
            });
            PipelineRunService svc = service(runs, tasks);
            em.getTransaction().begin();
            boolean accepted = false;
            try {
                svc.activateRunForResume(seed.getId(), task -> {
                    ResumeCredential.verifyAndConsume(task, c1);
                    task.setStatus("PENDING");
                });
                accepted = true;
            } catch (ResumeCredential.StaleResumeCredentialException expected) {
                // 修复后的正确结果：旧 C1 被拒绝
            } finally {
                em.getTransaction().rollback();
            }
            assertThat(accepted)
                    .as("B 已把 C1 替换成 COVER 阶段的新 C2：旧候选不得激活")
                    .isFalse();
        }
        // A 回滚后：B 的新凭据原样保留，未被 A 盲消费
        Map<String, Object> row = committedRow(seed.getId());
        assertThat(row.get("waitingKind")).isEqualTo("COVER");
        assertThat(row.get("credential")).isEqualTo(c2.get());
        assertThat(row.get("status")).isEqualTo("PENDING_ARBITRATION");
    }

    @Test
    void theNewCredentialCanStillClaimTheResumeAfterReplacement() {
        PipelineTask seed = seedTask();
        AtomicReference<String> c2 = new AtomicReference<>();
        // B 先在独立事务完成 C1→C2 替换（不与 A 交错，验证修复不破坏正常领取）
        try (EntityManager other = sessionFactory.createEntityManager()) {
            other.getTransaction().begin();
            PipelineTask newer = other.find(PipelineTask.class, seed.getId());
            ResumeCredential.invalidate(newer);
            newer.setOrganizationOutcome(Map.of("waiting", Map.of("kind", "COVER")));
            ResumeCredential.grant(newer);
            c2.set(ResumeCredential.idOf(newer));
            other.getTransaction().commit();
        }
        try (EntityManager em = sessionFactory.createEntityManager()) {
            PipelineTaskRepository tasks = new JpaRepositoryFactory(em).getRepository(PipelineTaskRepository.class);
            PipelineRunRepository runs = runRepositoryInterleaving(seed.getId(), () -> { /* 无交错 */ });
            PipelineRunService svc = service(runs, tasks);
            em.getTransaction().begin();
            boolean accepted = false;
            String checkedKind = null;
            try {
                svc.activateRunForResume(seed.getId(), task -> {
                    ResumeCredential.verifyAndConsume(task, c2.get());
                    task.setStatus("PENDING");
                });
                checkedKind = ResumeCredential.waitingKind(tasks.findById(seed.getId()).orElseThrow());
                accepted = true;
            } finally {
                em.getTransaction().rollback(); // 只观察状态转换，不落库
            }
            assertThat(accepted).as("新 C2 必须仍能接上一次（正常领取不被修复破坏）").isTrue();
            assertThat(checkedKind).isEqualTo("COVER");
        }
    }
}
