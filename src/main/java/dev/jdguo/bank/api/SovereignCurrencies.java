package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.sovereign.ExchangeRateRegime;
import dev.jdguo.bank.sovereign.MacroMath;
import dev.jdguo.bank.sovereign.SovereignQuote;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/** Server-thread financial registry. The caller authorizes registration. */
public final class SovereignCurrencies {
    private SovereignCurrencies() {}

    public static TxResult registerSovereign(UUID issuerId, UUID treasuryAccountId, String currencyId,
                                              ExchangeRateRegime regime, long pegOrCenterEMicro) {
        return BankRuntime.transact(b -> b.registerSovereign(issuerId, treasuryAccountId, currencyId, regime, pegOrCenterEMicro));
    }

    public static Optional<SovereignQuote> find(String currencyId) {
        if (BankRuntime.state == null) return Optional.empty();
        var c = BankRuntime.books().sovereignCurrency(currencyId);
        return c == null ? Optional.empty() : Optional.of(c.quote());
    }

    public static List<SovereignQuote> listAll() {
        return BankRuntime.state == null ? List.of() : BankRuntime.books().sovereignQuotes();
    }

    /** The numeraire has a fixed value without being registered as a sovereign currency. */
    public static OptionalLong eMicro(String currencyId) {
        if ("note".equals(currencyId)) return OptionalLong.of(MacroMath.MICRO);
        return find(currencyId).map(q -> OptionalLong.of(q.eMicro())).orElseGet(OptionalLong::empty);
    }
}
