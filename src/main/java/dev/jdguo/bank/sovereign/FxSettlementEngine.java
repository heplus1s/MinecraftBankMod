package dev.jdguo.bank.sovereign;

import com.google.gson.JsonObject;
import dev.jdguo.bank.api.SovereignFxSettlement.FxQuote;
import dev.jdguo.bank.api.SovereignFxSettlement.SplitReceipt;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static dev.jdguo.bank.sovereign.MacroMath.MICRO;
import static dev.jdguo.bank.sovereign.SovereignCurrency.number;

/** World-local exact-output pricing and clearing. Only the owning BankBooks can publish a split. */
public final class FxSettlementEngine {
    private static final AtomicLong SERIAL = new AtomicLong();
    private static final long TTL_MS = 15_000;
    private static final BigInteger SCALE = BigInteger.valueOf(MICRO);
    private static final BigInteger PERMILLE_SCALE = SCALE.multiply(BigInteger.valueOf(1000));
    private final SovereignRegistry registry;
    private long spreadPermille = 15;
    private long slipPermille = 1;
    private BigDecimal largeThreshold = Money.parse("10000");

    // Only actual notes tendered for sovereign balances can fund the reverse leg.
    // The cumulative spread is a valuation in notes, never a second claim on central M1.
    private BigDecimal clearingNotes = Money.ZERO;
    private BigDecimal reserve = Money.ZERO;
    private BigInteger dust = BigInteger.ZERO; // millionths of a 0.0001 note ledger quantum

    public FxSettlementEngine(SovereignRegistry registry) { this.registry = registry; }
    public BigDecimal clearingNotes() { return clearingNotes; }
    public BigDecimal clearingReserve() { return reserve; }

    private static final class Rejected extends IllegalArgumentException {
        Rejected(String code) { super(code); }
    }

    private long rate(BankBooks books, String id) {
        if ("note".equals(id)) {
            var central = books.primaryVirtual();
            if (central != null && id.equals(central.id())) return MICRO;
        }
        var c = registry.find(id);
        if (c == null) throw new Rejected(books.currency(id) == null ? "unknown_currency" : "unknown_sovereign");
        if (c.isWeakRejected()) throw new Rejected("weak_currency_rejected");
        return c.eMicro();
    }

    private static BigInteger value(BigDecimal money, long rate) {
        return money.unscaledValue().multiply(BigInteger.valueOf(rate));
    }

    private record Pricing(FxQuote quote, BigDecimal principal, BigInteger remainingDust) {}

    public FxQuote quote(BankBooks books, String pay, String local, BigDecimal amount, long now) {
        return price(books, pay, local, amount, now).quote();
    }

    /**
     * Keep mid = localQuanta * eLocal in 10^-10 notes until the last division.
     * Buyer pays ceil(mid * (1 + spread + slip) / ePay). Seller gets floor(gross * (1 - tax)).
     * Tax is the exact complement. The reserve receives paid * ePay - gross * eLocal,
     * carrying sub-quantum dust across trades so a round trip cannot earn rounding gains.
     */
    private Pricing price(BankBooks books, String pay, String local, BigDecimal amount, long now) {
        if (registry.isEmpty()) throw new Rejected("unknown_sovereign");
        if (pay == null || local == null) throw new Rejected("unknown_currency");
        if (pay.equals(local)) throw new Rejected("same_currency");
        if (!SovereignRegistry.positive(amount)) throw new Rejected("bad_amount");
        long ePay = rate(books, pay), eLocal = rate(books, local);
        BigDecimal gross = Money.of(amount);
        BigInteger mid = value(gross, eLocal);
        BigInteger threshold = value(largeThreshold, MICRO);
        BigInteger markup = SCALE.multiply(BigInteger.valueOf(spreadPermille));
        if (mid.compareTo(threshold) > 0) {
            long log = MacroMath.logRatioMicro(mid.add(threshold), threshold);
            markup = markup.add(MacroMath.product(slipPermille, log));
        }
        BigInteger numerator = mid.multiply(PERMILLE_SCALE.add(markup));
        BigInteger denominator = PERMILLE_SCALE.multiply(BigInteger.valueOf(ePay));
        BigInteger paid = numerator.add(denominator).subtract(BigInteger.ONE).divide(denominator);
        BigDecimal debit = new BigDecimal(paid, Money.SCALE);
        BigInteger[] residual = value(debit, ePay).subtract(mid).add(dust).divideAndRemainder(SCALE);
        var quote = new FxQuote(pay, local, debit, gross, new BigDecimal(residual[0], Money.SCALE),
                ePay, eLocal, SERIAL.incrementAndGet(), now + TTL_MS);
        return new Pricing(quote, new BigDecimal(mid.divide(SCALE), Money.SCALE), residual[1]);
    }

