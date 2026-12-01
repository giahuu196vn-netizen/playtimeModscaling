package com.example.playtimescaling;

import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Phân tích và định dạng thời gian (30m, 2h, 1d, 1h30m, 90 = 90 giây). */
public final class TimeUtil {

    private static final Pattern TOKEN = Pattern.compile("(\\d+)([smhdwSMHDW]?)");

    private TimeUtil() {
    }

    /** @return số giây, hoặc empty nếu chuỗi không hợp lệ. */
    public static OptionalLong parseSeconds(String input) {
        if (input == null || input.isBlank()) {
            return OptionalLong.empty();
        }
        String text = input.trim();
        Matcher matcher = TOKEN.matcher(text);
        long total = 0L;
        int pos = 0;
        while (pos < text.length()) {
            if (!matcher.find(pos) || matcher.start() != pos) {
                return OptionalLong.empty();
            }
            long amount;
            try {
                amount = Long.parseLong(matcher.group(1));
            } catch (NumberFormatException ex) {
                return OptionalLong.empty();
            }
            long unit = switch (matcher.group(2).toLowerCase(Locale.ROOT)) {
                case "", "s" -> 1L;
                case "m" -> 60L;
                case "h" -> 3_600L;
                case "d" -> 86_400L;
                case "w" -> 604_800L;
                default -> -1L;
            };
            if (unit < 0) {
                return OptionalLong.empty();
            }
            try {
                total = Math.addExact(total, Math.multiplyExact(amount, unit));
            } catch (ArithmeticException ex) {
                return OptionalLong.empty();
            }
            pos = matcher.end();
        }
        return OptionalLong.of(total);
    }

    /** Ví dụ: 93784 -> "1d 2h 3m 4s". */
    public static String format(long totalSeconds) {
        long seconds = Math.max(0L, totalSeconds);
        long days = seconds / 86_400L;
        long hours = (seconds % 86_400L) / 3_600L;
        long minutes = (seconds % 3_600L) / 60L;
        long secs = seconds % 60L;

        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append("d ");
        if (hours > 0) sb.append(hours).append("h ");
        if (minutes > 0) sb.append(minutes).append("m ");
        if (secs > 0 || sb.isEmpty()) sb.append(secs).append('s');
        return sb.toString().trim();
    }
}
