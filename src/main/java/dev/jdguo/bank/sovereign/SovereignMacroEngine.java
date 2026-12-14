package dev.jdguo.bank.sovereign;

import dev.jdguo.bank.ledger.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;

import static dev.jdguo.bank.sovereign.ExchangeRateRegime.*;
import static dev.jdguo.bank.sovereign.MacroMath.*;

/** One invocation per independent currency or union, only at a world-day boundary. */
public final class SovereignMacroEngine {
    private SovereignMacroEngine() {}

    static void run(long day, SovereignCurrency lead, List<SovereignCurrency> group, MacroPolicy policy) {
        BigDecimal m = Money.ZERO, y = Money.ZERO, flow = Money.ZERO;
        BigDecimal previousM = Money.ZERO, previousY = Money.ZERO;
        for (var c : group) {
            m = m.add(c.moneyStockM);
            y = y.add(c.tradeVolumeY);
            flow = flow.add(c.fxFlowNet);
            previousM = previousM.add(c.previousM);
            previousY = previousY.add(c.previousY);
        }
        long old = lead.eMicro;
        long ema = ema(old, growth(m, previousM), growth(y, previousY),
                flowDamp(flow, y.multiply(BigDecimal.valueOf(old, 6))), policy);

        // A daily ceiling authorizes use of already segregated notes only.
        lead.defendBudgetRemaining = lead.defendBudget == null
                ? (lead.regime == HARD_PEG ? lead.noteReserve : Money.ZERO) : lead.defendBudget;
        long next = switch (lead.regime) {
            case HARD_PEG -> hardPeg(lead, group, ema, m, flow);
            case MANAGED_FLOAT -> managed(lead, group, ema, m, flow, day, policy.crawlDays());
            case FREE_FLOAT -> floating(lead, ema);
            case CURRENCY_UNION -> throw new IllegalStateException("Union member cannot price independently");
        };
        long p = price(lead.pMicro, old, next, y, previousY, policy.kPMicro());
        updateCredit(lead, next, p);
        lead.eMicro = next;
        lead.pMicro = p;
        for (var c : group) {
            if (c != lead) follow(c, lead);
            // Close after intervention, so today's mint/burn is not a second shock tomorrow.
            c.previousM = c.moneyStockM;
            c.previousY = c.tradeVolumeY;
            c.tradeVolumeY = c.fxFlowNet = Money.ZERO;
            c.lastMacroDay = day;
        }
    }

    static void follow(SovereignCurrency member, SovereignCurrency lead) {
        member.eMicro = lead.eMicro;
        member.pMicro = lead.pMicro;
        member.weakRejected = lead.weakRejected;
        member.light = lead.light;
    }

    private static long growth(BigDecimal current, BigDecimal previous) {
        return logRatioMicro(current.add(BigDecimal.ONE).unscaledValue(),
                previous.add(BigDecimal.ONE).unscaledValue());
    }

    private static long floating(SovereignCurrency c, long ema) {
        long delta = clamp(ema - c.eMicro, fraction(c.eMicro, 5, 100));
        // §2.5 applies stance AFTER the neutral cap. Three war-deficit cuts can exceed 20%.
        long adjusted = switch (c.stance) {
            case TIGHT -> delta / 2;
            case NEUTRAL -> delta;
            case LOOSE -> fraction(delta, 5, 4);
            case WAR_DEFICIT -> delta < 0 ? fraction(delta, 3, 2) : delta / 2;
        };
        return rate(BigInteger.valueOf(c.eMicro).add(BigInteger.valueOf(adjusted)));
    }

    private static long clamp(long delta, long limit) {
        return Math.max(-limit, Math.min(limit, delta));
    }

    private static long hardPeg(SovereignCurrency c, List<SovereignCurrency> group,
                                long ema, BigDecimal m, BigDecimal flow) {
        long peg = c.pegEMicro;
        if (ema > peg || ema == peg && flow.signum() >= 0) {
            // An appreciation signal alone cannot create notes. Only funded net inflow is eligible.
            if (flow.signum() > 0) absorb(c, group, peg, flow);
            c.depegPending = false;
            return peg;
        }
        // Value the EMA shortfall on outstanding units. Flow is already in the EMA,
        // so cover the larger pressure, never the sum of both estimates.
        BigDecimal need = m.multiply(BigDecimal.valueOf(peg - ema, 6))
                .setScale(Money.SCALE, RoundingMode.CEILING).max(flow.negate());
        BigDecimal spent = buyBack(c, group, peg, need);
        boolean shortfall = spent.compareTo(need) < 0;
        if (c.noteReserve.signum() == 0 || (shortfall && c.depegPending)) {
            c.regime = FREE_FLOAT;
            c.stance = FreeFloatStance.WAR_DEFICIT;
            c.depegPending = false;
            return floating(c, ema);
        }
        c.depegPending = shortfall;
        return peg;
    }

