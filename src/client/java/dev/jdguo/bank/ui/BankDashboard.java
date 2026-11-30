package dev.jdguo.bank.ui;

import java.math.BigDecimal;
import java.util.function.ToIntFunction;

/** Screen layout and local amount editing. Neither operation sends anything to the server. */
final class BankDashboard {
    static BankLayout.Box viewport(int width, int height) {
        int w = Math.min(650, Math.max(0, width - 16));
        int top = BankLayout.contentTop() + 15;
        return new BankLayout.Box("柜台总览", (width - w) / 2, top, w,
                Math.max(0, BankLayout.contentBottom(height) - top));
    }

    static String shorten(String full, int pixels, ToIntFunction<String> width) {
        if (full == null || pixels <= 0) return "";
        if (width.applyAsInt(full) <= pixels) return full;
        if (width.applyAsInt("…") > pixels) return "";
        int end = full.length();
        while (end > 0) {
            end = full.offsetByCodePoints(end, -1);
            String candidate = full.substring(0, end) + "…";
            if (width.applyAsInt(candidate) <= pixels) return candidate;
        }
        return "…";
    }

    static String add(String draft, String increment) {
        BigDecimal value = number(draft);
        BigDecimal step = number(increment);
        if (step == null) return draft;
        var next = (value == null ? BigDecimal.ZERO : value).add(step).stripTrailingZeros().toPlainString();
        return number(next) == null ? draft : next;
    }

    static BigDecimal number(String raw) {
        if (raw == null || !raw.trim().matches("[0-9]{1,24}(\\.[0-9]{1,4})?")) return null;
        return new BigDecimal(raw.trim());
    }
}
