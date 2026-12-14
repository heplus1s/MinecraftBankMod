package dev.jdguo.bank.sovereign;

import com.google.gson.JsonObject;
import dev.jdguo.bank.ledger.Money;
import dev.jdguo.bank.ledger.TxResult;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static dev.jdguo.bank.sovereign.ExchangeRateRegime.CURRENCY_UNION;
import static dev.jdguo.bank.sovereign.SovereignCurrency.number;

/** World-local sovereign subledger. Its only live owner is BankBooks. */
public final class SovereignRegistry {
    private final Map<String, SovereignCurrency> currencies = new LinkedHashMap<>();
    private final Map<String, CurrencyUnion> unions = new LinkedHashMap<>();
    // Funding moves existing claims into the registry. Daily interventions only redistribute them.
    // Keep central M1 reads independent of the number of sovereign currencies.
    private BigDecimal noteClaims = Money.ZERO;
    private long lastDay = -1;
    private MacroPolicy policy = MacroPolicy.DEFAULT;

    public SovereignCurrency find(String id) { return currencies.get(id); }
    public boolean isEmpty() { return currencies.isEmpty(); }

    /** Restore the non-intervenable component of M without issuing the same balances again. */
    public void restoreAccount(Map<String, BigDecimal> balances) {
        if (currencies.isEmpty()) return;
        balances.forEach((id, amount) -> {
            var c = find(id);
            if (c == null) return;
            c.accountStock = c.accountStock.add(amount);
            if (amount.signum() < 0 || c.accountStock.compareTo(c.moneyStockM) > 0)
                throw new IllegalArgumentException("Invalid sovereign account stock " + id);
        });
    }

