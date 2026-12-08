package com.unifiedmedia.cms.security.resolve;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SEC-01B.3 B 组：EnvironmentSecretLookup 名称校验与查找语义。
 * 注入 Map 实现，不读取开发者真实系统环境。
 */
class EnvironmentSecretLookupTest {

    private static EnvironmentSecretLookup lookup(Map<String, String> env) {
        return name -> {
            String v = env.get(name);
            return (v == null || v.isEmpty()) ? Optional.empty() : Optional.of(v);
        };
    }

    @Test
    @DisplayName("合法名称解析成功")
    void validNameResolves() {
        Map<String, String> env = Map.of("JJWXC_COOKIE", "fixture-value");
        assertEquals(Optional.of("fixture-value"), lookup(env).find("JJWXC_COOKIE"));
    }

    @Test
    @DisplayName("名称大小写精确（不自动转大写）")
    void caseExact() {
        Map<String, String> env = Map.of("JJWXC_COOKIE", "fixture-value");
        assertTrue(lookup(env).find("jjwxc_cookie").isEmpty());
        assertTrue(lookup(env).find("Jjwxc_Cookie").isEmpty());
    }

    @Test
    @DisplayName("不存在变量失败（empty）")
    void missingVariableEmpty() {
        assertTrue(lookup(Map.of()).find("MISSING_VAR").isEmpty());
    }

    @Test
    @DisplayName("空值失败（empty）")
    void emptyValueEmpty() {
        Map<String, String> env = new HashMap<>();
        env.put("EMPTY_VAR", "");
        assertTrue(lookup(env).find("EMPTY_VAR").isEmpty());
    }

    @Test
    @DisplayName("非法首字符失败")
    void invalidFirstChar() {
        assertFalse(EnvironmentSecretLookup.isValidName("1BAD"));
        assertFalse(EnvironmentSecretLookup.isValidName("-BAD"));
    }

    @Test
    @DisplayName("包含点/横线/斜线/空格/冒号失败")
    void invalidSeparators() {
        assertFalse(EnvironmentSecretLookup.isValidName("A.B"));
        assertFalse(EnvironmentSecretLookup.isValidName("A-B"));
        assertFalse(EnvironmentSecretLookup.isValidName("A/B"));
        assertFalse(EnvironmentSecretLookup.isValidName("A B"));
        assertFalse(EnvironmentSecretLookup.isValidName("A:B"));
    }

    @Test
    @DisplayName("包含控制字符失败")
    void controlCharsRejected() {
        assertFalse(EnvironmentSecretLookup.isValidName("A\nB"));
        assertFalse(EnvironmentSecretLookup.isValidName("A\u0000B"));
    }

    @Test
    @DisplayName("超长失败（>128）")
    void tooLongRejected() {
        assertTrue(EnvironmentSecretLookup.isValidName("A".repeat(128)));
        assertFalse(EnvironmentSecretLookup.isValidName("A".repeat(129)));
        assertFalse(EnvironmentSecretLookup.isValidName(""));
    }

    @Test
    @DisplayName("解析失败语义：不存在/空值都收敛为不存在（由 Resolver fail closed）")
    void missingSemantics() {
        // Resolver 层把 empty 转为固定异常；lookup 层只负责区分存在/不存在
        Map<String, String> env = new HashMap<>();
        env.put("EMPTY_VAR", "");
        assertTrue(lookup(env).find("EMPTY_VAR").isEmpty());
        assertTrue(lookup(env).find("GONE_VAR").isEmpty());
    }

    @Test
    @DisplayName("注入实现不读取真实系统环境")
    void injectedImplOnly() {
        // 使用一个不可能在真实环境中配置精确值的名称，确认只查注入 Map
        Map<String, String> env = Map.of("ZZ_FAKE_ONLY_VAR", "fixture");
        assertEquals(Optional.of("fixture"), lookup(env).find("ZZ_FAKE_ONLY_VAR"));
        assertTrue(lookup(Map.of()).find("ZZ_FAKE_ONLY_VAR").isEmpty());
    }
}