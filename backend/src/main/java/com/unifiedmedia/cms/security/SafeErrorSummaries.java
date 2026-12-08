package com.unifiedmedia.cms.security;

/**
 * PLUGIN-03A.2 四：统一"可持久化/可广播诊断文本"边界 —
 * 所有进入 Attempt.errorMessage、Task.errorMessage、Run.errorMessage、
 * NodeLog.logOutput 与 WS payload 的异常消息 / 节点日志必须经过本类。
 *
 * <p>脱敏规则（单点实现，与配置快照脱敏共享 {@link SensitiveKeys} 关键词表，
 * 不存在第二份会漂移的关键词表）：
 * <ul>
 *   <li>URL query（?之后）整段剥离；userinfo → 占位符；</li>
 *   <li>Authorization: Bearer xxx / Cookie / Set-Cookie 头值 → 占位符；</li>
 *   <li>敏感键值对（token=、apiKey=、password=、secret=、credential=…，
 *       键名判定复用 {@link SensitiveKeys}）→ 键名保留、值替换为占位符；</li>
 *   <li>合法或畸形 secretRef JSON → 占位符；</li>
 *   <li>POSIX / Windows 绝对路径 → 仅保留最后一段文件名；</li>
 *   <li>控制字符剔除（保留空白）；超长截断（500 字符）；</li>
 *   <li>普通业务错误保留可诊断主干（绝不全部变成"执行失败"）。</li>
 * </ul>
 * 只做字符串变换：无状态、无 IO；变换自身失败返回不含原始内容的通用占位。
 */
import java.util.List;

public final class SafeErrorSummaries {

    private SafeErrorSummaries() {}

    private static final int MAX_LENGTH = 500;

    /** 通用兜底摘要（变换自身失败时使用；不含任何原始内容）。 */
    public static final String FALLBACK = "节点执行失败（安全摘要不可用）";

