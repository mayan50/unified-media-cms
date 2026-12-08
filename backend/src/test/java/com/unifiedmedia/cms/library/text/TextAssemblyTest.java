package com.unifiedmedia.cms.library.text;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class TextAssemblyTest {
    @Test void keepsNarrativeUrlsAndOnlyRemovesExplicitWholeLineAdvertisements() {
        String narrative="他打开 https://example.com 下载资料，然后收藏了它。";
        var r=TextAssembly.assemble(List.of(new TextAssembly.Part("a",narrative+"\n【下载广告】更多内容 https://ads.invalid\n正文")),true,Set.of(),false);
        assertThat(r.text()).isEqualTo(narrative+"\n正文");assertThat(r.removed()).hasSize(1);assertThat(r.removed().get(0).line()).isEqualTo(2);
    }
    @Test void removesOnlyLongExactBoundaryOverlap() {
        String repeated="边界内容".repeat(20);
        var r=TextAssembly.assemble(List.of(new TextAssembly.Part("a","开始"+repeated),new TextAssembly.Part("b",repeated+"结束")),false,Set.of(),true);
        assertThat(r.text()).isEqualTo("开始"+repeated+"结束");assertThat(r.overlaps()).containsExactly(0,80);
    }
    @Test void shortEchoAndDifferentParagraphsAreNotSilentlyDeleted() {
        var r=TextAssembly.assemble(List.of(new TextAssembly.Part("a","第一段结尾"),new TextAssembly.Part("b","结尾第二段")),false,Set.of(),true);
        assertThat(r.text()).isEqualTo("第一段结尾\n\n结尾第二段");
    }
    @Test void explicitLinesAreExactAndSourcesRemainUntouched() {
        var part=new TextAssembly.Part("原件","广告\n含广告二字的正文");
        var r=TextAssembly.assemble(List.of(part),false,Set.of("广告"),false);
        assertThat(r.text()).isEqualTo("含广告二字的正文");assertThat(part.text()).isEqualTo("广告\n含广告二字的正文");
    }
    @Test void decodesSupportedBomsAndRejectsBrokenUtf16() {
        assertThat(TextAssemblyService.decode(new byte[]{(byte)0xff,(byte)0xfe,0x2d,0x4e})).isEqualTo("中");
        assertThatThrownBy(()->TextAssemblyService.decode(new byte[]{(byte)0xff,(byte)0xfe,0x2d})).isInstanceOf(IllegalArgumentException.class);
    }
}
