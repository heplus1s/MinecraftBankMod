package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.Money;
import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.persistence.BankWorldState;
import dev.jdguo.bank.sovereign.CreditTrafficLight;
import dev.jdguo.bank.sovereign.ExchangeRateRegime;
import dev.jdguo.bank.sovereign.MacroMath;
import dev.jdguo.bank.sovereign.SovereignCurrency;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;

/** Trusted server-thread bridge. The caller authorizes the buyer, payees and tax terms. */
public final class SovereignFxSettlement {
    private SovereignFxSettlement() {}

    public static final long E_MICRO_SCALE = MacroMath.MICRO;

    public record SovereignInfo(String currencyId, UUID issuerId, UUID treasuryAccountId,
                                ExchangeRateRegime regime, long eMicro, long pMicro,
                                CreditTrafficLight light, boolean weakRejected, String unionId) {}

    public record FxQuote(String payCurrency, String receiveCurrency,
                          BigDecimal payAmount, BigDecimal receiveAmount, BigDecimal spreadToReserve,
                          long ePayMicro, long eReceiveMicro, long quoteSerial, long expiresAtEpochMs) {}

    public record SplitReceipt(boolean success, String code, String message,
                               BigDecimal buyerPaid, BigDecimal sellerReceived, BigDecimal taxReceived,
                               BigDecimal spreadToReserve, String payCurrency, String localCurrency, long quoteSerial) {
        public static SplitReceipt failed(String code, String message, String pay, String local, long serial) {
            return new SplitReceipt(false, code, message, Money.ZERO, Money.ZERO, Money.ZERO, Money.ZERO,
                    pay, local, serial);
        }
    }

    public static TxResult registerSovereign(UUID issuerId, UUID treasuryAccountId, String currencyId,
                                             ExchangeRateRegime regime, long pegOrCenterEMicro) {
        return result(SovereignCurrencies.registerSovereign(issuerId, treasuryAccountId, currencyId, regime, pegOrCenterEMicro));
    }

    private static TxResult result(TxResult tx) {
        return switch (tx.code()) {
            case "bank_not_ready", "save_failed" -> TxResult.fail("ledger_unavailable", tx.message());
            default -> tx;
        };
    }

    private static SovereignInfo info(SovereignCurrency c) {
        return new SovereignInfo(c.currencyId(), c.issuerId(), c.treasuryAccountId(), c.regime(),
                c.eMicro(), c.pMicro(), c.light(), c.isWeakRejected(), c.unionId());
    }

    public static Optional<SovereignInfo> find(String currencyId) {
        if (BankRuntime.state == null) return Optional.empty();
        return Optional.ofNullable(BankRuntime.books().sovereignCurrency(currencyId)).map(SovereignFxSettlement::info);
    }

    public static List<SovereignInfo> listAll() {
        if (BankRuntime.state == null) return List.of();
        var books = BankRuntime.books();
        return books.sovereignQuotes().stream().map(q -> info(books.sovereignCurrency(q.currencyId()))).toList();
    }

    // Quotes outlive copy-on-write book replacements, but cannot cross world sessions.
    private static final Map<BankWorldState, Map<UUID, FxQuote>> PREVIEWS = new WeakHashMap<>();

    /**
     * Exact output in receiveCurrency. A null viewer requests an indicative price only.
     * The latest named preview protects that buyer's next split. Invalid quotes throw
     * IllegalArgumentException with the rejection code, since FxQuote has no error field.
     */
    public static FxQuote quoteCrossCurrency(String payCurrency, String receiveCurrency,
                                            BigDecimal receiveAmount, UUID viewerOrNull) {
        if (BankRuntime.state == null) throw new IllegalStateException("ledger_unavailable");
        var quote = BankRuntime.books().quoteCrossCurrency(payCurrency, receiveCurrency, receiveAmount);
        if (viewerOrNull != null) {
            PREVIEWS.computeIfAbsent(BankRuntime.state, unused -> new HashMap<>()).put(viewerOrNull, quote);
        }
        return quote;
    }

    /** Exact local gross. Without a named preview the caller authorizes the current spot price. */
    public static SplitReceipt settleAtomicSplit(UUID buyer, UUID seller, UUID taxAccount,
                                                String localCur, String payCur, BigDecimal amount, BigDecimal taxRate) {
        var session = PREVIEWS.get(BankRuntime.state);
        FxQuote previous = session == null ? null : session.get(buyer);
        SplitReceipt[] posted = new SplitReceipt[1];
        var tx = result(BankRuntime.transact(books -> {
            var receipt = books.settleAtomicSplit(buyer, seller, taxAccount, localCur, payCur, amount, taxRate, previous);
            posted[0] = receipt;
            return receipt.success() ? TxResult.ok(Money.units(amount), receipt.message())
                    : TxResult.fail(receipt.code(), receipt.message());
        }));
        // The candidate can still be rejected by durable commit after all legs succeeded.
        if (!tx.success()) {
            if (posted[0] != null && !posted[0].success()) return posted[0];
            return SplitReceipt.failed(tx.code(), tx.message(), payCur, localCur, previous == null ? 0 : previous.quoteSerial());
        }
        if (previous != null) session.remove(buyer);
        return posted[0];
    }
}
