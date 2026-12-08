package com.unifiedmedia.cms.library.text;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class TextVariantComparisonTest {
    @Test void byteIdentityIsNotInferredFromNormalizedText() {
        assertThat(compare("同一正文", "同一正文").kind()).isEqualTo("FORMATTING_ONLY");
        assertThat(TextVariantComparison.compare("a","正文","a","正文").kind()).isEqualTo("RAW_IDENTICAL");
    }
    @Test void onlyMarkedAdvertisingLinesCanBeIgnored() {
        var result=compare("正文\n【下载广告】https://example.invalid\n结尾","正文\n结尾");
        assertThat(result.kind()).isEqualTo("AD_ONLY");assertThat(result.leftAdLines()).isEqualTo(1);assertThat(result.recommendation()).isEqualTo("RIGHT");
        assertThat(compare("故事中访问了https://example.invalid\n结尾","结尾").kind()).isNotEqualTo("AD_ONLY");
    }
    @Test void punctuationAndCaseRemainSubstantive() {
        var result=compare("ABC，故事结局甲。", "abc，故事结局乙！");
        assertThat(result.kind()).isEqualTo("DIFFERENT");assertThat(result.firstDifference()).isZero();assertThat(result.leftExcerpt()).contains("甲");assertThat(result.recommendation()).isEqualTo("NONE");
    }
    @Test void newlineDifferenceIsFormattingNotRawDuplicate() {
        assertThat(compare("甲\r\n乙", "甲\n乙").kind()).isEqualTo("FORMATTING_ONLY");
    }
    @Test void exactSubsetRecordsPositionWithoutClaimingCompleteness() {
        var result=compare("中间正文", "前言中间正文后日谈");
        assertThat(result.kind()).isEqualTo("RIGHT_CONTAINS_LEFT");assertThat(result.containedAt()).isEqualTo(2);assertThat(result.explanation()).contains("不据此认定");
    }
    @Test void boundaryOverlapIsDirectionalAndNotWholeBodyEquality() {
        String shared="连续正文".repeat(20);
        var result=compare("上段开始"+shared, shared+"下段结尾");
        assertThat(result.kind()).isEqualTo("BOUNDARY_OVERLAP");assertThat(result.forwardOverlap()).isEqualTo(shared.length());assertThat(result.reverseOverlap()).isZero();
        assertThat(result.recommendation()).isEqualTo("NONE");
    }
    @Test void shortCommonBoundaryDoesNotAuthorizeLinking() {
        assertThat(compare("开始共同短句", "共同短句结束").kind()).isEqualTo("DIFFERENT");
    }
    @Test void allAdvertisingDoesNotRecommendAnEmptyReadingFile() {
        var result=compare("【下载广告】https://example.invalid", "");
        assertThat(result.kind()).isEqualTo("INSUFFICIENT_CONTENT");assertThat(result.recommendation()).isEqualTo("NONE");
    }
    @Test void supplementaryUnicodeCharactersAreCountedOnce() {
        var result=compare("正文", "😀😀正文后记");
        assertThat(result.containedAt()).isEqualTo(2);assertThat(result.rightCharacters()).isEqualTo(6);
        assertThat(compare("甲"+"😀".repeat(40),"😀".repeat(40)+"乙").kind()).isEqualTo("DIFFERENT");
    }
    private TextVariantComparison.Evidence compare(String a,String b){return TextVariantComparison.compare("left",a,"right",b);}
}
