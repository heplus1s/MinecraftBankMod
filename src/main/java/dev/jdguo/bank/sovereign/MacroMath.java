package dev.jdguo.bank.sovereign;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/** Signed fixed point. All intermediate products are widened before division. */
public final class MacroMath {
    public static final long MICRO = 1_000_000L;
    private static final BigInteger SCALE = BigInteger.valueOf(MICRO);
    private static final BigInteger WORK = SCALE.pow(3);
    private static final BigInteger WORK_PER_MICRO = WORK.divide(SCALE);
    private static final BigInteger LN_TWO = BigInteger.valueOf(693_147_180_559_945_309L);
    private static final BigInteger MAX_RATE = BigInteger.valueOf(Long.MAX_VALUE);

    private MacroMath() {}

    /** ln(n/d) in micros. Reduce to [1,2), then use 2 atanh((x-1)/(x+1)), |z| <= 1/3. */
    public static long logRatioMicro(BigInteger n, BigInteger d) {
        if (n.signum() <= 0 || d.signum() <= 0) throw new IllegalArgumentException("Non-positive log ratio");
        if (n.compareTo(d) < 0) return -logRatioMicro(d, n);
        int shift = n.bitLength() - d.bitLength();
        if (d.shiftLeft(shift).compareTo(n) > 0) shift--;
        d = d.shiftLeft(shift);
        BigInteger z = n.subtract(d).multiply(WORK).divide(n.add(d));
        BigInteger square = z.multiply(z).divide(WORK);
        BigInteger sum = BigInteger.ZERO;
        for (int k = 1; z.signum() != 0; k += 2) {
            sum = sum.add(z.divide(BigInteger.valueOf(k)));
            z = z.multiply(square).divide(WORK);
        }
        return LN_TWO.multiply(BigInteger.valueOf(shift)).add(sum.shiftLeft(1))
                .add(WORK_PER_MICRO.shiftRight(1)).divide(WORK_PER_MICRO).longValueExact();
    }

    /** Padé approximation on [-3,3]. Beyond that interval the rational curve turns upward. */
    public static long tanhMicro(long xMicro) {
        if (xMicro >= 3 * MICRO) return 990_000;
        if (xMicro <= -3 * MICRO) return -990_000;
        BigInteger x = BigInteger.valueOf(xMicro);
        BigInteger square = x.multiply(x);
        BigInteger a = SCALE.pow(2).multiply(BigInteger.valueOf(27));
        long value = x.multiply(a.add(square)).divide(a.add(square.multiply(BigInteger.valueOf(9)))).longValueExact();
        return Math.max(-990_000, Math.min(990_000, value));
    }

    static long flowDamp(BigDecimal flow, BigDecimal tradeInNotes) {
        BigDecimal ratio = flow.divide(tradeInNotes.max(BigDecimal.ONE), 6, RoundingMode.HALF_UP);
        return tanhMicro(ratio.max(BigDecimal.valueOf(-3)).min(BigDecimal.valueOf(3)).movePointRight(6).longValueExact());
    }

    /** Combine target and EMA before rounding. Coefficients and signals are both scaled by 1e6. */
    static long ema(long rate, long mLog, long yLog, long damp, MacroPolicy policy) {
        BigInteger raw = product(yLog, policy.kYMicro()).subtract(product(mLog, policy.kMMicro()))
                .add(product(damp, policy.kFMicro()));
        BigInteger delta = raw.multiply(product(rate, policy.alphaMicro())).divide(WORK);
        return rate(BigInteger.valueOf(rate).add(delta));
    }

    static long price(long previous, long oldRate, long newRate, BigDecimal trade,
                      BigDecimal reference, long kPMicro) {
        // The first period with trade establishes the reference. An idle start has no price shock.
        BigDecimal base = reference.signum() == 0 ? BigDecimal.ONE : reference;
        BigDecimal change = reference.signum() == 0 ? BigDecimal.ZERO : trade.subtract(reference);
        BigDecimal factor = base.add(change.multiply(BigDecimal.valueOf(kPMicro, 6)));
        return new BigDecimal(product(previous, oldRate)).multiply(factor)
                .divide(base.multiply(BigDecimal.valueOf(newRate)), 0, RoundingMode.HALF_UP).toBigIntegerExact()
                .max(BigInteger.ONE).min(MAX_RATE.shiftRight(1)).longValueExact();
    }

    static long rate(BigInteger value) {
        return value.max(BigInteger.ONE).min(MAX_RATE).longValueExact();
    }

    static long fraction(long value, long numerator, long denominator) {
        return product(value, numerator).divide(BigInteger.valueOf(denominator)).longValueExact();
    }

    static BigInteger product(long left, long right) {
        return BigInteger.valueOf(left).multiply(BigInteger.valueOf(right));
    }
}
