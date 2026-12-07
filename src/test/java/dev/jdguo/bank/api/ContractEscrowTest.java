package dev.jdguo.bank.api;

import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.ledger.BankBooks;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContractEscrowTest {
    final UUID payer = UUID.randomUUID(), payee = UUID.randomUUID();
    final BigInteger amount = BigInteger.valueOf(7);
    BankBooks funded() {
        var b = BankBooks.create(BankConfig.defaults());
        assertTrue(b.creditHeld(payer, "note", BigDecimal.TEN).success());
        return b;
    }
    void balance(BankBooks b, UUID player, int value) {
        assertEquals(0, BigDecimal.valueOf(value).compareTo(b.balanceExact(player, "note")));
    }
    BankBooks reload(BankBooks b) { return BankBooks.fromJson(b.toJson(), BankConfig.defaults()); }
    @Test void freezeIsDurableAndIdempotentEvenAfterClose() {
        var b = funded(); var supply = b.supply("note").liabilityExact();
        var result = b.freezeContractEscrow(payer, payee, "note", amount, "c", "f");
        assertTrue(result.success()); balance(b, payer, 3); balance(b, payee, 0);
        assertEquals(amount, b.contractEscrowStatus("c").locked());
        assertEquals(BigDecimal.TEN.setScale(4), b.savingsBook("note"));
        b = reload(b);
        assertEquals(result, b.freezeContractEscrow(payer, payee, "note", amount, "c", "f"));
        String before = b.toJson();
        assertFalse(b.freezeContractEscrow(payer, payee, "note", amount, "c", "f2").success());
        assertFalse(b.freezeContractEscrow(payer, payee, "note", BigInteger.ONE, "c", "f").success());
        assertFalse(b.releaseContractEscrow("c", "f").success());
        assertEquals(before, b.toJson());
        var released = b.releaseContractEscrow("c", "r"); assertTrue(released.success());
        b = reload(b); assertEquals(released, b.releaseContractEscrow("c", "r"));
        assertEquals(result, b.freezeContractEscrow(payer, payee, "note", amount, "c", "f"));
        balance(b, payer, 3); balance(b, payee, 7);
        assertEquals(ContractEscrow.State.RELEASED, b.contractEscrowStatus("c").state());
        assertFalse(b.settleContractEscrow("c", "s", BigDecimal.ZERO).success());
        assertEquals(supply, b.supply("note").liabilityExact()); b.checkInvariants();
    }
    @Test void settlementFloorsAndRefundsOriginalSavingsBucket() {
        var b = funded(); assertTrue(b.freezeContractEscrow(payer, payee, "note", amount, "c", "f").success());
        b = reload(b);
        var result = b.settleContractEscrow("c", "s", new BigDecimal("0.5")); assertTrue(result.success());
        b = reload(b); assertEquals(result, b.settleContractEscrow("c", "s", new BigDecimal("0.50")));
        balance(b, payer, 7); balance(b, payee, 3);
        var status = b.contractEscrowStatus("c");
        assertEquals(ContractEscrow.State.SETTLED, status.state()); assertEquals(payer, status.payer());
        assertEquals(payee, status.payee()); assertEquals("note", status.currency());
        assertEquals(BigInteger.ZERO, status.locked()); assertEquals(BigInteger.valueOf(3), status.released());
        assertEquals(BigInteger.valueOf(4), status.refunded());
        String before = b.toJson();
        assertFalse(b.settleContractEscrow("c", "s", BigDecimal.ONE).success());
        assertFalse(b.releaseContractEscrow("c", "r").success()); assertEquals(before, b.toJson()); b.checkInvariants();
    }
    @Test void failuresLeaveBooksUnchangedAndNeedNoSession() {
        var b = funded(); String before = b.toJson();
        assertEquals(ContractEscrow.State.NONE, b.contractEscrowStatus("missing").state());
        assertFalse(b.freezeContractEscrow(payer, payee, "note", BigInteger.valueOf(11), "c", "f").success());
        for (BigInteger invalid : new BigInteger[]{null, BigInteger.ZERO, BigInteger.valueOf(-1)})
            assertFalse(b.freezeContractEscrow(payer, payee, "note", invalid, "c", "f").success());
        assertFalse(b.freezeContractEscrow(payer, payee, "unknown", amount, "c", "f").success());
        assertFalse(b.releaseContractEscrow("missing", "r").success());
        assertFalse(b.settleContractEscrow("missing", "s", BigDecimal.ONE).success());
        assertEquals(before, b.toJson());
        assertTrue(b.freezeContractEscrow(payer, payee, "note", amount, "c", "f").success()); before = b.toJson();
        for (BigDecimal invalid : new BigDecimal[]{null, new BigDecimal("-0.1"), new BigDecimal("1.1")})
            assertFalse(b.settleContractEscrow("c", "s", invalid).success());
        assertEquals(before, b.toJson());
    }
    @Test void personalCurrencyReturnsToOriginalHoldingBucket() {
        var b = BankBooks.create(BankConfig.defaults());
        assertTrue(b.createPersonalNote(payer, "ESC", dev.jdguo.bank.market.NoteRegime.FLOAT,
                "diamond", BigInteger.ONE).success());
        assertTrue(b.issuePersonalNoteUnbacked(payer, BigInteger.TEN).success());
        UUID coin = b.personalNote(payer).id(); String currency = "personal:" + coin;
        assertTrue(b.freezeContractEscrow(payer, payee, currency, amount, "personal", "f").success());
        b.checkInvariants(); b = reload(b);
        assertTrue(b.settleContractEscrow("personal", "s", new BigDecimal("0.5")).success());
        b = reload(b);
        assertEquals(0, BigDecimal.valueOf(7).compareTo(b.personalHoldingExact(coin, payer)));
        assertEquals(0, BigDecimal.valueOf(3).compareTo(b.personalHoldingExact(coin, payee)));
        balance(b, payer, 0); balance(b, payee, 0); b.checkInvariants();
    }
    @Test void endpointRatiosCloseOnce() {
        for (int ratio : new int[]{0, 1}) {
            var b = funded(); assertTrue(b.freezeContractEscrow(payer, payee, "note", amount, "c", "f").success());
            assertTrue(b.settleContractEscrow("c", "s", BigDecimal.valueOf(ratio)).success());
            balance(b, payer, ratio == 0 ? 10 : 3); balance(b, payee, ratio == 0 ? 0 : 7); b.checkInvariants();
        }
    }
}
