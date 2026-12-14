package dev.jdguo.bank.currency;

/** Issuance policy for virtual currencies, independent of personal-note regimes. */
public enum IssuanceBackingMode {
    FULL_RESERVE,
    FRACTIONAL_RESERVE,
    SOVEREIGN_CREDIT;

    public static IssuanceBackingMode parse(String value) {
        return value == null ? FULL_RESERVE : valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
    }
}
