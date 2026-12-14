package dev.jdguo.bank.sovereign;

import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.Money;
import dev.jdguo.bank.ledger.TxResult;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static dev.jdguo.bank.sovereign.CreditTrafficLight.*;
import static dev.jdguo.bank.sovereign.ExchangeRateRegime.*;
import static dev.jdguo.bank.sovereign.FreeFloatStance.*;
import static dev.jdguo.bank.sovereign.MacroMath.MICRO;
import static org.junit.jupiter.api.Assertions.*;

class SovereignMacroTest {
    private static final UUID ISSUER = new UUID(0, 1);
    private static final UUID TREASURY = new UUID(0, 2);
    private static final UUID MARKET = new UUID(0, 3);
    private BankBooks books = BankBooks.create(BankConfig.defaults());

    private static void ok(TxResult tx) { assertTrue(tx.success(), tx::code); }
    private static BigDecimal money(String amount) { return Money.parse(amount); }
    private SovereignCurrency local() { return books.sovereignCurrency("local"); }
    private void register(ExchangeRateRegime regime) {
        ok(books.registerSovereign(ISSUER, TREASURY, "local", regime, MICRO));
    }
    private void fund(String reserve) {
        ok(books.creditHeld(TREASURY, "note", BigInteger.valueOf(1_000_000)));
        ok(books.fundSovereignReserve("local", money(reserve)));
    }
    private void close(long day) {
        ok(books.runSovereignMacro(day));
        books.checkInvariants();
    }

    @Test void hardPegBuysBackFromMarketAtParityWithoutTouchingTreasury() { // #13
        register(HARD_PEG);
        fund("200");
        ok(books.issueSovereignToMarket("local", money("100")));
        ok(books.recordSovereignTrade("local", money("100")));
        ok(books.recordSovereignOutflow("local", money("25.1234")));
        var balance = books.balanceExact(TREASURY, "note");
        close(1);
        assertEquals(HARD_PEG, local().regime());
        assertEquals(MICRO, local().eMicro());
        assertEquals(money("174.8766"), local().noteReserve());
        assertEquals(money("25.1234"), local().marketNotes());
        assertEquals(money("74.8766"), local().moneyStockM());
        assertEquals(balance, books.balanceExact(TREASURY, "note"));
        assertEquals(books.centralIssuedExact(), books.centralM1Exact());
        assertEquals(GREEN, local().light());
    }

    @Test void surplusCreatesPegEquivalentLocalUnitsAndNeverReplaysOrCreatesNotes() {
        ok(books.registerSovereign(ISSUER, TREASURY, "local", HARD_PEG, 2 * MICRO));
        ok(books.creditHeld(MARKET, "note", money("40.1234")));
        ok(books.postSovereignInflow("local", MARKET, money("40.1234")));
        assertEquals(Money.ZERO, books.balanceExact(MARKET, "note"));
        assertEquals(Money.ZERO, local().noteReserve());
        books = books.copyExact();
        close(5);
        assertEquals(money("40.1234"), local().noteReserve());
        assertEquals(money("20.0617"), local().moneyStockM());
        assertEquals(Money.ZERO, local().marketNotes());
        assertEquals(MICRO, local().rMicro());
        assertEquals(2 * MICRO, local().eMicro());
        assertEquals(MICRO, local().pMicro());
        assertEquals(books.centralM1Exact(), books.centralIssuedExact());
        String closed = books.toJson();
        books = BankBooks.fromJson(closed, BankConfig.defaults());
        assertFalse(books.runSovereignMacro(5).success());
        assertFalse(books.runSovereignMacro(4).success());
        assertEquals(closed, books.toJson());
        close(6);
        assertEquals(money("40.1234"), local().noteReserve());
        ok(books.recordSovereignOutflow("local", money("20")));
        close(7);
        assertEquals(money("20.1234"), local().noteReserve());
        assertEquals(money("10.0617"), local().moneyStockM());
        assertEquals(money("20"), local().marketNotes());
        assertEquals(money("40.1234"), books.centralM1Exact());
    }

    @Test void netInflowAndFractionalPegLeaveTheUnusedNoteDustOnMarket() {
        ok(books.registerSovereign(ISSUER, TREASURY, "local", HARD_PEG, 3 * MICRO));
        ok(books.creditHeld(MARKET, "note", money("11")));
        ok(books.postSovereignInflow("local", MARKET, money("11")));
        ok(books.recordSovereignOutflow("local", money("1")));
        close(1);
        assertEquals(money("3.3333"), local().moneyStockM());
        assertEquals(money("9.9999"), local().noteReserve());
        assertEquals(money("1.0001"), local().marketNotes());
    }

