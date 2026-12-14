package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.ModulePayment;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Offline facade checks. A missing server must never authorize an account or a posting. */
class CentralCompatibilityTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();

    @Test void unauthenticatedAccountActionsFailClosed() {
        assertEquals("denied", ModuleAccounts.open(null, "test", "payroll", key).code());
        assertEquals(ModulePayment.Outcome.UNAVAILABLE, ModuleAccounts.postPayment(
                null, "test", owner, "payroll", key, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "note", BigDecimal.ONE));
    }

    @Test void paidPayrollRevocationStillReturnsTheExistingOutcome() {
        assertEquals(ModulePayment.Outcome.UNAVAILABLE, BotRedemption.revokePaidPayroll(
                null, UUID.randomUUID(), owner, key, UUID.randomUUID(), "note", BigDecimal.ONE));
    }

    @Test void payoutRollbackRequiresTheServerTransaction() {
        assertEquals("bank_not_ready", MarketSettlement.rollbackSystemPayout("pending").code());
    }
}
