package dev.jdguo.bank.ledger;

import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;

/** Server-owned, immutable preview. No preview mutates the live books. */
public record CentralAdjustment(boolean allowed, String reason, String mode, String direction,
        String currency, BigInteger amount, BigDecimal target, BigDecimal reserveBefore, BigDecimal reserveAfter,
        BigDecimal treasuryBefore, BigDecimal treasuryAfter, String fingerprint,
        CentralChannel channel, CentralDashboard before, CentralDashboard after) {
    private static final UUID OPERATOR = new UUID(0, 0);

    public BigDecimal rateBefore() { return before == null ? null : before.officialRate(); }
    public BigDecimal rateAfter() { return after == null ? null : after.officialRate(); }
    public BigDecimal liabilitiesBefore() { return before == null ? null : before.liabilities(); }
    public BigDecimal liabilitiesAfter() { return after == null ? null : after.liabilities(); }

    /** Keep existing quantity and reserve packets compatible. */
    public static CentralAdjustment preview(BankBooks books, String mode, String option, String input) {
        if ("reserve".equals(mode)) return preview(books, CentralChannel.FX_DEFEND_SELL, option, input);
        if ("quantity".equals(mode)) {
            if ("increase".equals(option)) return preview(books, CentralChannel.FISCAL_INFRA, input);
            if ("decrease".equals(option)) return preview(books, CentralChannel.TAX_SURPLUS_BURN, input);
        }
        return denied("未知管理模式");
    }

    public static CentralAdjustment preview(BankBooks books, CentralChannel channel, String input) {
        return preview(books, channel, "diamond", input);
    }

    public static CentralAdjustment preview(BankBooks books, CentralChannel channel, String metal, String input) {
        if (channel == null) return denied("未知调节渠道");
        boolean reserve = channel == CentralChannel.FX_DEFEND_SELL;
        String mode = reserve ? "reserve" : "quantity";
        if (input == null || input.length() > 35) return denied("无效数值");
        // UI uses ordinary decimal notation. Reject exponents before BigDecimal parsing:
        // significant-digit precision alone does not bound exponent-driven allocations.
        if ("quantity".equals(mode) && !input.matches("[0-9]{1,31}")) return denied("请输入正整数数量");
        if ("reserve".equals(mode) && !input.matches("[0-9]{1,26}(\\.[0-9]{1,4})?"))
            return denied("目标汇率需使用普通数值，整数最多 26 位、小数最多 4 位");
        BankBooks sim = books.copyExact();
        String note = sim.primaryVirtual() == null ? null : sim.primaryVirtual().id();
        if (note == null) return denied("未配置央行券");
        CentralDashboard before = CentralDashboard.of(sim);
        BigInteger amount; String currency, direction; BigDecimal target = null;
        try {
            if (!reserve) {
                amount = new BigInteger(input);
                if (amount.signum() <= 0 || amount.bitLength() > 100)
                    return denied("请输入有效正整数数量");
                currency = note;
                direction = channel == CentralChannel.FISCAL_INFRA ? "increase" : "decrease";
            } else {
                currency = metal;
                if (!"diamond".equals(currency) && !"copper".equals(currency)) return denied("请选择钻石或铜锭准备金");
                target = new BigDecimal(input);
                if (target.signum() <= 0 || target.scale() > Money.SCALE || target.precision() > 30 || before.liabilities().signum() <= 0)
                    return denied("目标必须为正数、最多四位小数，且已有央行券发行量");
                BigInteger signed = solve(sim, currency, target, note);
                if (signed == null) return denied("当前资金或整数实物精度无法可靠接近目标；不会动用玩家保管款");
                if (signed.signum() == 0) return denied("当前汇率已是该目标下最接近的整数实物结果，无需划转");
                direction = signed.signum() > 0 ? "increase" : "decrease";
                amount = signed.abs();
                // Solver leaves its private simulation at an arbitrary candidate. Reset before final quote.
                sim = books.copyExact();
            }
        } catch (RuntimeException invalid) { return denied("请输入有效的数量或目标汇率"); }
        BigDecimal reserveBefore = sim.supply(currency).reserveExact();
        BigDecimal treasuryBefore = sim.treasuryExact(currency);
        TxResult result = apply(sim, mode, direction, currency, amount);
        if (!result.success()) return denied(result.message());
        String reason = switch (channel) {
            case FISCAL_INFRA -> "无抵押增发至央行自有储蓄，可用于拨款。玩家余额和实物准备金不变。";
            case TAX_SURPLUS_BURN -> "仅销毁央行自有储蓄中的央行券。";
            case OMO_BUYBACK -> "本期仅回收央行自有储蓄中的央行券，不与其他账户成交。";
            case FX_DEFEND_SELL -> "整件划转，目标误差上限为 1%（最低一个报价精度）。发行量不变。";
        };
        return new CentralAdjustment(true, reason, mode, direction, currency, amount, target,
                reserveBefore, sim.supply(currency).reserveExact(), treasuryBefore, sim.treasuryExact(currency),
                books.centralPolicyFingerprint(), channel, before, CentralDashboard.of(sim));
    }

    /** Searches real quote results, including copper/diamond quote feedback; never assumes fixed metal prices. */
    private static BigInteger solve(BankBooks sim, String currency, BigDecimal target, String note) {
        BigInteger low = sim.supply(currency).freeReserve().negate(), high = Money.units(sim.treasuryExact(currency));
        if (low.bitLength() > 100 || high.bitLength() > 100) return null;
        Evaluator e = new Evaluator(sim, currency, note);
        BigInteger previousX = null; BigDecimal previous = null;
        BigInteger best = null; BigDecimal bestError = null;
        // Include zero to avoid losing a bracket around a narrow feasible region.
        java.util.TreeSet<BigInteger> samples = new java.util.TreeSet<>(); samples.add(BigInteger.ZERO);
        for (int i=0;i<=64;i++) samples.add(low.add(high.subtract(low).multiply(BigInteger.valueOf(i)).divide(BigInteger.valueOf(64))));
        for (BigInteger x : samples) {
            BigDecimal rate = e.at(x);
            if (rate == null) { previousX = null; previous = null; continue; }
            if (rate.compareTo(target) == 0) return x;
            if (previous != null && previous.compareTo(target) != rate.compareTo(target)) {
                BigInteger a = previousX, b = x; BigDecimal ar = previous, br = rate;
                while (b.subtract(a).compareTo(BigInteger.ONE) > 0) {
                    BigInteger mid = a.add(b).shiftRight(1); BigDecimal mr = e.at(mid);
                    if (mr == null) { a = null; break; } // Never bridge an invalid quote region.
                    if (mr.compareTo(target) == 0) return mid;
                    if (mr.compareTo(target) == ar.compareTo(target)) { a = mid; ar = mr; } else { b = mid; br = mr; }
                }
                if (a != null) {
                    BigDecimal ae = ar.subtract(target).abs(), be = br.subtract(target).abs();
                    BigInteger candidate = ae.compareTo(be) <= 0 ? a : b;
                    BigDecimal error = ae.min(be);
                    if (bestError == null || error.compareTo(bestError) < 0) { best=candidate; bestError=error; }
                }
            }
            previousX = x; previous = rate;
        }
        // Quote discontinuities must not be mistaken for a reachable target. A whole-item
        // result may differ slightly; require it to be within 1% (or one quote tick).
        BigDecimal tolerance = target.multiply(new BigDecimal("0.01")).max(Money.UNIT);
        return bestError != null && bestError.compareTo(tolerance) <= 0 ? best : null;
    }
    private static final class Evaluator {
        final BankBooks sim; final String currency, note; BigInteger at = BigInteger.ZERO;
        Evaluator(BankBooks sim, String currency, String note) { this.sim=sim; this.currency=currency; this.note=note; }
        BigDecimal at(BigInteger position) {
            BigInteger delta = position.subtract(at);
            if (delta.signum() != 0) {
                TxResult r = sim.transferReserve(currency, new BigDecimal(delta.abs()), delta.signum()>0);
                if (!r.success()) return null;
                at = position;
            }
            return sim.unitsPer("diamond", note);
        }
    }
    private static TxResult apply(BankBooks b, String mode, String direction, String currency, BigInteger amount) {
        if ("reserve".equals(mode)) return b.transferReserve(currency, new BigDecimal(amount), "increase".equals(direction));
        return "increase".equals(direction) ? b.creditUnbacked(OPERATOR,currency,amount) : b.retire(OPERATOR,currency,amount);
    }
    public TxResult confirm(BankBooks b) {
        if (!allowed || !fingerprint.equals(b.centralPolicyFingerprint()))
            return TxResult.fail("stale_preview", "账本已变化，请重新预览");
        CentralAdjustment fresh = preview(b, channel, currency,
                target == null ? amount.toString() : target.toPlainString());
        if (!equals(fresh)) return TxResult.fail("stale_preview", "操作结果已变化，请重新预览");
        return apply(b, mode, direction, currency, amount);
    }

    private static CentralAdjustment denied(String reason) {
        return new CentralAdjustment(false, reason, "", "", "", BigInteger.ZERO, null,
                null, null, null, null, "", null, null, null);
    }

    public JsonObject json() {
        JsonObject j = new JsonObject();
        j.addProperty("allowed", allowed);
        j.addProperty("reason", reason);
        j.addProperty("mode", mode);
        j.addProperty("direction", direction);
        j.addProperty("currency", currency);
        j.addProperty("amount", amount.toString());
        if (allowed) {
            j.addProperty("channel", channel.name());
            j.add("before", before.json());
            j.add("after", after.json());
            add(j, "target", target);
            add(j, "rateBefore", rateBefore());
            add(j, "rateAfter", rateAfter());
            add(j, "reserveBefore", reserveBefore);
            add(j, "reserveAfter", reserveAfter);
            add(j, "treasuryBefore", treasuryBefore);
            add(j, "treasuryAfter", treasuryAfter);
            add(j, "liabilitiesBefore", liabilitiesBefore());
            add(j, "liabilitiesAfter", liabilitiesAfter());
        }
        return j;
    }

    private static void add(JsonObject j, String key, BigDecimal value) {
        if (value != null) j.addProperty(key, Money.stored(value));
    }
}
