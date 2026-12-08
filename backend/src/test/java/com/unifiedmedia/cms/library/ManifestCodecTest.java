package com.unifiedmedia.cms.library;

import com.unifiedmedia.cms.library.manifest.CollectionManifest;
import com.unifiedmedia.cms.library.manifest.ManifestCodec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 清单选型的可读样例与读写往返；未知字段前向兼容，版本守门生效。 */
class ManifestCodecTest {

    private final ManifestCodec codec = new ManifestCodec();

    private CollectionManifest sample() {
        return new CollectionManifest(
                CollectionManifest.KIND, CollectionManifest.CURRENT_VERSION, "2026-11-04T00:00:00",
                new CollectionManifest.LibraryPortable("测试库", List.of("BOOK", "COMIC")),
                new CollectionManifest.GroupPortable(
                        "xinghai-youxia", "xinghai-youxia/10juan-pdf", "星海游侠", "COMIC",
                        "VOLUMES", "ACTIVE",
                        Map.of("carrierFamily", "PDF", "watermark", true),
                        Map.of("sourceRoot", "/media/source"),
                        Map.of("title", "星海游侠（10卷黑白版）", "summary", "人工采用简介"),
                        List.of("title"), false, 3,
                        new CollectionManifest.CoverPortable("covers/xinghai/p.jpg", "abc")),
                List.of(new CollectionManifest.EntryPortable(
                        "星海游侠/10卷PDF/第1卷.pdf", "第1卷", 0,
                        Map.of("volume", 1), Map.of(), null, List.of(),
                        List.of(new CollectionManifest.FilePortable(
                                "local-media", "星海游侠/10卷PDF/第1卷.pdf", "第1卷.pdf",
                                "0123abcd", 2048L, "PDF", "application/pdf", "FORMAL_MEDIA", 0, null)))),
                List.of());
    }

    @Test
    void writeReadRoundTripPreservesAllFields() {
        CollectionManifest original = sample();
        byte[] bytes = codec.write(original);
        CollectionManifest restored = codec.read(bytes);

        assertThat(restored).usingRecursiveComparison().isEqualTo(original);
        assertThat(codec.sha256(original)).isEqualTo(codec.sha256(bytes));
        // 可读：pretty JSON 含明文键与中文，而非不可读二进制。
        assertThat(codec.asUtf8(bytes)).contains("\"kind\" : \"umc-collection-manifest\"").contains("星海游侠");
    }

    @Test
    void unknownFieldsAreIgnoredForForwardCompatibility() {
        String json = codec.asUtf8(codec.write(sample()))
                .replace("\"manifestVersion\" : 1",
                        "\"futureExtension\" : {\"x\":1},\n  \"manifestVersion\" : 1");
        CollectionManifest restored = codec.read(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(restored.group().groupKey()).isEqualTo("xinghai-youxia/10juan-pdf");
    }

    @Test
    void unsupportedVersionIsRejected() {
        CollectionManifest future = new CollectionManifest(CollectionManifest.KIND, 99, null,
                sample().library(), sample().group(), List.of(), List.of());
        assertThatThrownBy(() -> codec.read(codec.write(future)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("版本");
    }

    @Test
    void manifestCarriesNoCredentialsOrAbsoluteLocator() {
        String text = codec.asUtf8(codec.write(sample()));
        assertThat(text).doesNotContain("secretRef", "token", "/Users/", "C:\\");
    }
}
