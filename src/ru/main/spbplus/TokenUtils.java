package ru.main.spbplus;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Локальная проверка срока действия JWT без сетевых запросов.
 * Подпись здесь не проверяется — это задача сервера; клиенту нужно
 * лишь не принимать заведомо протухший токен из cookie/localStorage.
 */
public final class TokenUtils {
    private static final long EXP_SKEW_MS = 30_000L;
    private static final int MAX_TOKEN_LENGTH = 16 * 1024;
    private static final Pattern EXP_PATTERN =
            Pattern.compile("\"exp\"\\s*:\\s*(\\d+)");

    private TokenUtils() {}

    public static boolean isUsable(String token) {
        if (token == null) return false;
        String t = token.trim();
        if (t.length() < 8 || t.length() > MAX_TOKEN_LENGTH || !t.startsWith("eyJ")) return false;

        long exp = readExpSeconds(t);
        if (exp == -2L) return false;          // payload не декодируется
        if (exp == -1L) return true;           // поля exp нет — проверит сервер
        return exp * 1000L > System.currentTimeMillis() + EXP_SKEW_MS;
    }

    /**
     * @return exp в секундах, -1 если поля нет, -2 если токен не разобрать.
     */
    static long readExpSeconds(String jwt) {
        int firstDot = jwt.indexOf('.');
        if (firstDot <= 0) return -2L;
        int secondDot = jwt.indexOf('.', firstDot + 1);
        if (secondDot <= firstDot + 1) return -2L;

        String payload = jwt.substring(firstDot + 1, secondDot);
        byte[] decoded = decodeBase64Url(payload);
        if (decoded == null) return -2L;

        String json = new String(decoded, StandardCharsets.UTF_8);
        Matcher m = EXP_PATTERN.matcher(json);
        if (!m.find()) return -1L;
        try {
            return Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return -2L;
        }
    }

    private static byte[] decodeBase64Url(String s) {
        if (s.length() % 4 == 1) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length() * 3 / 4);
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=') break;
            int value;
            if (c >= 'A' && c <= 'Z') value = c - 'A';
            else if (c >= 'a' && c <= 'z') value = c - 'a' + 26;
            else if (c >= '0' && c <= '9') value = c - '0' + 52;
            else if (c == '-' || c == '+') value = 62;
            else if (c == '_' || c == '/') value = 63;
            else return null;

            buffer = (buffer << 6) | value;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >> bits) & 0xFF);
            }
        }
        if (bits > 0 && (buffer & ((1 << bits) - 1)) != 0) return null;
        return out.toByteArray();
    }
}
