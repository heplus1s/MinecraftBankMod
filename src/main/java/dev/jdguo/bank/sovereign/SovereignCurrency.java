package dev.jdguo.bank.sovereign;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.jdguo.bank.ledger.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

import static dev.jdguo.bank.sovereign.MacroMath.MICRO;

/** Owned by the registry. FX settlement and macro interventions share the same outstanding stock. */
public final class SovereignCurrency {
    final String currencyId;
    private String displayName;
    final UUID issuerId;
    final UUID treasuryAccountId;
    ExchangeRateRegime regime;
    String unionId;
    long pegEMicro;
    long bandHalfMicro;
    BigDecimal noteReserve = Money.ZERO;
    BigDecimal defendBudget; // null: full reserve for a hard peg, zero for managed
    BigDecimal defendBudgetRemaining = Money.ZERO;
    FreeFloatStance stance = FreeFloatStance.NEUTRAL;
    long eMicro;
    long pMicro = MICRO;
    CreditTrafficLight light = CreditTrafficLight.GREEN;
    boolean weakRejected;
    boolean depegPending;

    // M includes local account balances and market inventory. Only the latter is
    // available for interventions. Rebuild the custody subtotal from accounts on load.
    BigDecimal moneyStockM = Money.ZERO;
    BigDecimal accountStock = Money.ZERO;
    BigDecimal marketNotes = Money.ZERO;
    BigDecimal tradeVolumeY = Money.ZERO;
    BigDecimal fxFlowNet = Money.ZERO;
    BigDecimal previousM = Money.ZERO;
    BigDecimal previousY = Money.ZERO;
    long lastMacroDay = -1;
    long lastCrawlDay = -1;
    record Observation(long e, long p) {}
    final Deque<Observation> history = new ArrayDeque<>();

    SovereignCurrency(String id, UUID issuer, UUID treasury, ExchangeRateRegime regime, long peg) {
        currencyId = id;
        issuerId = issuer;
        treasuryAccountId = treasury;
        this.regime = regime;
        eMicro = pegEMicro = peg;
    }

    public String currencyId() { return currencyId; }
    public String displayName() { return displayName; }
    public void setDisplayName(String name) { displayName = name; }
    public UUID issuerId() { return issuerId; }
    public UUID treasuryAccountId() { return treasuryAccountId; }
    public ExchangeRateRegime regime() { return regime; }
    public String unionId() { return unionId; }
    public long pegEMicro() { return pegEMicro; }
    public FreeFloatStance stance() { return stance; }
    public BigDecimal noteReserve() { return noteReserve; }
    public BigDecimal defendBudgetRemaining() { return defendBudgetRemaining; }
    public BigDecimal marketNotes() { return marketNotes; }
    public BigDecimal moneyStockM() { return moneyStockM; }
    public BigDecimal tradeVolumeY() { return tradeVolumeY; }
    public BigDecimal fxFlowNet() { return fxFlowNet; }

    public boolean depegPending() { return depegPending; }
    public long lastMacroDay() { return lastMacroDay; }
    public long eMicro() { return eMicro; }
    public long pMicro() { return pMicro; }
    public CreditTrafficLight light() { return light; }
    public boolean isWeakRejected() { return weakRejected || light == CreditTrafficLight.RED; }
    public SovereignQuote quote() { return new SovereignQuote(currencyId, eMicro, pMicro, light, isWeakRejected()); }

    void adjustAccounts(BigDecimal delta) {
        accountStock = accountStock.add(delta);
        moneyStockM = moneyStockM.add(delta);
    }

    public long rMicro() {
        BigDecimal outstanding = moneyStockM.multiply(BigDecimal.valueOf(eMicro, 6)).max(Money.UNIT);
        return noteReserve.movePointRight(6).divide(outstanding, 0, RoundingMode.DOWN)
                .min(BigDecimal.valueOf(Long.MAX_VALUE)).longValueExact();
    }