    private static long managed(SovereignCurrency c, List<SovereignCurrency> group,
                                long ema, BigDecimal m, BigDecimal flow, long day, int crawlDays) {
        long cap = fraction(c.eMicro, 3, 100);
        long center = c.bandHalfMicro == 0 ? c.eMicro : c.pegEMicro;
        long width = c.bandHalfMicro == 0 ? cap : c.bandHalfMicro;
        long deviation = ema - center;
        long excess = deviation - clamp(deviation, width);
        long target = ema;
        if (excess != 0 && c.defendBudgetRemaining.signum() > 0 && m.signum() > 0) {
            BigDecimal need = m.multiply(BigDecimal.valueOf(Math.abs(excess), 6))
                    .setScale(Money.SCALE, RoundingMode.CEILING);
            BigDecimal used;
            if (excess < 0) {
                used = buyBack(c, group, c.eMicro, need);
            } else {
                used = absorb(c, group, c.eMicro, need.min(flow).min(c.defendBudgetRemaining));
                c.defendBudgetRemaining = c.defendBudgetRemaining.subtract(used);
            }
            long correction = used.multiply(BigDecimal.valueOf(excess)).divide(need, 0, RoundingMode.DOWN).longValueExact();
            target -= correction;
        }
        if (c.lastCrawlDay < 0) c.lastCrawlDay = day;
        if (day - c.lastCrawlDay >= crawlDays) {
            c.pegEMicro += clamp(ema - c.pegEMicro, c.pegEMicro / 100);
            c.lastCrawlDay = day;
        }
        return c.eMicro + clamp(target - c.eMicro, cap);
    }

    /** Lead receives funded notes and issues the corresponding member's local units at parity. */
    private static BigDecimal absorb(SovereignCurrency lead, List<SovereignCurrency> group,
                                     long rate, BigDecimal limit) {
        BigDecimal received = Money.ZERO;
        BigDecimal price = BigDecimal.valueOf(rate, 6);
        for (var c : group) {
            BigDecimal available = limit.subtract(received).min(c.fxFlowNet).min(c.marketNotes);
            if (available.signum() <= 0) continue;
            BigDecimal minted = available.divide(price, Money.SCALE, RoundingMode.DOWN);
            BigDecimal cost = minted.multiply(price).setScale(Money.SCALE, RoundingMode.CEILING);
            c.marketNotes = c.marketNotes.subtract(cost);
            c.moneyStockM = c.moneyStockM.add(minted);
            received = received.add(cost);
        }
        lead.noteReserve = lead.noteReserve.add(received);
        return received;
    }

    /** Retire market-held units only. Notes stay on the central ledger as market claims. */
    private static BigDecimal buyBack(SovereignCurrency lead, List<SovereignCurrency> group,
                                      long rate, BigDecimal need) {
        BigDecimal limit = need.min(lead.noteReserve).min(lead.defendBudgetRemaining);
        BigDecimal spent = Money.ZERO;
        BigDecimal price = BigDecimal.valueOf(rate, 6);
        for (var c : group) {
            BigDecimal paid = c.moneyStockM.subtract(c.accountStock).multiply(price).setScale(Money.SCALE, RoundingMode.DOWN)
                    .min(limit.subtract(spent));
            if (paid.signum() <= 0) continue;
            BigDecimal retired = paid.divide(price, Money.SCALE, RoundingMode.CEILING);
            c.moneyStockM = c.moneyStockM.subtract(retired);
            c.marketNotes = c.marketNotes.add(paid);
            spent = spent.add(paid);
        }
        lead.noteReserve = lead.noteReserve.subtract(spent);
        lead.defendBudgetRemaining = lead.defendBudgetRemaining.subtract(spent);
        return spent;
    }

    private static void updateCredit(SovereignCurrency c, long next, long p) {
        c.history.addLast(new SovereignCurrency.Observation(c.eMicro, c.pMicro));
        if (c.history.size() > 3) c.history.removeFirst();
        var start = c.history.getFirst();
        boolean falling = c.history.size() == 3;
        long later = next;
        for (var it = c.history.descendingIterator(); it.hasNext();) {
            long earlier = it.next().e();
            if (later >= earlier) falling = false;
            later = earlier;
        }
        boolean crash = falling && product(next, 100).compareTo(product(start.e(), 80)) < 0;
        boolean inflation = product(p, 100).compareTo(product(Math.min(c.pMicro, start.p()), 125)) > 0;
        c.weakRejected = c.regime == FREE_FLOAT && (crash || inflation);
        boolean warning = c.depegPending || c.regime == FREE_FLOAT && c.stance == FreeFloatStance.WAR_DEFICIT;
        c.light = c.weakRejected ? CreditTrafficLight.RED : warning ? CreditTrafficLight.YELLOW : CreditTrafficLight.GREEN;
    }
}