    /** Validate every leg before changing the clearing side of the candidate ledger. */
    public SplitReceipt settle(BankBooks books, UUID buyer, UUID seller, UUID taxAccount,
                               String local, String pay, BigDecimal amount, BigDecimal taxRate,
                               FxQuote previous, long now) {
        long serial = previous == null ? 0 : previous.quoteSerial();
        try {
            if (buyer == null || seller == null) throw new Rejected("bad_account");
            if (taxRate == null || taxRate.signum() < 0 || taxRate.compareTo(BigDecimal.ONE) >= 0
                    || taxRate.signum() > 0 && taxAccount == null) throw new Rejected("bad_tax");
            Pricing pricing = price(books, pay, local, amount, now);
            FxQuote q = pricing.quote();
            if (previous != null) {
                if (now >= previous.expiresAtEpochMs() || !pay.equals(previous.payCurrency())
                        || !local.equals(previous.receiveCurrency()) || amount.compareTo(previous.receiveAmount()) != 0)
                    throw new Rejected("stale_quote");
                if (q.payAmount().compareTo(previous.payAmount()) > 0) throw new Rejected("slippage");
            } else {
                serial = q.quoteSerial();
            }
            var source = registry.find(pay);
            var target = registry.find(local);
            if (books.balanceExact(buyer, pay).compareTo(q.payAmount()) < 0
                    || target == null && clearingNotes.compareTo(q.receiveAmount()) < 0)
                throw new Rejected("insufficient_funds");

            BigDecimal gross = q.receiveAmount();
            BigDecimal net = gross.multiply(BigDecimal.ONE.subtract(taxRate)).setScale(Money.SCALE, RoundingMode.DOWN);
            // F tracks the converted principal on both sides. Self-conversions are pure FX, not Y.
            if (source == null) clearingNotes = clearingNotes.add(q.payAmount());
            else {
                source.adjustAccounts(q.payAmount().negate());
                source.fxFlowNet = source.fxFlowNet.subtract(pricing.principal());
            }
            if (target == null) clearingNotes = clearingNotes.subtract(gross);
            else {
                target.adjustAccounts(gross);
                target.fxFlowNet = target.fxFlowNet.add(pricing.principal());
                if (!buyer.equals(seller)) target.tradeVolumeY = target.tradeVolumeY.add(gross);
            }
            dust = pricing.remainingDust();
            reserve = reserve.add(q.spreadToReserve());
            return new SplitReceipt(true, "ok", "FX settled", q.payAmount(), net, gross.subtract(net),
                    q.spreadToReserve(), pay, local, serial);
        } catch (Rejected rejected) {
            return SplitReceipt.failed(rejected.getMessage(), rejected.getMessage(), pay, local, serial);
        }
    }

    public void write(JsonObject root) {
        if (registry.isEmpty()) return;
        root.addProperty("fxSpreadPermille", spreadPermille);
        root.addProperty("fxLargeThreshold", Money.stored(largeThreshold));
        root.addProperty("slipPermille", slipPermille);
        root.addProperty("fxClearingNotes", Money.stored(clearingNotes));
        root.addProperty("fxClearingReserve", Money.stored(reserve));
        root.addProperty("fxClearingDust", dust);
    }

    public void read(JsonObject root) {
        if (registry.isEmpty()) return;
        spreadPermille = number(root, "fxSpreadPermille", spreadPermille);
        slipPermille = number(root, "slipPermille", slipPermille);
        largeThreshold = money(root, "fxLargeThreshold", largeThreshold);
        clearingNotes = money(root, "fxClearingNotes", Money.ZERO);
        reserve = money(root, "fxClearingReserve", Money.ZERO);
        dust = BigInteger.valueOf(number(root, "fxClearingDust", 0));
        if (spreadPermille < 10 || spreadPermille > 20 || slipPermille < 0 || largeThreshold.signum() <= 0
                || clearingNotes.signum() < 0 || reserve.signum() < 0 || dust.signum() < 0 || dust.compareTo(SCALE) >= 0)
            throw new IllegalArgumentException("Invalid FX clearing snapshot");
    }

    private static BigDecimal money(JsonObject root, String key, BigDecimal fallback) {
        return root.has(key) ? root.get(key).getAsBigDecimal().setScale(Money.SCALE, RoundingMode.UNNECESSARY) : fallback;
    }
}
