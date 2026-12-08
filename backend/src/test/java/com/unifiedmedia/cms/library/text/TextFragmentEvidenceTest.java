package com.unifiedmedia.cms.library.text;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class TextFragmentEvidenceTest {
    @Test void explicitPartsIgnoreDownloadPrefixAndKeepChinesePartOrder() {
        var one=TextFragmentEvidence.inspect("004-某部小说第一部分.txt", "");
        var four=TextFragmentEvidence.inspect("001-某部小说第四部分.txt", "");
        assertThat(one.baseTitle()).isEqualTo("某部小说");assertThat(one.ordinal()).isEqualTo(1);assertThat(four.ordinal()).isEqualTo(4);assertThat(one.strong()).isTrue();
    }
    @Test void bareChineseSuffixRemainsWeakEvenWhenDownloadOrderDisagrees() {
        var result=TextFragmentEvidence.inspect("001-某部小说四.txt", "");
        assertThat(result.ordinal()).isEqualTo(4);assertThat(result.strength()).isEqualTo("WEAK");assertThat(result.kind()).isEqualTo("PART");
    }
    @Test void firstBodyHeadingCanConfirmWeakSuffix() {
        var result=TextFragmentEvidence.inspect("001-某部小说四.txt", "\n\n第四部分\n正文");
        assertThat(result.ordinal()).isEqualTo(4);assertThat(result.strength()).isEqualTo("STRONG");
    }
    @Test void conflictingExplicitBodyAndFilenameAreNotAutoLinked() {
        assertThat(TextFragmentEvidence.inspect("某部小说第一部分.txt", "某部小说第二部分\n正文").strength()).isEqualTo("CONFLICT");
    }
    @Test void volumeAndChapterAreNotInterchangeable() {
        assertThat(TextFragmentEvidence.inspect("某部小说第十二卷.txt", "").kind()).isEqualTo("VOLUME");
        assertThat(TextFragmentEvidence.inspect("某部小说第十二章.txt", "").kind()).isEqualTo("CHAPTER");
        assertThat(TextFragmentEvidence.inspect("某部小说第十二卷.txt", "某部小说第十二章").strength()).isEqualTo("CONFLICT");
    }
    @Test void noNumericPrefixSeriesOrMidProseGuess() {
        assertThat(TextFragmentEvidence.inspect("哈利波特与魔法石.txt", "这是正文，后来到了第二部分。").strength()).isEqualTo("NONE");
        assertThat(TextFragmentEvidence.inspect("001-普通下载.txt", "正文\n某部小说第一部分").strength()).isEqualTo("NONE");
    }
    @Test void bodyTitleMustMatchFilenameBase() {
        assertThat(TextFragmentEvidence.inspect("甲书第一部分.txt", "乙书第一部分").strength()).isEqualTo("CONFLICT");
    }
    @Test void fullWidthAndBracketedMarkerAreSupported() {
        var result=TextFragmentEvidence.inspect("《某部小说》（第２分册）.txt", "");
        assertThat(result.baseTitle()).isEqualTo("某部小说");assertThat(result.ordinal()).isEqualTo(2);assertThat(result.strong()).isTrue();
    }
}
