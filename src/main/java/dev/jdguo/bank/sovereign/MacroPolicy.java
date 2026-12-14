package dev.jdguo.bank.sovereign;

/** Stored with an enabled registry. All coefficients are millionths. */
public record MacroPolicy(long kMMicro, long kYMicro, long kFMicro, long alphaMicro,
                          long kPMicro, int crawlDays) {
    public static final MacroPolicy DEFAULT = new MacroPolicy(500_000, 500_000, 250_000, 350_000, 100_000, 7);

    public MacroPolicy {
        if (kMMicro < 0 || kYMicro < 0 || kFMicro < 0 || alphaMicro < 0 || alphaMicro > MacroMath.MICRO
                || kPMicro < 0 || kPMicro > MacroMath.MICRO || crawlDays < 1)
            throw new IllegalArgumentException("Invalid sovereign macro policy");
    }
}