    JsonObject json() {
        JsonObject row = new JsonObject();
        if (displayName != null) row.addProperty("displayName", displayName);
        row.addProperty("issuerId", issuerId.toString());
        row.addProperty("treasuryAccountId", treasuryAccountId.toString());
        row.addProperty("regime", regime.name());
        if (unionId != null) row.addProperty("unionId", unionId);
        row.addProperty("pegEMicro", pegEMicro);
        row.addProperty("bandHalfMicro", bandHalfMicro);
        row.addProperty("noteReserve", Money.stored(noteReserve));
        if (defendBudget != null) row.addProperty("defendBudget", Money.stored(defendBudget));
        row.addProperty("defendBudgetRemaining", Money.stored(defendBudgetRemaining));
        row.addProperty("stance", stance.name());
        row.addProperty("eMicro", eMicro);
        row.addProperty("pMicro", pMicro);
        row.addProperty("light", light.name());
        row.addProperty("weakRejected", weakRejected);
        row.addProperty("depegPending", depegPending);
        row.addProperty("moneyStockM", Money.stored(moneyStockM));
        row.addProperty("marketNotes", Money.stored(marketNotes));
        row.addProperty("tradeVolumeY", Money.stored(tradeVolumeY));
        row.addProperty("fxFlowNet", Money.stored(fxFlowNet));
        row.addProperty("previousM", Money.stored(previousM));
        row.addProperty("previousY", Money.stored(previousY));
        row.addProperty("lastMacroDay", lastMacroDay);
        row.addProperty("lastCrawlDay", lastCrawlDay);
        JsonArray samples = new JsonArray();
        for (Observation entry : history) {
            JsonObject sample = new JsonObject();
            sample.addProperty("eMicro", entry.e());
            sample.addProperty("pMicro", entry.p());
            samples.add(sample);
        }
        row.add("history", samples);
        return row;
    }

    static SovereignCurrency read(String id, JsonObject row) {
        var c = new SovereignCurrency(id, UUID.fromString(row.get("issuerId").getAsString()),
                UUID.fromString(row.get("treasuryAccountId").getAsString()),
                ExchangeRateRegime.valueOf(row.get("regime").getAsString()), row.get("pegEMicro").getAsBigDecimal().longValueExact());
        if (row.has("displayName") && !row.get("displayName").isJsonNull()) c.displayName = row.get("displayName").getAsString();
        if (row.has("unionId")) c.unionId = row.get("unionId").getAsString();
        c.bandHalfMicro = number(row, "bandHalfMicro", 0);
        c.noteReserve = amount(row, "noteReserve");
        if (row.has("defendBudget")) c.defendBudget = amount(row, "defendBudget");
        c.defendBudgetRemaining = amount(row, "defendBudgetRemaining");
        if (row.has("stance")) c.stance = FreeFloatStance.valueOf(row.get("stance").getAsString());
        c.eMicro = number(row, "eMicro", c.pegEMicro);
        c.pMicro = number(row, "pMicro", MICRO);
        if (row.has("light")) c.light = CreditTrafficLight.valueOf(row.get("light").getAsString());
        c.weakRejected = row.has("weakRejected") && row.get("weakRejected").getAsBoolean();
        c.depegPending = row.has("depegPending") && row.get("depegPending").getAsBoolean();
        c.moneyStockM = amount(row, "moneyStockM");
        c.marketNotes = amount(row, "marketNotes");
        c.tradeVolumeY = amount(row, "tradeVolumeY");
        c.fxFlowNet = amount(row, "fxFlowNet");
        c.previousM = amount(row, "previousM");
        c.previousY = amount(row, "previousY");
        c.lastMacroDay = number(row, "lastMacroDay", -1);
        c.lastCrawlDay = number(row, "lastCrawlDay", -1);
        if (c.pegEMicro < 1 || c.eMicro < 1 || c.pMicro < 1 || c.pMicro > Long.MAX_VALUE / 2
                || c.bandHalfMicro < 0 || c.lastMacroDay < -1 || c.lastCrawlDay < -1
                || (c.regime == ExchangeRateRegime.CURRENCY_UNION) != (c.unionId != null))
            throw new IllegalArgumentException("Invalid sovereign currency " + id);
        if (row.has("history")) for (var item : row.getAsJsonArray("history")) {
            var sample = item.getAsJsonObject();
            long e = number(sample, "eMicro", 0), p = number(sample, "pMicro", 0);
            if (e < 1 || p < 1 || c.history.size() >= 3) throw new IllegalArgumentException("Invalid price history");
            c.history.addLast(new Observation(e, p));
        }
        return c;
    }

    private static BigDecimal amount(JsonObject row, String key) {
        if (!row.has(key)) return Money.ZERO;
        BigDecimal value = row.get(key).getAsBigDecimal().setScale(Money.SCALE, RoundingMode.UNNECESSARY);
        if (value.signum() < 0 && !"fxFlowNet".equals(key)) throw new IllegalArgumentException(key);
        return value;
    }

    static long number(JsonObject row, String key, long fallback) {
        return row.has(key) ? row.get(key).getAsBigDecimal().longValueExact() : fallback;
    }
}
