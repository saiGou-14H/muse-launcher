package com.seekstars.muselauncher;

import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** TOTP（RFC 6238，HMAC-SHA1 / 30 秒 / 6 位）工具，纯 Java，可单元测试。 */
public final class TotpHelper {

    private static final int DEFAULT_DIGITS = 6;
    private static final int PERIOD_SECONDS = 30;
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private TotpHelper() {
    }

    /** 归一化 Base32 secret：支持 otpauth:// URI、小写、空格、短横线；非法字符原样保留用于校验。 */
    public static String normalizeSecret(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.regionMatches(true, 0, "otpauth://", 0, "otpauth://".length())) {
            int start = s.indexOf("secret=");
            if (start >= 0) {
                int from = start + "secret=".length();
                int end = s.indexOf('&', from);
                s = end >= 0 ? s.substring(from, end) : s.substring(from);
                try {
                    s = URLDecoder.decode(s, StandardCharsets.UTF_8.name());
                } catch (Exception ignored) {
                }
            }
        }
        s = s.replace(" ", "")
                .replace("-", "")
                .replace("\t", "")
                .replace("\n", "")
                .replace("\r", "")
                .toUpperCase(Locale.ROOT);
        while (s.endsWith("=")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** 是否是可用的 Base32 secret（校验字符集与长度）。 */
    public static boolean isValidSecret(String raw) {
        String s = normalizeSecret(raw);
        if (s.length() < 8) return false;
        int rem = s.length() % 8;
        if (rem == 1 || rem == 3 || rem == 6) return false;
        for (int i = 0; i < s.length(); i++) {
            if (BASE32_ALPHABET.indexOf(s.charAt(i)) < 0) return false;
        }
        return base32Decode(s).length > 0;
    }

    /** 当前默认 6 位 TOTP 验证码；secret 非法或计算失败返回空串。 */
    public static String currentCode(String secret) {
        return currentCode(secret, DEFAULT_DIGITS);
    }

    /** 当前指定位数 TOTP 验证码；兼容服务端 1–9 位 code_length。 */
    public static String currentCode(String secret, int digits) {
        return generate(secret, System.currentTimeMillis() / 1000L, digits);
    }

    /** 指定 Unix 秒时间生成默认 6 位 TOTP 验证码；secret 非法或计算失败返回空串。 */
    public static String generate(String secret, long epochSeconds) {
        return generate(secret, epochSeconds, DEFAULT_DIGITS);
    }

    /** 指定 Unix 秒时间与位数生成 TOTP 验证码；secret 非法或计算失败返回空串。 */
    public static String generate(String secret, long epochSeconds, int digits) {
        int width = Math.max(1, Math.min(9, digits));
        String normalized = normalizeSecret(secret);
        if (!isValidSecret(normalized)) return "";
        try {
            byte[] key = base32Decode(normalized);
            long counter = Math.max(0L, epochSeconds) / PERIOD_SECONDS;
            byte[] message = new byte[8];
            for (int i = 7; i >= 0; i--) {
                message[i] = (byte) (counter & 0xffL);
                counter >>= 8;
            }
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(message);
            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24)
                    | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8)
                    | (hash[offset + 3] & 0xff);
            int modulo = 1;
            for (int i = 0; i < width; i++) modulo *= 10;
            int code = binary % modulo;
            return String.format(Locale.ROOT, "%0" + width + "d", code);
        } catch (Exception e) {
            return "";
        }
    }

    /** 当前验证码剩余秒数（0–29），供界面展示。 */
    public static int secondsRemaining() {
        long now = System.currentTimeMillis() / 1000L;
        return (int) (PERIOD_SECONDS - (now % PERIOD_SECONDS));
    }

    private static byte[] base32Decode(String value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0;
        int bitsLeft = 0;
        for (int i = 0; i < value.length(); i++) {
            int val = BASE32_ALPHABET.indexOf(value.charAt(i));
            if (val < 0) return new byte[0];
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                out.write((buffer >> bitsLeft) & 0xff);
            }
        }
        return out.toByteArray();
    }
}