    @Test void spendingTheLastNoteBreaksThePegEvenWhenExactlyEnough() { // #14
        register(HARD_PEG);
        fund("10");
        ok(books.issueSovereignToMarket("local", money("100")));
        ok(books.recordSovereignTrade("local", money("100")));
        ok(books.recordSovereignOutflow("local", money("10")));
        close(1);
        assertEquals(Money.ZERO, local().noteReserve());
        assertEquals(FREE_FLOAT, local().regime());
        assertEquals(WAR_DEFICIT, local().stance());
        assertEquals(YELLOW, local().light());
        assertTrue(local().eMicro() < MICRO);
        assertEquals(money("999990"), books.balanceExact(TREASURY, "note"));
    }

    @Test void emptyReserveUnderPressureFloatsImmediately() {
        register(HARD_PEG);
        ok(books.recordSovereignOutflow("local", money("100")));
        close(1);
        assertEquals(FREE_FLOAT, local().regime());
        assertEquals(925_000, local().eMicro());
    }

    @Test void consecutiveShortBudgetsSurviveReloadAndBreakPegWithNotesLeft() {
        register(HARD_PEG);
        fund("100");
        ok(books.configureSovereign("local", HARD_PEG, MICRO, 0, NEUTRAL, money("1")));
        ok(books.issueSovereignToMarket("local", money("200")));
        close(1);
        assertTrue(local().depegPending());
        assertEquals(YELLOW, local().light());
        assertEquals(HARD_PEG, local().regime());
        books = books.copyExact();
        ok(books.recordSovereignOutflow("local", money("100")));
        close(2);
        assertEquals(FREE_FLOAT, local().regime());
        assertEquals(money("98"), local().noteReserve());
    }

    @Test void managedCapsBothDirectionsAndCrawlsAtMostOnePercent() { // #15
        register(MANAGED_FLOAT);
        ok(books.recordSovereignTrade("local", money("1000")));
        close(1);
        assertEquals(1_030_000, local().eMicro());
        assertEquals(MICRO, local().pegEMicro());
        close(8);
        assertEquals(999_100, local().eMicro());
        assertEquals(990_000, local().pegEMicro());
    }

    @Test void managedUsesOnlyBudgetAndNeverTopsUpFromSavings() { // #16
        register(MANAGED_FLOAT);
        fund("5");
        ok(books.configureSovereign("local", MANAGED_FLOAT, MICRO, 0, NEUTRAL, money("0.0012")));
        ok(books.issueSovereignToMarket("local", money("10000")));
        close(1);
        assertEquals(970_000, local().eMicro());
        assertEquals(money("4.9988"), local().noteReserve());
        assertEquals(Money.ZERO, local().defendBudgetRemaining());
        assertEquals(money("999995"), books.balanceExact(TREASURY, "note"));
        ok(books.configureSovereign("local", MANAGED_FLOAT, MICRO, 0, NEUTRAL, money("100")));
        ok(books.recordSovereignOutflow("local", money("1000")));
        close(2);
        assertEquals(Money.ZERO, local().noteReserve());
        assertEquals(money("999995"), books.balanceExact(TREASURY, "note"));
        assertEquals(money("5"), local().marketNotes());
    }

    @Test void freeFloatCapsBothDirectionsAndDepreciationRaisesPrices() { // #17, #19
        register(FREE_FLOAT);
        fund("100");
        ok(books.issueSovereignToMarket("local", money("10000")));
        close(1);
        assertEquals(950_000, local().eMicro());
        assertEquals(1_052_632, local().pMicro());
        ok(books.recordSovereignTrade("local", money("10000")));
        close(2);
        assertEquals(997_500, local().eMicro());
        assertEquals(money("100"), local().noteReserve());
        assertEquals(money("10000"), local().moneyStockM());
    }

    @Test void threeWarDeficitCutsTriggerWeakRejectionAcrossCheckpoints() { // #18
        register(FREE_FLOAT);
        ok(books.configureSovereign("local", FREE_FLOAT, MICRO, 0, WAR_DEFICIT, null));
        // Falling trade offsets part of the price increase, isolating the exchange-rate trigger.
        ok(books.issueSovereignToMarket("local", money("100")));
        ok(books.recordSovereignTrade("local", money("100")));
        close(0);
        for (int i = 1; i <= 3; i++) {
            assertFalse(local().isWeakRejected());
            ok(books.recordSovereignTrade("local", money("100").divide(BigDecimal.valueOf(1L << i))));
            ok(books.recordSovereignOutflow("local", money("5000")));
            books = books.copyExact();
            close(i);
        }
        assertTrue(local().eMicro() < 800_000);
        assertTrue(local().pMicro() < 1_250_000);
        assertEquals(RED, local().light());
        assertTrue(books.copyExact().sovereignQuotes().get(0).isWeakRejected());
    }

    @Test void neutralThreeDayDeclineStaysBelowBothThresholds() {
        register(FREE_FLOAT);
        for (int day = 1; day <= 3; day++) {
            ok(books.recordSovereignOutflow("local", money("50")));
            close(day);
        }
        assertEquals(857_375, local().eMicro());
        assertEquals(GREEN, local().light());
        assertFalse(local().isWeakRejected());
    }