    /**
     * 生成安全摘要：非空输入 → 脱敏 + 截断；null/空白 → null（保持既有"无错误"语义）。
     */
    public static String summarize(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) return null;
        try {
            // Persistence diagnostics can include SQL, bound values and internal identifiers.
            // They are useful in server logs, never in Task/Run/WS messages.
            String lower = rawMessage.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("could not execute statement") || lower.contains("sqlstate")
                    || lower.contains("org.postgresql") || lower.contains("org.hibernate")
                    || lower.contains("violates unique constraint") || lower.contains("violates foreign key constraint")
                    || lower.contains("violates check constraint") || lower.contains("jdbc exception")) {
                return "保存处理记录失败，请重试；若仍失败，请查看服务诊断记录";
            }
            return truncate(stripControlChars(sanitizeText(rawMessage)));
        } catch (Exception e) {
            return FALLBACK;
        }
    }

    /** 节点日志行（logOutput）入口：与异常摘要同一脱敏边界。 */
    public static String summarizeLogLine(String rawLog) {
        if (rawLog == null || rawLog.isBlank()) return rawLog;
        return summarize(rawLog);
    }

    /** 控制字符剔除（保留 \t \n \r；去掉其余 \x00-\x1f 与 \x7f）。 */
    static String stripControlChars(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\t' || c == '\n' || c == '\r' || (c >= 0x20 && c != 0x7f)) {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** 脱敏一条文本：URL、Bearer/Cookie、敏感键值对、secretRef、绝对路径。 */
    static String sanitizeText(String text) {
        String s = text;
        // 第一遍：定位 URL span 并就地脱敏（userinfo → MASK、query 剥离），
        // 用占位哨兵保护 span，避免第二遍路径剥离吃掉 host/path。
        List<String> protectedSpans = new java.util.ArrayList<>();
        StringBuilder marked = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            // ★ PLUGIN-03A.3 二：只保护真实 URL span —— 从协议 scheme 的实际起点开始，
            //   绝不从本轮扫描起点截取（旧实现会把 URL 前的 "Authorization: Bearer X "、
            //   "token=X "、"Cookie: session=X " 等敏感前缀一并并入 span 原样恢复，绕过清洗）。
            int scheme = text.indexOf("://", i);
            if (scheme < 0) { marked.append(text, i, text.length()); break; }
            if (!isWordChar(text.charAt(scheme - 1))) {
                marked.append(text, i, scheme + 3);
                i = scheme + 3;
                continue;
            }
            // scheme 起点：从 "://" 前的词字符向左回溯
            int urlStart = scheme;
            while (urlStart > 0 && isWordChar(text.charAt(urlStart - 1))) urlStart--;
            int end = scheme + 3;
            while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
            protectedSpans.add(sanitizeUrl(text.substring(urlStart, end)));
            marked.append(text, i, urlStart);
            marked.append('\u0000').append(protectedSpans.size() - 1).append('\u0000');
            i = end;
        }
        s = marked.toString();
        s = stripCredentials(s);
        s = stripAbsolutePaths(s);
        s = stripSecretRefJson(s);
        // 还原受保护 URL span
        for (int k = 0; k < protectedSpans.size(); k++) {
            s = s.replace("\u0000" + k + "\u0000", protectedSpans.get(k));
        }
        return s;
    }

    /** 单个 URL：userinfo → MASK；query（?之后）剥离；host/path 保留。 */
    static String sanitizeUrl(String url) {
        int schemeEnd = url.indexOf("://") + 3;
        String rest = url.substring(schemeEnd);
        int query = rest.indexOf('?');
        if (query >= 0) rest = rest.substring(0, query);
        int at = rest.indexOf('@');
        if (at >= 0) {
            rest = SensitiveConfigSanitizer.MASK + "@" + rest.substring(at + 1);
        }
        return url.substring(0, schemeEnd) + rest;
    }

    /** 绝对路径：POSIX（/开头）与 Windows 盘符（C:\）路径段 → 仅保留最后一段文件名。 */
    static String stripAbsolutePaths(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            // Windows 盘符
            if (i + 2 < text.length() && Character.isLetter(text.charAt(i))
                    && text.charAt(i + 1) == ':'
                    && (text.charAt(i + 2) == '\\' || text.charAt(i + 2) == '/')) {
                int end = i;
                while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
                String path = text.substring(i, end);
                int lastSep = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
                out.append(path.substring(lastSep + 1));
                i = end;
                continue;
            }
            // POSIX 绝对路径：'/'+词字符（排除 URL scheme 已处理的 "://"；此处不会再出现）
            if (text.charAt(i) == '/' && i + 1 < text.length() && isWordChar(text.charAt(i + 1))) {
                int end = i;
                while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
                String path = text.substring(i, end);
                // vfs:// 引用由 URL 规则处理；这里处理普通文件路径
                int lastSep = path.lastIndexOf('/');
                out.append(path.substring(lastSep + 1));
                i = end;
                continue;
            }
            out.append(text.charAt(i));
            i++;
        }
        return out.toString();
    }

    /** secretRef JSON / env 引用值 → 占位符。 */
    static String stripSecretRefJson(String text) {
        String s = text;
        // {"$secretRef": ...} / {"$secretRef":...} 整段替换（原始引用值不外发）
        int idx = s.indexOf(com.unifiedmedia.cms.pipeline.core.SecretRef.REF_KEY);
        while (idx >= 0) {
            int objStart = s.lastIndexOf('{', idx);
            int objEnd = s.indexOf('}', idx);
            if (objStart >= 0 && objEnd > idx) {
                s = s.substring(0, objStart) + "secretRef(" + SensitiveConfigSanitizer.MASK + ")"
                        + s.substring(objEnd + 1);
            } else {
                s = s.substring(0, idx) + "secretRef(" + SensitiveConfigSanitizer.MASK + ")"
                        + s.substring(idx + com.unifiedmedia.cms.pipeline.core.SecretRef.REF_KEY.length());
            }
            idx = s.indexOf(com.unifiedmedia.cms.pipeline.core.SecretRef.REF_KEY,
                    Math.max(objStart, idx) + 24);
        }
        return s;
    }

    /** 凭证值统一占位（与配置脱敏占位同源）。 */
    private static final String MASK_TOKEN = SensitiveConfigSanitizer.MASK;

    /**
     * 凭证文本剥离（PLUGIN-03A.2 四）：
     * <ul>
     *   <li>Authorization 头（任意 scheme）值 → 占位符；</li>
     *   <li>Cookie / Set-Cookie 头整值 → 占位符；</li>
     *   <li>敏感键值对（键名经 {@link SensitiveKeys} 判定；分隔符 = 或 :）→
     *       键保留、值 → 占位符（带引号字符串连同引号替换）。</li>
     * </ul>
     * URL span 已在第一遍保护（query 已剥离，token= 不会出现在明文 URL）。
     */
    static String stripCredentials(String text) {
        String s = text;
        // Authorization 头值可能多段（scheme + 凭证，如 "Bearer TOPSECRET"）：
        // 依次替换后续空白分隔的 token，直到遇到 URL 起始（含 "://"）或分隔符 ——
        // URL 本体由前一遍 URL 保护处理，不再并入头值。
        s = maskHeaderTokens(s, "authorization");
        s = maskHeaderTokens(s, "cookie");
        s = maskHeaderTokens(s, "set-cookie");
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            int eq = indexOfAny(s, i, '=', ':');
            if (eq < 0) { out.append(s, i, s.length()); break; }
            int keyStart = eq;
            while (keyStart > i && (Character.isLetterOrDigit(s.charAt(keyStart - 1)) || s.charAt(keyStart - 1) == '_')) keyStart--;
            String key = s.substring(keyStart, eq).trim();
            if (!key.isEmpty() && SensitiveKeys.isSensitive(key)) {
                out.append(s, i, eq + 1);
                int v = eq + 1;
                while (v < s.length() && s.charAt(v) == ' ') v++;
                if (v < s.length() && (s.charAt(v) == '"' || s.charAt(v) == '\'')) {
                    char quote = s.charAt(v);
                    int close = s.indexOf(quote, v + 1);
                    if (close > v) {
                        out.append(quote).append(MASK_TOKEN).append(quote);
                        i = close + 1;
                        continue;
                    }
                }
                int vEnd = v;
                while (vEnd < s.length() && !Character.isWhitespace(s.charAt(vEnd))
                        && s.charAt(vEnd) != ',' && s.charAt(vEnd) != ';' && s.charAt(vEnd) != ')'
                        && s.charAt(vEnd) != '\u0000') vEnd++; // \u0000 = URL 保护哨兵，绝不并入值
                out.append(MASK_TOKEN);
                i = vEnd;
                continue;
            }
            out.append(s, i, eq + 1);
            i = eq + 1;
        }
        return out.toString();
    }

    /**
     * 头值多段占位（PLUGIN-03A.3 二）：从 "header:" 后开始，把连续的空白分隔 token
     * 替换为占位符；遇到 URL 起始（token 内含 "://"）或逗号/分号即停 ——
     * URL 本体已由 URL 保护处理，避免把 host 一并吞掉。
     */
    private static String maskHeaderTokens(String text, String header) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?i)(" + java.util.regex.Pattern.quote(header) + "\\s*[:=]\\s*)").matcher(text);
        if (!m.find()) return text;
        int valueStart = m.end();
        if (valueStart >= text.length()) return text;
        StringBuilder out = new StringBuilder(text.length());
        out.append(text, 0, valueStart);
        int i = valueStart;
        while (i < text.length()) {
            while (i < text.length() && text.charAt(i) == ' ') i++;
            int tokEnd = i;
            while (tokEnd < text.length() && !Character.isWhitespace(text.charAt(tokEnd))
                    && text.charAt(tokEnd) != ',' && text.charAt(tokEnd) != ';') tokEnd++;
            if (tokEnd == i) break;
            if (text.charAt(i) == '\u0000') break; // URL 保护哨兵：URL 本体已脱敏，停止
            String token = text.substring(i, tokEnd);
            if (token.contains("://")) break; // URL 起始：交给 URL 保护
            out.append(MASK_TOKEN);
            i = tokEnd;
        }
        out.append(text, i, text.length());
        return out.toString();
    }

    private static int indexOfAny(String s, int from, char a, char b) {
        int ia = s.indexOf(a, from);
        int ib = s.indexOf(b, from);
        if (ia < 0) return ib;
        if (ib < 0) return ia;
        return Math.min(ia, ib);
    }

    private static String truncate(String s) {
        return s.length() > MAX_LENGTH ? s.substring(0, MAX_LENGTH) : s;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-';
    }
}
