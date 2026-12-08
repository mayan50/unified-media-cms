package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SEC-01A.1：ConfigFieldDef canonical 不变量与 secret 工厂契约。
 */
class ConfigFieldDefTest {

    // ==================== secret 工厂不变量 ====================

    @Test
    @DisplayName("secret factory 得到正确不变量")
    void secretFactoryInvariants() {
        ConfigFieldDef f = ConfigFieldDef.secret("cookie", "Cookie");
        assertEquals("secret", f.type());
        assertTrue(f.sensitive());
        assertNull(f.defaultValue());
    }

    @Test
    @DisplayName("secret 默认值为 null")
    void secretDefaultIsNull() {
        assertNull(ConfigFieldDef.secret("cookie", "Cookie").defaultValue());
    }

    @Test
    @DisplayName("canonical constructor 拒绝 secret+sensitive=false")
    void rejectsSecretWithoutSensitive() {
        assertThrows(IllegalArgumentException.class,
                () -> new ConfigFieldDef("cookie", "Cookie", "secret", null, null, null, false));
    }

    @Test
    @DisplayName("canonical constructor 拒绝 sensitive=true+普通 type")
    void rejectsSensitiveWithPlainType() {
        assertThrows(IllegalArgumentException.class,
                () -> new ConfigFieldDef("cookie", "Cookie", "text", null, null, null, true));
    }

    @Test
    @DisplayName("canonical constructor 拒绝任何非 null secret default")
    void rejectsSecretDefault() {
        assertThrows(IllegalArgumentException.class,
                () -> new ConfigFieldDef("cookie", "Cookie", "secret", "default-value", null, null, true));
        // 空字符串同样不允许
        assertThrows(IllegalArgumentException.class,
                () -> new ConfigFieldDef("cookie", "Cookie", "secret", "", null, null, true));
    }

    @Test
    @DisplayName("builder 不能绕过上述规则")
    void builderCannotBypassInvariants() {
        // secret 但 sensitive=true → default 非 null 被拒绝
        assertThrows(IllegalArgumentException.class, () -> ConfigFieldDef.builder()
                .key("cookie").label("Cookie").type("secret").defaultValue("x")
                .selectableType(null).options(null).sensitive(true).build());
        // type=secret 但 sensitive=false 被拒绝
        assertThrows(IllegalArgumentException.class, () -> ConfigFieldDef.builder()
                .key("cookie").label("Cookie").type("secret")
                .sensitive(false).build());
        // sensitive=true 但 type 普通被拒绝
        assertThrows(IllegalArgumentException.class, () -> ConfigFieldDef.builder()
                .key("k").label("K").type("text").sensitive(true).build());
    }

    @Test
    @DisplayName("旧六参构造无法构造伪 secret（type=secret 明确失败）")
    void legacyCtorCannotFakeSecret() {
        assertThrows(IllegalArgumentException.class,
                () -> new ConfigFieldDef("cookie", "Cookie", "secret", null, null, null));
    }

    @Test
    @DisplayName("旧六参普通字段仍兼容")
    void legacyCtorPlainOk() {
        ConfigFieldDef f = new ConfigFieldDef("novelId", "作品ID", "text", "12345", null, null);
        assertFalse(f.sensitive());
        assertEquals("text", f.type());
        assertEquals("12345", f.defaultValue());
    }

    @Test
    @DisplayName("select options 防御性复制且不可修改")
    void selectOptionsAreImmutableSnapshot() {
        List<String> mutable = new ArrayList<>(List.of("a", "b"));
        ConfigFieldDef field = ConfigFieldDef.select("mode", "模式", "a", mutable);
        mutable.add("c");

        assertEquals(List.of("a", "b"), field.options());
        assertThrows(UnsupportedOperationException.class, () -> field.options().add("d"));
    }

    @Test
    @DisplayName("secret 空 key/label 被拒绝")
    void rejectsBlankKeyLabel() {
        assertThrows(IllegalArgumentException.class, () -> ConfigFieldDef.secret("", "Cookie"));
        assertThrows(IllegalArgumentException.class, () -> ConfigFieldDef.secret("   ", "Cookie"));
        assertThrows(IllegalArgumentException.class, () -> ConfigFieldDef.secret("cookie", ""));
        assertThrows(IllegalArgumentException.class, () -> ConfigFieldDef.secret("cookie", "  "));
    }

    @Test
    @DisplayName("secret factory 只接受两个参数，无 description 参数")
    void secretFactoryIsTwoArgOnly() {
        // 本测试确保 API 表面为 secret(key, label)（两参数）；错误的三参调用会在编译期拒绝，
        // 这里仅验证两参契约返回正确类型。
        ConfigFieldDef f = ConfigFieldDef.secret("cookie", "Cookie");
        assertTrue(f.sensitive());
    }

    // ==================== SecretRef 精确结构 ====================

    @Test
    @DisplayName("合法 env 引用")
    void validEnv() {
        SecretRef r = SecretRef.parse("env:JJWXC_COOKIE");
        assertEquals("env", r.getScheme());
        assertEquals("JJWXC_COOKIE", r.getReference());
        assertTrue(SecretRef.isSecretRef(r.toMap()));
    }

    @Test
    @DisplayName("合法 managed 引用")
    void validManaged() {
        SecretRef r = SecretRef.parse("managed:550e8400-e29b-41d4-a716-446655440000");
        assertEquals("managed", r.getScheme());
        assertTrue(SecretRef.isSecretRef(r.toMap()));
    }

