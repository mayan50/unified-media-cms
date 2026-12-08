package com.unifiedmedia.cms.security.resolve;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SEC-01B.3 A 组：ResolvedSecret 生命周期。
 * 全部使用虚构 fixture。
 */
class ResolvedSecretTest {

    private static final byte[] FIXTURE = "fixture-plain-bytes".getBytes();

    @Test
    @DisplayName("构造时复制输入")
    void copiesInput() {
        byte[] input = Arrays.copyOf(FIXTURE, FIXTURE.length);
        ResolvedSecret s = ResolvedSecret.of(input, ResolvedSecret.Source.ENV);
        input[0] ^= 0x7f; // 外部修改不影响内部
        assertArrayEquals(FIXTURE, s.copyBytes());
        s.close();
    }

    @Test
    @DisplayName("copyBytes 返回副本，修改副本不影响内部")
    void copyIsIndependent() {
        ResolvedSecret s = ResolvedSecret.of(FIXTURE, ResolvedSecret.Source.MANAGED);
        byte[] copy1 = s.copyBytes();
        byte[] copy2 = s.copyBytes();
        assertArrayEquals(copy1, copy2);
        assertNotEquals(copy1, copy2); // 不同数组实例
        copy1[0] ^= 0xff;
        assertArrayEquals(FIXTURE, s.copyBytes());
        s.close();
        Arrays.fill(copy1, (byte) 0);
    }

    @Test
    @DisplayName("close 后内部已清零，读取失败")
    void closeClearsAndBlocksRead() {
        ResolvedSecret s = ResolvedSecret.of(FIXTURE, ResolvedSecret.Source.MANAGED);
        assertFalse(s.isClosed());
        s.close();
        assertTrue(s.isClosed());
        assertThrows(IllegalStateException.class, s::copyBytes);
    }

    @Test
    @DisplayName("重复 close 幂等")
    void doubleCloseIdempotent() {
        ResolvedSecret s = ResolvedSecret.of(FIXTURE, ResolvedSecret.Source.ENV);
        s.close();
        assertDoesNotThrow(() -> s.close());
        assertTrue(s.isClosed());
    }

    private static void assertDoesNotThrow(Runnable r) {
        try {
            r.run();
        } catch (Exception e) {
            throw new AssertionError("不应抛出异常", e);
        }
    }

    @Test
    @DisplayName("toString 不含明文/字节内容")
    void toStringSafe() {
        ResolvedSecret s = ResolvedSecret.of(FIXTURE, ResolvedSecret.Source.ENV);
        String open = s.toString();
        assertFalse(open.contains(new String(FIXTURE)));
        assertFalse(open.contains(Arrays.toString(FIXTURE)));
        assertTrue(open.contains("ENV"));
        s.close();
        String closed = s.toString();
        assertFalse(closed.contains(new String(FIXTURE)));
        assertTrue(closed.contains("closed=true"));
    }

    @Test
    @DisplayName("null/空输入拒绝")
    void nullAndEmptyRejected() {
        assertThrows(IllegalArgumentException.class, () -> ResolvedSecret.of(null, ResolvedSecret.Source.ENV));
        assertThrows(IllegalArgumentException.class, () -> ResolvedSecret.of(new byte[0], ResolvedSecret.Source.ENV));
    }

    @Test
    @DisplayName("null 来源拒绝，且错误不包含明文")
    void nullSourceRejected() {
        byte[] value = "fixture-null-source-secret".getBytes();
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ResolvedSecret.of(value, null));
        assertFalse(ex.getMessage().contains("fixture-null-source-secret"));
    }

    @Test
    @DisplayName("64 KiB 边界允许，超过一个字节拒绝")
    void sizeBoundary() {
        byte[] boundary = new byte[com.unifiedmedia.cms.security.SecretCipher.MAX_PLAINTEXT_BYTES];
        Arrays.fill(boundary, (byte) 'x');
        try (ResolvedSecret secret = ResolvedSecret.of(boundary, ResolvedSecret.Source.ENV)) {
            assertEquals(boundary.length, secret.copyBytes().length);
        }
        byte[] oversized = new byte[com.unifiedmedia.cms.security.SecretCipher.MAX_PLAINTEXT_BYTES + 1];
        assertThrows(IllegalArgumentException.class,
                () -> ResolvedSecret.of(oversized, ResolvedSecret.Source.MANAGED));
    }
}
