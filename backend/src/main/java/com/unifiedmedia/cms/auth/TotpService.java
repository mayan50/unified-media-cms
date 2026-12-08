package com.unifiedmedia.cms.auth;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;
import java.util.OptionalLong;

/**
 * 标准 RFC 6238 TOTP 实现（HmacSHA1、6 位数字、30 秒步长、±1 窗口容差）。
 * 兼容 Apple 密码、Google Authenticator、1Password、Bitwarden、Microsoft Authenticator。
 */
public final class TotpService {
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int SECRET_BYTES = 20; // 160-bit RFC 4226 推荐长度
    private static final long PERIOD_SECONDS = 30L;
    private static final int DIGITS = 6;
    private static final int ALLOWED_DRIFT_STEPS = 1;
    private static final SecureRandom RANDOM = new SecureRandom();

    private TotpService() {}

    public static String generateBase32Secret() {
        byte[] raw = new byte[SECRET_BYTES];
        RANDOM.nextBytes(raw);
        return encodeBase32(raw);
    }

    public static String buildOtpAuthUri(String issuer, String username, String base32Secret) {
        String safeIssuer = issuer == null || issuer.isBlank() ? "UnifiedMediaCMS" : issuer.trim();
        String label = urlEncode(safeIssuer) + ":" + urlEncode(username.trim());
        return "otpauth://totp/" + label
                + "?secret=" + urlEncode(base32Secret)
                + "&issuer=" + urlEncode(safeIssuer)
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + PERIOD_SECONDS;
    }

    /**
     * 校验 6 位 TOTP 验证码并返回命中的时间步长（用于持久化防 30s 内同码重放）。
     * 若 {@code lastUsedStep != null}，则任何 {@code <= lastUsedStep} 的步长一律拒绝。
     */
    public static OptionalLong verifyCode(String base32Secret, String code, Instant now, Long lastUsedStep) {
        if (base32Secret == null || base32Secret.isBlank() || code == null) return OptionalLong.empty();
        String normalized = code.replaceAll("[\\s-]+", "");
        if (!normalized.matches("\\d{" + DIGITS + "}")) return OptionalLong.empty();
        byte[] key;
        try {
            key = decodeBase32(base32Secret);
        } catch (IllegalArgumentException invalid) {
            return OptionalLong.empty();
        }
        long currentStep = Math.floorDiv(now.getEpochSecond(), PERIOD_SECONDS);
        byte[] inputBytes = normalized.getBytes(StandardCharsets.US_ASCII);
        for (long delta = -ALLOWED_DRIFT_STEPS; delta <= ALLOWED_DRIFT_STEPS; delta++) {
            long step = currentStep + delta;
            if (step < 0) continue;
            if (lastUsedStep != null && step <= lastUsedStep) continue;
            String expected = generateCodeForStep(key, step);
            if (MessageDigest.isEqual(inputBytes, expected.getBytes(StandardCharsets.US_ASCII))) {
                return OptionalLong.of(step);
            }
        }
        return OptionalLong.empty();
    }

    public static String generateCode(String base32Secret, Instant now) {
        long step = Math.floorDiv(now.getEpochSecond(), PERIOD_SECONDS);
        return generateCodeForStep(decodeBase32(base32Secret), step);
    }

    static String generateCodeForStep(byte[] key, long step) {
        try {
            byte[] counter = ByteBuffer.allocate(8).putLong(step).array();
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(counter);
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            int otp = binary % 1_000_000;
            return String.format(Locale.ROOT, "%06d", otp);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("TOTP 计算失败", e);
        }
    }

    static String encodeBase32(byte[] data) {
        StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                bitsLeft -= 5;
                out.append(BASE32_ALPHABET.charAt((buffer >> bitsLeft) & 0x1F));
            }
        }
        if (bitsLeft > 0) {
            out.append(BASE32_ALPHABET.charAt((buffer << (5 - bitsLeft)) & 0x1F));
        }
        return out.toString();
    }

    static byte[] decodeBase32(String base32) {
        String clean = base32.trim().replaceAll("[\\s=-]+", "").toUpperCase(Locale.ROOT);
        if (clean.isEmpty()) throw new IllegalArgumentException("Base32 密钥为空");
        ByteArrayOutputStream out = new ByteArrayOutputStream((clean.length() * 5) / 8);
        int buffer = 0;
        int bitsLeft = 0;
        for (int i = 0; i < clean.length(); i++) {
            int val = BASE32_ALPHABET.indexOf(clean.charAt(i));
            if (val < 0) throw new IllegalArgumentException("Base32 字符非法");
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                out.write((buffer >> bitsLeft) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
