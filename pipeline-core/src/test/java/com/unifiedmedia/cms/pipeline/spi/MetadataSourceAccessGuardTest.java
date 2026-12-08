package com.unifiedmedia.cms.pipeline.spi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class MetadataSourceAccessGuardTest {
    @Test void doubanSecurityRedirectWithOrdinaryTitleIsAccessDenied(){
        var failure=assertThrows(MetadataSourceException.class,()->MetadataSourceAccessGuard.check("<title>豆瓣</title><form id='sec'></form>","https://sec.douban.com/c?r=fixture"));
        assertEquals(MetadataSourceException.Reason.ACCESS_DENIED,failure.getReason());
        assertDoesNotThrow(()->MetadataSourceAccessGuard.check("<title>正常书籍</title>","https://book.douban.com/subject/1/"));
    }
    @ParameterizedTest
    @ValueSource(strings={"安全验证", "豆瓣安全验证", "晋江文学城 - 访问验证", "Just a moment...", "Attention Required! | Cloudflare", "Access Denied", "403 Forbidden"})
    void explicitChallengeTitleIsDeniedWithoutLeakingBody(String title) {
        var failure=assertThrows(MetadataSourceException.class,()->MetadataSourceAccessGuard.check(
                "<!doctype html><title>"+title+"</title><div>fixture-private-token</div>"));
        assertEquals(MetadataSourceException.Reason.ACCESS_DENIED,failure.getReason());
        assertFalse(failure.retryable()); assertNull(failure.getCause());
        assertFalse(failure.toString().contains("fixture"));
    }

    @ParameterizedTest
    @ValueSource(strings={"登录豆瓣", "豆瓣 - 登录", "晋江文学城 用户登录"})
    void loginRequiresBothPageTitleAndPasswordControl(String title) {
        var failure=assertThrows(MetadataSourceException.class,()->MetadataSourceAccessGuard.check(
                "<html><title>"+title+"</title><form><input type='password'></form></html>"));
        assertEquals(MetadataSourceException.Reason.AUTHENTICATION,failure.getReason());
        assertFalse(failure.retryable());
    }

    @ParameterizedTest
    @ValueSource(strings={
            "<title>安全验证 - 豆瓣图书</title><div class='item-root'>正常书籍</div>",
            "<title>图书搜索</title><form><input type='password'></form><p>请登录</p>",
            "<title>登录豆瓣</title><p>书名不是认证页面的充分证据</p>",
            "[{\"title\":\"<title>安全验证</title>\"}]",
            "<html><div class='no-result'>没有找到相关书籍</div></html>"
    })
    void ordinaryResultsAndBookContentAreNotAccessFailures(String response) {
        assertDoesNotThrow(()->MetadataSourceAccessGuard.check(response));
    }

    @Test void nullIsLeftToProviderParser() { assertDoesNotThrow(()->MetadataSourceAccessGuard.check(null)); }
}
