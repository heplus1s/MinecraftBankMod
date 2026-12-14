package dev.jdguo.bank.sovereign;

import java.math.BigDecimal;

/** Immutable, point-in-time output. E is notes per local unit, P starts at one. */
public record SovereignQuote(String currencyId, long eMicro, long pMicro,
                             CreditTrafficLight light, boolean isWeakRejected) {
    public String display() {
        return currencyId + "  E " + decimal(eMicro) + "  P " + decimal(pMicro) + "  " + light;
    }

    private static String decimal(long micro) {
        return BigDecimal.valueOf(micro, 6).stripTrailingZeros().toPlainString();
    }
}
