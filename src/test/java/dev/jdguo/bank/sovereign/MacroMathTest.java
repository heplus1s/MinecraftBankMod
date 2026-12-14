package dev.jdguo.bank.sovereign;

import java.math.BigDecimal;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;

import static dev.jdguo.bank.sovereign.MacroMath.*;
import static org.junit.jupiter.api.Assertions.*;

class MacroMathTest {
    @Test void logNormalizesHugeRatiosWithoutDividingAwayPrecision() {
        BigInteger huge = BigInteger.TEN.pow(200);
        for (int i = 1; i <= 1024; i++) {
            BigInteger n = huge.multiply(BigInteger.valueOf(i));
            BigInteger d = huge.multiply(BigInteger.valueOf(73));
            assertEquals(Math.round(Math.log(i / 73.0) * MICRO), logRatioMicro(n, d));
            assertEquals(-logRatioMicro(n, d), logRatioMicro(d, n));
        }
        assertEquals(460_517_019, logRatioMicro(huge, BigInteger.ONE));
        assertEquals(0, logRatioMicro(huge.add(BigInteger.ONE), huge));
        assertThrows(IllegalArgumentException.class, () -> logRatioMicro(BigInteger.ZERO, huge));
    }

    @Test void padeTracksTanhAndSaturatesEvenForExtremeSignedFlows() {
        for (long x = -4 * MICRO; x <= 4 * MICRO; x += 10_000) {
            assertEquals(Math.tanh(x / 1_000_000.0), tanhMicro(x) / 1_000_000.0, 0.024);
            assertEquals(-tanhMicro(x), tanhMicro(-x));
        }
        assertEquals(-990_000, tanhMicro(Long.MIN_VALUE));
        assertEquals(990_000, tanhMicro(Long.MAX_VALUE));
        assertEquals(-990_000, flowDamp(new BigDecimal("-1E100"), BigDecimal.ZERO));
        assertEquals(990_000, flowDamp(BigDecimal.TEN, BigDecimal.ONE));
    }

    @Test void widenedEmaAndPriceClampAtBothEnds() {
        assertEquals(1_087_500, ema(MICRO, 100_000, 600_000, 0, MacroPolicy.DEFAULT));
        assertEquals(Long.MAX_VALUE, ema(Long.MAX_VALUE, 0, MICRO, 0, MacroPolicy.DEFAULT));
        assertEquals(1, ema(Long.MAX_VALUE, 100 * MICRO, 0, 0, MacroPolicy.DEFAULT));
        assertEquals(Long.MAX_VALUE / 2, price(MICRO, Long.MAX_VALUE, 1, BigDecimal.ZERO, BigDecimal.ZERO, 100_000));
        assertEquals(1, price(MICRO, 1, Long.MAX_VALUE, BigDecimal.ZERO, BigDecimal.ZERO, 100_000));
    }
}
