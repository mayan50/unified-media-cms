-- 保证单管理员模式下并发初始化绝不会写入两条 ADMIN 记录
CREATE UNIQUE INDEX IF NOT EXISTS uq_auth_users_single_admin
    ON auth_users (role)
    WHERE role = 'ADMIN';
