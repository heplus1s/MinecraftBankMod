package dev.jdguo.bank.ledger;

import dev.jdguo.bank.currency.BankConfig;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class RebuiltBankContractsTest {
    private final UUID owner = UUID.randomUUID(), worker = UUID.randomUUID(), other = UUID.randomUUID();
    private static final String NOTE = "note";
    private static final BigDecimal TEN = BigDecimal.TEN;
    private static final BigDecimal ONE = BigDecimal.ONE;

    private static BankBooks create() {
        var books = BankBooks.create(BankConfig.defaults());
        books.setAlpha(NOTE, BigDecimal.ZERO);
        books.setReserve("diamond", BigInteger.valueOf(1000));
        return books;
    }

    private static void ok(TxResult result) { assertTrue(result.success(), result.message()); }

    private static void same(BigDecimal expected, BigDecimal actual) { assertEquals(0, expected.compareTo(actual)); }

    private ModuleSavings house(BankBooks books) {
        var household = new ModuleSavings("societybots", owner, "household", owner);
        ok(books.openModuleSavings(household));
        return household;
    }

    private void authorize(BankBooks books, ModuleSavings household, UUID id, UUID payee) {
        ok(books.authorizeModulePayment(new ModulePayment.Mandate(household, id, payee, NOTE, TEN, TEN, 100), owner, 1));
    }

    @Test void estateMovesExactSavingsOnlyAndSurvivesReload() {
        var books = create();
        ok(books.creditHeld(worker, NOTE, BigInteger.valueOf(30)));
        ok(books.creditHeld(other, NOTE, BigInteger.TWO));
        ok(books.deposit(worker, "diamond", BigInteger.valueOf(12)));
        var noteBefore = books.treasuryExact(NOTE);
        var diamondBefore = books.treasuryExact("diamond");
        var workerBefore = books.balanceExact(worker, NOTE);
        same(BigDecimal.valueOf(30), workerBefore);
        var otherBefore = books.balanceExact(other, NOTE);
        var household = house(books);
        var workerGrant = UUID.randomUUID();
        var otherGrant = UUID.randomUUID();
        authorize(books, household, workerGrant, worker);
        authorize(books, household, otherGrant, other);
        ok(books.settleLightUnitEstate(worker));
        books = BankBooks.fromJson(books.toJson(), BankConfig.defaults());
        assertTrue(books.lightUnitEstateSettled(worker));
        same(BigDecimal.ZERO, books.balanceExact(worker, NOTE));
        same(BigDecimal.ZERO, books.balanceExact(worker, "diamond"));
        same(noteBefore.add(workerBefore), books.treasuryExact(NOTE));
        same(diamondBefore.add(BigDecimal.valueOf(12)), books.treasuryExact("diamond"));
        same(otherBefore, books.balanceExact(other, NOTE));
        assertFalse(books.canPostModulePayment(new ModulePayment.Request(household, workerGrant, UUID.randomUUID(), worker, NOTE, ONE), 2));
        assertTrue(books.canPostModulePayment(new ModulePayment.Request(household, otherGrant, UUID.randomUUID(), other, NOTE, ONE), 2));
        assertFalse(books.authorizeModulePayment(new ModulePayment.Mandate(household, UUID.randomUUID(), worker, NOTE, TEN, TEN, 100), owner, 2).success());
        var credited = books.toJson();
        ok(books.settleLightUnitEstate(worker));
        assertEquals(credited, books.toJson());
        books.checkInvariants();
    }

    @Test void declinedBuyoutRevokesOnlyTheTwoExactPayeeGrants() {
        var books = create();
        var household = house(books);
        var payroll = UUID.randomUUID();
        var oneTime = UUID.randomUUID();
        var unrelated = UUID.randomUUID();
        authorize(books, household, payroll, worker);
        authorize(books, household, oneTime, worker);
        authorize(books, household, unrelated, other);
        var operation = UUID.randomUUID();
        var request = new ModulePayment.Request(household, oneTime, operation, worker, NOTE, TEN);
        assertFalse(books.revokeDeclinedBuyout(owner, worker, payroll, oneTime, operation, NOTE, TEN).success());
        ok(books.postModulePayment(request, 2));
        assertEquals(ModulePayment.Outcome.INSUFFICIENT, books.modulePaymentReceipt(request));
        assertFalse(books.revokeDeclinedBuyout(owner, worker, unrelated, oneTime, operation, NOTE, TEN).success());
        assertTrue(books.canPostModulePayment(new ModulePayment.Request(household, payroll, UUID.randomUUID(), worker, NOTE, ONE), 3));
        ok(books.revokeDeclinedBuyout(owner, worker, payroll, oneTime, operation, NOTE, TEN));
        assertFalse(books.canPostModulePayment(new ModulePayment.Request(household, payroll, UUID.randomUUID(), worker, NOTE, ONE), 3));
        assertFalse(books.canPostModulePayment(new ModulePayment.Request(household, oneTime, UUID.randomUUID(), worker, NOTE, ONE), 3));
        assertTrue(books.canPostModulePayment(new ModulePayment.Request(household, unrelated, UUID.randomUUID(), other, NOTE, ONE), 3));
    }

    @Test void redemptionPreservesIdempotenceAndOnlyRevokesExactFormerOwnerGrant() {
        var books = create();
        ok(books.creditHeld(worker, NOTE, BigInteger.valueOf(20)));
        var household = house(books);
        var grant = UUID.randomUUID();
        authorize(books, household, grant, worker);
        var operation = UUID.randomUUID();
        ok(books.postBotRedemption(worker, owner, operation, NOTE, TEN));
        assertEquals(ModulePayment.Outcome.PAID, books.botRedemptionReceipt(worker, owner, operation, NOTE, TEN));
        var after = books.balanceExact(worker, NOTE);
        assertFalse(books.revokePaidBotRedemptionMandate(worker, owner, grant, operation, NOTE, ONE).success());
        ok(books.revokePaidBotRedemptionMandate(worker, owner, grant, operation, NOTE, TEN));
        assertFalse(books.canPostModulePayment(new ModulePayment.Request(household, grant, UUID.randomUUID(), worker, NOTE, ONE), 3));
        ok(books.postBotRedemption(worker, owner, operation, NOTE, TEN));
        assertEquals(ModulePayment.Outcome.PAID, books.botRedemptionReceipt(worker, owner, operation, NOTE, TEN));
        same(after, books.balanceExact(worker, NOTE));
    }
}