    public CurrencyUnion union(String id) { return unions.get(id); }
    public boolean due(long day) { return !currencies.isEmpty() && day > lastDay; }
    public List<SovereignQuote> quotes() {
        if (currencies.isEmpty()) return List.of();
        return currencies.values().stream().map(SovereignCurrency::quote).toList();
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9_]{1,32}");
    }

    public TxResult register(UUID issuer, UUID treasury, String id, ExchangeRateRegime regime, long peg) {
        if (!validId(id) || issuer == null || treasury == null || regime == null || peg < 1)
            return TxResult.fail("invalid_sovereign", "Invalid currency identity or initial rate");
        if ("note".equals(id) || currencies.containsKey(id))
            return TxResult.fail("currency_conflict", "Currency id already in use");
        if (regime == CURRENCY_UNION)
            return TxResult.fail("union_required", "Join a union with a registered lead");
        currencies.put(id, new SovereignCurrency(id, issuer, treasury, regime, peg));
        return TxResult.ok(BigInteger.ZERO, "Sovereign currency registered");
    }

    public TxResult configure(String id, ExchangeRateRegime regime, long peg, long band,
                              FreeFloatStance stance, BigDecimal dailyBudget) {
        var c = find(id);
        if (c == null) return unknown();
        if (c.regime == CURRENCY_UNION) return locked();
        if (regime == null || regime == CURRENCY_UNION || peg < 1 || band < 0 || stance == null
                || dailyBudget != null && (dailyBudget.signum() < 0 || dailyBudget.scale() > Money.SCALE))
            return TxResult.fail("invalid_policy", "Invalid sovereign monetary policy");
        if (regime != c.regime) {
            c.depegPending = false;
            c.lastCrawlDay = -1;
        }
        c.regime = regime;
        c.pegEMicro = peg;
        c.bandHalfMicro = band;
        c.stance = stance;
        c.defendBudget = dailyBudget == null ? null : Money.of(dailyBudget);
        return TxResult.ok(BigInteger.ZERO, "Sovereign policy updated");
    }

    public TxResult join(String unionId, String leadId, String memberId) {
        var lead = find(leadId);
        var member = find(memberId);
        if (lead == null || member == null) return unknown();
        if (!validId(unionId) || lead == member) return TxResult.fail("invalid_union", "Invalid union");
        if (lead.regime == CURRENCY_UNION || member.regime == CURRENCY_UNION) return locked();
        var existing = unions.get(unionId);
        if (existing != null && !existing.leadCurrencyId().equals(leadId)) return locked();
        for (var u : unions.values()) {
            if (u.leadCurrencyId().equals(memberId)) return locked();
            if (u.leadCurrencyId().equals(leadId) && !u.unionId().equals(unionId)) return locked();
        }
        unions.putIfAbsent(unionId, new CurrencyUnion(unionId, leadId, lead.eMicro));
        member.regime = CURRENCY_UNION;
        member.unionId = unionId;
        member.depegPending = false;
        member.history.clear();
        SovereignMacroEngine.follow(member, lead);
        return TxResult.ok(BigInteger.ZERO, "Currency joined union");
    }

    private static TxResult locked() {
        return TxResult.fail("union_locked", "Only the union lead controls monetary policy");
    }

    public static TxResult unknown() {
        return TxResult.fail("unknown_sovereign", "Unknown sovereign currency");
    }

    public static boolean positive(BigDecimal amount) {
        return amount != null && amount.signum() > 0 && amount.scale() <= Money.SCALE;
    }

    /** Both kinds of note funding must already have been debited from a book account. */
    public void receiveNotes(String id, BigDecimal amount, boolean reserve) {
        var c = find(id);
        if (reserve) {
            c.noteReserve = c.noteReserve.add(amount);
        } else {
            c.marketNotes = c.marketNotes.add(amount);
            c.fxFlowNet = c.fxFlowNet.add(amount);
        }
        noteClaims = noteClaims.add(amount);
    }

    public BigDecimal noteClaims() { return noteClaims; }

    private BigDecimal sumClaims() {
        BigDecimal total = Money.ZERO;
        for (var c : currencies.values()) total = total.add(c.noteReserve).add(c.marketNotes);
        return total;
    }

    public TxResult issueToMarket(String id, BigDecimal amount) {
        var c = find(id);
        if (c == null) return unknown();
        if (!positive(amount)) return TxResult.fail("bad_amount", "Invalid issue");
        c.moneyStockM = c.moneyStockM.add(amount);
        return TxResult.ok(Money.units(amount), "Local market circulation increased");
    }

    /** Pure FX never contributes to real trade. Outflow is a signed pressure signal, not another debit. */
    public TxResult recordActivity(String id, BigDecimal trade, BigDecimal outflow) {
        var c = find(id);
        if (c == null) return unknown();
        if (trade.signum() < 0 || outflow.signum() < 0 || trade.scale() > Money.SCALE || outflow.scale() > Money.SCALE)
            return TxResult.fail("bad_amount", "Invalid activity");
        c.tradeVolumeY = c.tradeVolumeY.add(trade);
        c.fxFlowNet = c.fxFlowNet.subtract(outflow);
        return TxResult.ok(BigInteger.ZERO, "Recorded macro activity");
    }

    public TxResult run(long day) {
        if (!due(day)) return TxResult.fail("no_change", "No sovereign macro day due");
        Map<String, List<SovereignCurrency>> groups = new LinkedHashMap<>();
        for (var c : currencies.values()) {
            if (c.regime != CURRENCY_UNION) groups.put(c.currencyId, new ArrayList<>(List.of(c)));
        }
        for (var c : currencies.values()) {
            if (c.regime == CURRENCY_UNION) groups.get(unions.get(c.unionId).leadCurrencyId()).add(c);
        }
        for (var group : groups.values()) SovereignMacroEngine.run(day, group.get(0), group, policy);
        if (sumClaims().compareTo(noteClaims) != 0) throw new IllegalStateException("Sovereign note claims diverged");
        unions.replaceAll((id, u) -> new CurrencyUnion(id, u.leadCurrencyId(), find(u.leadCurrencyId()).eMicro));
        lastDay = day;
        return TxResult.ok(BigInteger.ZERO, "Sovereign macro day closed");
    }

    public void write(JsonObject root) {
        if (currencies.isEmpty()) return;
        root.addProperty("sovereignLedgerVersion", 1);
        root.addProperty("lastSovereignMacroDay", lastDay);
        JsonObject settings = new JsonObject();
        settings.addProperty("kMMicro", policy.kMMicro());
        settings.addProperty("kYMicro", policy.kYMicro());
        settings.addProperty("kFMicro", policy.kFMicro());
        settings.addProperty("alphaMicro", policy.alphaMicro());
        settings.addProperty("kPMicro", policy.kPMicro());
        settings.addProperty("crawlDays", policy.crawlDays());
        root.add("sovereignMacroPolicy", settings);
        JsonObject rows = new JsonObject();
        currencies.forEach((id, c) -> rows.add(id, c.json()));
        root.add("sovereignCurrencies", rows);
        JsonObject shared = new JsonObject();
        unions.forEach((id, u) -> {
            JsonObject row = new JsonObject();
            row.addProperty("leadCurrencyId", u.leadCurrencyId());
            row.addProperty("sharedEMicro", u.sharedEMicro());
            shared.add(id, row);
        });
        root.add("currencyUnions", shared);
    }

    public void read(JsonObject root, Set<String> reserved) {
        if (!root.has("sovereignCurrencies")) return;
        var rows = root.getAsJsonObject("sovereignCurrencies");
        if (rows.size() == 0) return;
        lastDay = number(root, "lastSovereignMacroDay", -1);
        if (lastDay < -1 || number(root, "sovereignLedgerVersion", 1) != 1)
            throw new IllegalArgumentException("Invalid sovereign ledger version or day");
        if (root.has("sovereignMacroPolicy")) {
            var settings = root.getAsJsonObject("sovereignMacroPolicy");
            var d = MacroPolicy.DEFAULT;
            policy = new MacroPolicy(number(settings, "kMMicro", d.kMMicro()), number(settings, "kYMicro", d.kYMicro()),
                    number(settings, "kFMicro", d.kFMicro()), number(settings, "alphaMicro", d.alphaMicro()),
                    number(settings, "kPMicro", d.kPMicro()), Math.toIntExact(number(settings, "crawlDays", d.crawlDays())));
        }
        for (var entry : rows.entrySet()) {
            String id = entry.getKey();
            if (!validId(id) || reserved.contains(id) || "note".equals(id))
                throw new IllegalArgumentException("Conflicting sovereign currency " + id);
            var c = SovereignCurrency.read(id, entry.getValue().getAsJsonObject());
            if (c.lastMacroDay != -1 && c.lastMacroDay != lastDay) throw new IllegalArgumentException("Inconsistent macro day");
            currencies.put(id, c);
        }
        noteClaims = sumClaims();
        if (root.has("currencyUnions")) {
            Set<String> leads = new java.util.HashSet<>();
            for (var entry : root.getAsJsonObject("currencyUnions").entrySet()) {
                var row = entry.getValue().getAsJsonObject();
                var lead = find(row.get("leadCurrencyId").getAsString());
                if (!validId(entry.getKey()) || lead == null || lead.regime == CURRENCY_UNION
                        || !leads.add(lead.currencyId) || number(row, "sharedEMicro", lead.eMicro) != lead.eMicro)
                    throw new IllegalArgumentException("Invalid union lead");
                unions.put(entry.getKey(), new CurrencyUnion(entry.getKey(), lead.currencyId, lead.eMicro));
            }
        }
        for (var c : currencies.values()) {
            if (c.regime != CURRENCY_UNION) continue;
            var union = unions.get(c.unionId);
            if (union == null) throw new IllegalArgumentException("Unknown currency union");
            SovereignMacroEngine.follow(c, find(union.leadCurrencyId()));
        }
    }
}
