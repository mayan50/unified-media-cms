package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * REQ-202606-L Step 3: FieldValue locked 字段测试。
 */
class FieldValueTest {

    @Nested
    @DisplayName("locked 字段")
    class LockedField {

        @Test
        @DisplayName("默认构造：locked=false")
        void defaultUnlocked() {
            FieldValue fv = FieldValue.of("三体", Confidence.HIGH);
            assertFalse(fv.locked());
        }

        @Test
        @DisplayName("locked 工厂方法：locked=true")
        void lockedFactory() {
            FieldValue fv = FieldValue.locked("三体", Confidence.HIGH);
            assertTrue(fv.locked());
        }

        @Test
        @DisplayName("of(value, confidence, sourceUrl): locked=false")
        void ofWithSourceUrl() {
            FieldValue fv = FieldValue.of("三体", Confidence.HIGH, "https://jjwxc.net/123");
            assertFalse(fv.locked());
            assertEquals("https://jjwxc.net/123", fv.sourceUrl());
        }

        @Test
        @DisplayName("locked(value, confidence, sourceUrl): locked=true")
        void lockedWithSourceUrl() {
            FieldValue fv = FieldValue.locked("三体", Confidence.HIGH, "https://jjwxc.net/123");
            assertTrue(fv.locked());
            assertEquals("https://jjwxc.net/123", fv.sourceUrl());
        }

        @Test
        @DisplayName("record 4参数构造器：直接传 locked=true")
        void recordConstructor() {
            FieldValue fv = new FieldValue("三体", Confidence.HIGH, null, true);
            assertTrue(fv.locked());
        }

        @Test
        @DisplayName("record 4参数构造器：直接传 locked=false")
        void recordConstructorUnlocked() {
            FieldValue fv = new FieldValue("三体", Confidence.HIGH, null, false);
            assertFalse(fv.locked());
        }
    }

    @Nested
    @DisplayName("向后兼容")
    class BackwardCompatibility {

        @Test
        @DisplayName("of(value, confidence) 仍然可用")
        void ofTwoParams() {
            FieldValue fv = FieldValue.of("test", Confidence.MEDIUM);
            assertEquals("test", fv.value());
            assertEquals(Confidence.MEDIUM, fv.confidence());
            assertNull(fv.sourceUrl());
            assertFalse(fv.locked());
        }
    }
}
