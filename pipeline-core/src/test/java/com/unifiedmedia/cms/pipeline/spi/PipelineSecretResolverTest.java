package com.unifiedmedia.cms.pipeline.spi;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PipelineSecretResolverTest {

    @Test
    @DisplayName("直接解析器消费临时密钥且不共享数组")
    void directResolverLeasesIndependentSecretCopies() {
        byte[] fixture = "fixture-not-real".getBytes(StandardCharsets.UTF_8);
        TestResolvedSecret value = new TestResolvedSecret(fixture);
        PipelineSecretResolver resolver = ignored -> Optional.of(value);
        try (PipelineResolvedSecret resolved = resolver.resolveSensitiveValue("fixture").orElseThrow()) {
            byte[] first = resolved.copyBytes();
            byte[] second = resolved.copyBytes();
            first[0] ^= 0x01;
            assertFalse(Arrays.equals(first, second));
            Arrays.fill(first, (byte) 0);
            Arrays.fill(second, (byte) 0);
        }
        assertTrue(value.isClosed());
        assertThrows(IllegalStateException.class, value::copyBytes);
    }

    private static final class TestResolvedSecret implements PipelineResolvedSecret {
        private byte[] value;

        private TestResolvedSecret(byte[] value) {
            this.value = Arrays.copyOf(value, value.length);
        }

        @Override
        public byte[] copyBytes() {
            if (value == null) throw new IllegalStateException("closed");
            return Arrays.copyOf(value, value.length);
        }

        @Override
        public boolean isClosed() {
            return value == null;
        }

        @Override
        public void close() {
            if (value != null) {
                Arrays.fill(value, (byte) 0);
                value = null;
            }
        }
    }
}
