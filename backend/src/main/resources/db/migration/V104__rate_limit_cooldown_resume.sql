-- 远端存储（如 115）明确限流后的持久化冷却与自动续跑登记。
-- 仅在明确限流（RATE_LIMITED）时记录恢复时点、受影响账号范围与已完成阶段，
-- 重启后仍可按账号隔离等待并在到期后自动从原任务续跑；超时/鉴权/403拒绝不写此表。
CREATE TABLE IF NOT EXISTS rate_limit_cooldown_resumes (
    id UUID PRIMARY KEY,
    task_id UUID NOT NULL REFERENCES pipeline_tasks(id) ON DELETE CASCADE,
    run_id UUID NOT NULL REFERENCES pipeline_runs(id) ON DELETE CASCADE,
    account_scope VARCHAR(160) NOT NULL,
    resume_after TIMESTAMP NOT NULL,
    completed_stage VARCHAR(64) NOT NULL,
    reason TEXT,
    status VARCHAR(24) NOT NULL DEFAULT 'WAITING',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_rate_limit_cooldown_waiting_task
    ON rate_limit_cooldown_resumes(task_id) WHERE status = 'WAITING';

CREATE INDEX IF NOT EXISTS idx_rate_limit_cooldown_due
    ON rate_limit_cooldown_resumes(status, resume_after);

CREATE INDEX IF NOT EXISTS idx_rate_limit_cooldown_account
    ON rate_limit_cooldown_resumes(account_scope, status, resume_after);