    @Test void stancesScaleCappedMovesAndKeepLongRatesPositive() {
        register(FREE_FLOAT);
        ok(books.configureSovereign("local", FREE_FLOAT, MICRO, 0, TIGHT, null));
        ok(books.recordSovereignOutflow("local", money("100")));
        close(1);
        assertEquals(975_000, local().eMicro());
        ok(books.configureSovereign("local", FREE_FLOAT, MICRO, 0, LOOSE, null));
        ok(books.recordSovereignTrade("local", money("1000")));
        ok(books.registerSovereign(ISSUER, TREASURY, "max", FREE_FLOAT, Long.MAX_VALUE));
        ok(books.recordSovereignTrade("max", money("1000")));
        ok(books.registerSovereign(ISSUER, TREASURY, "min", FREE_FLOAT, 1));
        ok(books.recordSovereignOutflow("min", money("100")));
        close(2);
        assertEquals(1_035_937, local().eMicro());
        assertEquals(Long.MAX_VALUE, books.sovereignCurrency("max").eMicro());
        assertEquals(1, books.sovereignCurrency("min").eMicro());
    }

    @Test void fundedManagedBandCanDefendInsideTheDailyCap() {
        register(MANAGED_FLOAT);
        fund("100");
        ok(books.configureSovereign("local", MANAGED_FLOAT, MICRO, 10_000, NEUTRAL, money("100")));
        ok(books.issueSovereignToMarket("local", money("100")));
        close(1);
        assertEquals(990_000, local().eMicro());
        assertTrue(local().defendBudgetRemaining().signum() > 0);
        assertEquals(local().defendBudgetRemaining(), local().noteReserve());
    }

    @Test void unionNetsFlowsAndOnlyMintsAgainstFundedSurplus() {
        register(HARD_PEG);
        ok(books.registerSovereign(ISSUER, TREASURY, "a", FREE_FLOAT, 1));
        ok(books.registerSovereign(ISSUER, TREASURY, "b", HARD_PEG, 2));
        ok(books.joinCurrencyUnion("bloc", "local", "a"));
        ok(books.joinCurrencyUnion("bloc", "local", "b"));
        ok(books.creditHeld(MARKET, "note", money("15")));
        ok(books.postSovereignInflow("a", MARKET, money("15")));
        ok(books.recordSovereignOutflow("b", money("4")));
        close(1);
        assertEquals(money("11"), local().noteReserve());
        assertEquals(money("11"), books.sovereignCurrency("a").moneyStockM());
        assertEquals(money("4"), books.sovereignCurrency("a").marketNotes());
        assertEquals(Money.ZERO, books.sovereignCurrency("b").moneyStockM());
        assertEquals(money("15"), books.centralM1Exact());
        assertEquals(books.toJson(), books.copyExact().toJson());
    }

    @Test void priceShockIndependentlyTriggersWeakRejection() {
        register(FREE_FLOAT);
        ok(books.recordSovereignTrade("local", money("10")));
        close(1);
        assertFalse(local().isWeakRejected());
        ok(books.recordSovereignTrade("local", money("100")));
        close(2);
        assertTrue(local().eMicro() > MICRO);
        assertTrue(local().pMicro() > 1_250_000);
        assertTrue(local().isWeakRejected());
        assertEquals(RED, local().light());
    }

    @Test void unionAggregatesOnceAndFollowsLeadThroughDepeg() { // #20
        UUID otherTreasury = new UUID(0, 4);
        ok(books.registerSovereign(MARKET, otherTreasury, "member", MANAGED_FLOAT, MICRO * 2));
        register(HARD_PEG);
        fund("10");
        ok(books.joinCurrencyUnion("bloc", "local", "member"));
        assertEquals(MICRO, books.sovereignCurrency("member").eMicro());
        String locked = books.toJson();
        assertEquals("union_locked", books.configureSovereign("member", HARD_PEG, 5, 0, TIGHT, null).code());
        assertEquals("union_locked", books.joinCurrencyUnion("other", "member", "local").code());
        assertEquals(locked, books.toJson());
        ok(books.issueSovereignToMarket("member", money("100")));
        books = books.copyExact();
        close(1);
        var member = books.sovereignCurrency("member");
        assertEquals(FREE_FLOAT, local().regime());
        assertEquals(CURRENCY_UNION, member.regime());
        assertEquals(925_000, member.eMicro());
        assertEquals(local().eMicro(), books.currencyUnion("bloc").sharedEMicro());
        assertEquals(local().pMicro(), member.pMicro());
        assertEquals(local().light(), member.light());
        assertEquals(money("90"), member.moneyStockM());
        assertEquals(money("10"), member.marketNotes());
        assertEquals(otherTreasury, member.treasuryAccountId());
        assertEquals(Money.ZERO, local().moneyStockM());
        assertEquals(books.toJson(), books.copyExact().toJson());
    }
}
