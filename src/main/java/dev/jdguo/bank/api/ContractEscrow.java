package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.persistence.BankRuntime;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;

/** Authless server settlement API. Callers authorize contract actions. Successful mutations save before returning.
 * Identifiers are nonblank strings of at most 128 characters. Successful operation IDs cannot be reused
 * for different requests, even across operation types. A contract can be funded only once.
 */
public final class ContractEscrow {
    private ContractEscrow() {}
    public enum State { NONE, FROZEN, RELEASED, SETTLED }
    public record Status(State state, UUID payer, UUID payee, String currency,
                         BigInteger locked, BigInteger released, BigInteger refunded) {}

    public static TxResult freeze(UUID payer, UUID payee, String currency, BigInteger amount,
                                  String contractId, String operationId) {
        return BankRuntime.transact(b -> b.freezeContractEscrow(payer, payee, currency, amount, contractId, operationId));
    }
    public static TxResult release(String contractId, String operationId) {
        return BankRuntime.transact(b -> b.releaseContractEscrow(contractId, operationId));
    }
    /** Closes escrow: pay floor(amount * ratio) whole units and refund the remainder to its source bucket. */
    public static TxResult settle(String contractId, String operationId, BigDecimal ratio) {
        return BankRuntime.transact(b -> b.settleContractEscrow(contractId, operationId, ratio));
    }
    /** Throws when the ledger is unavailable; an unavailable ledger must not look like an absent contract. */
    public static Status status(String contractId) {
        if (BankRuntime.state == null) throw new IllegalStateException("Ledger is not loaded");
        return BankRuntime.books().contractEscrowStatus(contractId);
    }
}
