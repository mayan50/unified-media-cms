package com.unifiedmedia.cms.security.validation;

import com.unifiedmedia.cms.security.store.ManagedSecretStoreException;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** V72 removes obsolete executable configuration. Never reload retired plugins to interpret it.
 * Current credentials continue to be authenticated and audited by the secret store and
 * CredentialPersistenceStartupValidator. This guard fails closed if an old writer restores a plan.
 */
@Component
public final class RetiredExecutionConfigurationGuard implements ApplicationRunner, Ordered {
    private final JdbcTemplate jdbc;
    public RetiredExecutionConfigurationGuard(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE+300; }
    @Override public void run(ApplicationArguments args) {
        Long retained;
        try {
            retained=jdbc.queryForObject("""
                    SELECT (SELECT count(*) FROM templates WHERE graph_definition <> '{}'::jsonb)
                         + (SELECT count(*) FROM pipeline_jobs WHERE graph_definition IS NOT NULL)
                         + (SELECT count(*) FROM pipeline_runs WHERE graph_definition_snapshot IS NOT NULL
                            OR compiled_plan_snapshot IS NOT NULL)
                    """,Long.class);
        } catch (org.springframework.dao.DataAccessException failure) {
            throw new ManagedSecretStoreException("无法检查退役执行配置，请检查数据库迁移与连接");
        }
        if(retained==null || retained!=0)
            throw new ManagedSecretStoreException("检测到退役执行配置，请检查数据库迁移及是否仍有旧版本写入");
    }
}
