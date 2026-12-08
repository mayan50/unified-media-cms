-- 续跑凭据：用户提交"当前等待阶段"的裁决时写入，执行接管时消费，进入下一等待阶段时失效。
-- 只由裁决命令写入（grant），因此"有凭据"等价于"本次等待已被用户确认且尚未被接管"。
ALTER TABLE pipeline_tasks ADD COLUMN resume_request jsonb;