    @Test
    @DisplayName("可扩展但语法合法的 scheme")
    void extendableScheme() {
        SecretRef r = SecretRef.parse("custom-scheme:value-123");
        assertEquals("custom-scheme", r.getScheme());
        assertTrue(SecretRef.isSecretRef(r.toMap()));
    }

    @Test
    @DisplayName("no-colon 非法")
    void noColonInvalid() {
        assertThrows(IllegalArgumentException.class, () -> SecretRef.parse("no-colon"));
        assertFalse(SecretRef.isSecretRef(Map.of("$secretRef", "no-colon")));
    }

    @Test
    @DisplayName("空 reference 非法")
    void emptyReferenceInvalid() {
        assertThrows(IllegalArgumentException.class, () -> SecretRef.parse("env:"));
        assertThrows(IllegalArgumentException.class, () -> SecretRef.fromMap(Map.of("$secretRef", "env:")));
        assertFalse(SecretRef.isSecretRef(Map.of("$secretRef", "env:")));
    }

    @Test
    @DisplayName("非法 scheme 非法")
    void invalidScheme() {
        assertThrows(IllegalArgumentException.class, () -> SecretRef.parse("1env:ABC"));
        assertFalse(SecretRef.isSecretRef(Map.of("$secretRef", "1env:ABC")));
    }

    @Test
    @DisplayName("控制字符/换行非法")
    void controlCharsInvalid() {
        assertThrows(IllegalArgumentException.class, () -> SecretRef.parse("env:带换行\n"));
        assertThrows(IllegalArgumentException.class, () -> SecretRef.parse("env:a\tb"));
        assertFalse(SecretRef.isSecretRef(Map.of("$secretRef", "env:a\n")));
    }

    @Test
    @DisplayName("超过最大长度非法")
    void tooLongInvalid() {
        String big = "env:" + "x".repeat(SecretRef.MAX_REF_LENGTH + 5);
        assertThrows(IllegalArgumentException.class, () -> SecretRef.parse(big));
        assertFalse(SecretRef.isSecretRef(Map.of("$secretRef", big)));
    }

    @Test
    @DisplayName("带额外字段非法")
    void extraFieldInvalid() {
        Map<String, Object> extra = new java.util.LinkedHashMap<>();
        extra.put("$secretRef", "env:X");
        extra.put("other", "value");
        assertThrows(IllegalArgumentException.class, () -> SecretRef.fromMap(extra));
        assertFalse(SecretRef.isSecretRef(extra));
        assertFalse(SecretRef.isSecretRef(Map.of("$secretRef", "env:X", "cookie", "sess")));
    }

    @Test
    @DisplayName("isSecretRef 与 fromMap 判断一致")
    void isSecretRefMatchesFromMap() {
        Object[][] cases = {
                {Map.of("$secretRef", "env:JJWXC_COOKIE"), true},
                {Map.of("$secretRef", "managed:uuid"), true},
                {Map.of("$secretRef", "no-colon"), false},
                {Map.of("$secretRef", "env:"), false},
                {Map.of("$secretRef", "1env:ABC"), false},
                {Map.of("$secretRef", "env:a\n"), false},
                {Map.of("$secretRef", 123), false},          // 非字符串值
                {Map.of("$secretRef", "env:X", "extra", "y"), false}, // 额外字段
                {"env:X", false},                            // 纯字符串不是引用
                {null, false},
                {List.of("env:X"), false },
        };
        for (Object[] c : cases) {
            Object value = c[0];
            boolean expect = (Boolean) c[1];
            assertEquals(expect, SecretRef.isSecretRef(value), "isSecretRef for " + value);
            if (value instanceof Map) {
                if (expect) {
                    SecretRef r = SecretRef.fromMap((Map<?, ?>) value);
                    assertTrue(r != null);
                } else {
                    assertThrows(IllegalArgumentException.class,
                            () -> SecretRef.fromMap((Map<?, ?>) value));
                }
            }
        }
    }

    @Test
    @DisplayName("异常消息不包含原始输入")
    void exceptionMessageDoesNotLeakInput() {
        String secretInput = "supersecretvalue123";
        var ex = assertThrows(IllegalArgumentException.class, () -> SecretRef.parse("1" + secretInput));
        assertFalse(ex.getMessage().contains(secretInput));
        assertFalse(ex.getMessage().contains("supersecret"));
        // no-colon 输入不出现
        var ex2 = assertThrows(IllegalArgumentException.class, () -> SecretRef.parse(secretInput));
        assertFalse(ex2.getMessage().contains(secretInput));
    }

    @Test
    @DisplayName("toString 不包含完整 reference")
    void toStringDoesNotExposeReference() {
        SecretRef r = SecretRef.parse("managed:550e8400-e29b-41d4-a716-446655440000");
        String s = r.toString();
        assertTrue(s.contains("managed"));
        assertFalse(s.contains("550e8400"));
        assertTrue(s.contains("***"));
        assertEquals("SecretRef{scheme=managed, reference=***}", s);
        // 访问器/toMap 仍返回引用（resolver 需要）
        assertEquals("550e8400-e29b-41d4-a716-446655440000", r.getReference());
        assertTrue(r.toMap().values().stream().allMatch(v -> String.valueOf(v).contains("550e8400")));
    }
}
