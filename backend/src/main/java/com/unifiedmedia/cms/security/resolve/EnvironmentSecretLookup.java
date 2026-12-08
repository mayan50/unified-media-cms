package com.unifiedmedia.cms.security.resolve;

import java.util.Optional;

/**
 * 环境变量密钥查找窄接口（SEC-01B.3）。
 * <p>
 * 生产实现只读取操作系统环境变量（进程启动时注入），不读取 JVM system property、
 * application.yml 任意键、文件、URL、shell 或数据库。测试通过注入 Map/函数实现，
 * 不读取开发者真实环境。
 * <p>
 * 查找大小写精确；变量不存在或值为空一律视为不存在（返回 {@link Optional#empty()}），
 * 由调用方决定 fail closed 语义。
 */
public interface EnvironmentSecretLookup {

    /**
     * 精确查找环境变量。
     *
     * @param variableName 已通过语法校验的变量名
     * @return 存在且非空时返回值；不存在或值为空返回 empty
     */
    Optional<String> find(String variableName);

    /** 变量名语法规则：[A-Za-z_][A-Za-z0-9_]{0,127}，完整匹配。 */
    static boolean isValidName(String name) {
        if (name == null || name.isEmpty() || name.length() > 128) {
            return false;
        }
        char first = name.charAt(0);
        if (!((first >= 'A' && first <= 'Z') || (first >= 'a' && first <= 'z') || first == '_')) {
            return false;
        }
        for (int i = 1; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    /** 生产实现：只读 OS 环境变量（值为 null 或空视为不存在）。 */
    static EnvironmentSecretLookup systemEnvironment() {
        return name -> {
            String v = System.getenv(name);
            return (v == null || v.isEmpty()) ? Optional.empty() : Optional.of(v);
        };
    }
}