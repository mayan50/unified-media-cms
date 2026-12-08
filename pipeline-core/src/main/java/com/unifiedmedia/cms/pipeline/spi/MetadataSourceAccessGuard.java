package com.unifiedmedia.cms.pipeline.spi;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Recognizes explicit access interstitials, not words in book titles or summaries.
 * Unknown responses remain the provider parser's responsibility. No response content
 * is retained in the exception. This is classification, not a CAPTCHA bypass.
 */
public final class MetadataSourceAccessGuard {
    private static final Pattern TITLE = Pattern.compile("<title\\b[^>]*>(.*?)</title\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CHALLENGE_TITLE = Pattern.compile(
            "(?:(?:豆瓣|晋江文学城)[\\s:：|—-]*)?(?:安全验证|访问验证|人机验证|安全检查|身份验证|访问受限)"
                    + "|just a moment[.!…]*|attention required[! ]*(?:\\| cloudflare)?"
                    + "|access denied|403 forbidden", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOGIN_TITLE = Pattern.compile(
            "(?:(?:豆瓣|晋江文学城)[\\s:：|—-]*)?(?:登录|登陆|用户登录|用户登陆)"
                    + "|(?:登录|登陆)[\\s:：|—-]*(?:豆瓣|晋江文学城)");
    private static final Pattern PASSWORD_INPUT = Pattern.compile(
            "<input\\b[^>]*\\btype\\s*=\\s*(?:[\"']password[\"']|password(?=[\\s>]))", Pattern.CASE_INSENSITIVE);

    private MetadataSourceAccessGuard() {}

    /** Final response location identifies access interstitials whose title is only the site name. */
    public static void check(String response,String responseUrl) {
        if(responseUrl!=null)try {
            var uri=java.net.URI.create(responseUrl);
            if("sec.douban.com".equalsIgnoreCase(uri.getHost()))
                throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
        } catch(IllegalArgumentException ignored) { /* Let the provider validate malformed locations. */ }
        check(response);
    }

    public static void check(String response) {
        if (response == null || !response.stripLeading().startsWith("<")) return;
        var match = TITLE.matcher(response);
        if (!match.find()) return;
        String title = match.group(1).replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
        if (CHALLENGE_TITLE.matcher(title).matches())
            throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
        if (LOGIN_TITLE.matcher(title).matches() && PASSWORD_INPUT.matcher(response).find())
            throw new MetadataSourceException(MetadataSourceException.Reason.AUTHENTICATION);
    }
}
