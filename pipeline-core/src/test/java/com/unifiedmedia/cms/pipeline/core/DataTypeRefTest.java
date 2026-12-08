package com.unifiedmedia.cms.pipeline.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PLUGIN-01B：DataTypeRef / PortCardinality / PortDef / PortCompatibility 全矩阵测试。
 */
class DataTypeRefTest {

    @Nested
    @DisplayName("合法解析")
    class Legal {
        @Test
        void parseStandardFormat() {
            DataTypeRef ref = DataTypeRef.parse("core:vfs-file@1");
            assertEquals("core", ref.getNamespace());
            assertEquals("vfs-file", ref.getName());
            assertEquals(1, ref.getMajorVersion());
            assertEquals("core:vfs-file@1", ref.toString());
        }

        @Test
        void largeMajorVersion() {
            assertEquals(42, DataTypeRef.parse("myplugin:custom@42").getMajorVersion());
        }

        @Test
        void standardConstants() {
            assertEquals("core:vfs-file@1", DataTypeRef.VFS_FILE.toString());
            assertEquals("core:metadata-patch@1", DataTypeRef.METADATA_PATCH.toString());
            assertEquals("core:media-artifact-candidate@1", DataTypeRef.MEDIA_ARTIFACT_CANDIDATE.toString());
            assertEquals("core:publication-plan@1", DataTypeRef.PUBLICATION_PLAN.toString());
        }

        @Test
        void equalityAndHashCode() {
            assertEquals(DataTypeRef.parse("core:vfs-file@1"), DataTypeRef.of("core", "vfs-file", 1));
            assertNotEquals(DataTypeRef.parse("core:vfs-file@1"), DataTypeRef.parse("core:vfs-file@2"));
            assertEquals(DataTypeRef.parse("core:vfs-file@1").hashCode(),
                    DataTypeRef.of("core", "vfs-file", 1).hashCode());
        }

        @Test
        void customNamespaceAllowed() {
            // 插件可声明合法自定义命名空间类型（不用 enum 封死扩展）
            DataTypeRef ref = DataTypeRef.parse("myplugin:custom-payload@3");
            assertEquals("myplugin", ref.getNamespace());
            assertTrue(ref.toString().startsWith("myplugin:"));
        }
    }

    @Nested
    @DisplayName("非法输入")
    class Illegal {
        @Test
        void nullAndBlank() {
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse(null));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("  "));
        }

        @Test
        void missingParts() {
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs-file"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs-file@"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core@1"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs@1:x"));
        }

        @Test
        void badNamespaceOrName() {
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("Core:vfs-file@1"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("1core:vfs-file@1"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:VfsFile@1"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs_file@1"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:@1"));
        }

        @Test
        void badVersion() {
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs-file@0"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs-file@-1"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs-file@abc"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs-file@01"));
        }

        @Test
        void controlCharsAndTooLong() {
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:vfs\n-file@1"));
            assertThrows(IllegalArgumentException.class, () -> DataTypeRef.parse("core:" + "a".repeat(200) + "@1"));
        }
    }

    @Nested
    @DisplayName("兼容性")
    class Compatibility {
        @Test
        void sameRefCompatible() {
            assertTrue(DataTypeRef.parse("core:vfs-file@1").isCompatibleWith(DataTypeRef.VFS_FILE));
        }

        @Test
        void differentMajorIncompatible() {
            assertFalse(DataTypeRef.parse("core:vfs-file@1").isCompatibleWith(DataTypeRef.parse("core:vfs-file@2")));
        }

        @Test
        void differentNameIncompatible() {
            assertFalse(DataTypeRef.VFS_FILE.isCompatibleWith(DataTypeRef.BOOK_DOCUMENT));
        }

        @Test
        void nullIncompatible() {
            assertFalse(DataTypeRef.VFS_FILE.isCompatibleWith(null));
        }
    }
}
