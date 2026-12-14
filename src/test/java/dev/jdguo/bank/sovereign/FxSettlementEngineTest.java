package dev.jdguo.bank.sovereign;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.jdguo.bank.api.SovereignFxSettlement.FxQuote;
import dev.jdguo.bank.api.SovereignFxSettlement.SplitReceipt;
import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.Money;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static dev.jdguo.bank.sovereign.ExchangeRateRegime.*;
import static dev.jdguo.bank.sovereign.MacroMath.MICRO;
import static java.math.BigDecimal.*;
import static org.junit.jupiter.api.Assertions.*;

class FxSettlementEngineTest {
    private static final UUID BUYER = new UUID(1, 1), SELLER = new UUID(1, 2), TAX = new UUID(1, 3);
    private BankBooks books = BankBooks.create(BankConfig.defaults());

    private void register(String id, long rate) {
        assertTrue(books.registerSovereign(SELLER, TAX, id, FREE_FLOAT, rate).success());
    }

    private JsonObject snapshot() {
        return JsonParser.parseString(books.toJson()).getAsJsonObject();
    }

    private void load(JsonObject root) {
        books = BankBooks.fromJson(root.toString(), BankConfig.defaults());
    }

    private SplitReceipt convert(String pay, String local, BigDecimal gross) {
        var r = books.settleAtomicSplit(BUYER, BUYER, null, local, pay, gross, ZERO, null);
        assertTrue(r.success(), r::code);
        return r;
    }

    private void fund(String id, BigDecimal gross) {
        var quote = books.quoteCrossCurrency("note", id, gross);
        assertTrue(books.creditHeld(BUYER, "note", quote.payAmount()).success());
        convert("note", id, gross);
        assertEquals(Money.ZERO, books.balanceExact(BUYER, "note"));
    }

    @Test void quoteIsExactOutputAtTwoToOneAndDoesNotTouchBooks() { // #21
        register("a", 2 * MICRO);
        register("b", MICRO);
        var before = books.toJson();
        long start = System.currentTimeMillis();
        var q = books.quoteCrossCurrency("a", "b", valueOf(2));
        assertEquals(Money.parse("1.015"), q.payAmount());
        assertEquals(Money.parse("2"), q.receiveAmount());
        assertEquals(Money.parse("0.03"), q.spreadToReserve());
        assertEquals(2 * MICRO, q.ePayMicro());
        assertEquals(MICRO, q.eReceiveMicro());
        assertTrue(q.expiresAtEpochMs() >= start + 15000);
        assertTrue(q.expiresAtEpochMs() <= System.currentTimeMillis() + 15000);
        var reverse = books.quoteCrossCurrency("b", "a", ONE);
        assertEquals(Money.parse("2.03"), reverse.payAmount());
        assertNotEquals(q.quoteSerial(), reverse.quoteSerial());
        assertEquals(before, books.toJson());
    }

    @Test void buyCeilingSellFloorTaxComplementAndReserveSurviveReload() { // #22
        register("a", 2 * MICRO);
        register("b", MICRO);
        fund("a", ONE);
        BigDecimal previous = books.fxClearingReserve();
        var q = books.quoteCrossCurrency("a", "b", Money.parse("0.0101"));
        var r = books.settleAtomicSplit(BUYER, SELLER, TAX, "b", "a", q.receiveAmount(), new BigDecimal("0.173"), q);
        assertTrue(r.success());
        assertEquals(q.quoteSerial(), r.quoteSerial());
        assertEquals(Money.parse("0.0052"), r.buyerPaid());
        assertEquals(Money.parse("0.0083"), r.sellerReceived());
        assertEquals(Money.parse("0.0018"), r.taxReceived());
        assertEquals(q.receiveAmount(), r.sellerReceived().add(r.taxReceived()));
        assertEquals(Money.parse("0.0003"), r.spreadToReserve());
        assertEquals(q.spreadToReserve(), r.spreadToReserve());
        books = books.copyExact();
        assertEquals(previous.add(r.spreadToReserve()), books.fxClearingReserve());
        assertEquals(Money.parse("0.9948"), books.balanceExact(BUYER, "a"));
        assertEquals(r.sellerReceived(), books.balanceExact(SELLER, "b"));
        assertEquals(r.taxReceived(), books.balanceExact(TAX, "b"));
        var a = books.sovereignCurrency("a");
        var b = books.sovereignCurrency("b");
        assertEquals(books.balanceExact(BUYER, "a"), a.moneyStockM());
        assertEquals(q.receiveAmount(), b.moneyStockM());
        assertEquals(Money.ZERO, a.tradeVolumeY());
        assertEquals(q.receiveAmount(), b.tradeVolumeY());
        assertEquals(Money.parse("1.9899"), a.fxFlowNet());
        assertEquals(q.receiveAmount(), b.fxFlowNet());
        books.checkInvariants();
    }

    private BigDecimal wealth() {
        BigDecimal total = books.balanceExact(BUYER, "note");
        for (var q : books.sovereignQuotes())
            total = total.add(books.balanceExact(BUYER, q.currencyId()).multiply(valueOf(q.eMicro(), 6)));
        return total;
    }

    private BigDecimal exactReserve() {
        return books.fxClearingReserve().add(snapshot().get("fxClearingDust").getAsBigDecimal().movePointLeft(10));
    }

    @Test void thousandRoundTripsLoseExactlyTheAccumulatedSpreadIncludingDust() { // #23
        register("a", 1_234_567);
        register("b", 987_653);
        fund("a", valueOf(1000));
        BigDecimal start = wealth(), fees = books.fxClearingReserve(), reserve = exactReserve();
        BigDecimal paidFees = Money.ZERO;
        for (int i = 0; i < 1000; i++) {
            var before = wealth();
            var outward = convert("a", "b", ONE);
            // floor(1 B * E_B / (1.015 * E_A)) is 0.7881 A, costing exactly 1 B.
            var back = convert("b", "a", Money.parse("0.7881"));
            assertEquals(Money.ZERO, books.balanceExact(BUYER, "b"));
            assertTrue(wealth().compareTo(before) < 0);
            paidFees = paidFees.add(outward.spreadToReserve()).add(back.spreadToReserve());
            if (i % 100 == 0) books = books.copyExact();
        }
        assertTrue(paidFees.signum() > 0);
        assertEquals(paidFees, books.fxClearingReserve().subtract(fees));
        assertEquals(0, start.subtract(wealth()).compareTo(exactReserve().subtract(reserve)));
        assertTrue(start.subtract(wealth()).subtract(paidFees).abs().compareTo(Money.UNIT) < 0);
        assertEquals(Money.ZERO, books.sovereignCurrency("a").tradeVolumeY());
        assertEquals(Money.ZERO, books.sovereignCurrency("b").tradeVolumeY());
        assertEquals(books.centralIssuedExact(), books.centralM1Exact());
        books.checkInvariants();
    }

    @Test void weakFlagOrRedLightOnEitherLegRejectsEvenAnOutstandingQuote() { // #24
        register("a", MICRO);
        register("b", MICRO);
        fund("a", TEN);
        var q = books.quoteCrossCurrency("a", "b", ONE);
        var normal = snapshot();
        for (String id : new String[]{"a", "b"}) {
            for (String flag : new String[]{"light", "weakRejected"}) {
                var weak = normal.deepCopy();
                var row = weak.getAsJsonObject("sovereignCurrencies").getAsJsonObject(id);
                if (flag.equals("light")) row.addProperty(flag, "RED");
                else row.addProperty(flag, true);
                load(weak);
                String before = books.toJson();
                var result = books.settleAtomicSplit(BUYER, SELLER, TAX, "b", "a", ONE, ZERO, q);
                assertEquals("weak_currency_rejected", result.code());
                assertEquals("weak_currency_rejected", assertThrows(IllegalArgumentException.class,
                        () -> books.quoteCrossCurrency("a", "b", ONE)).getMessage());
                assertEquals(before, books.toJson());
            }
        }
    }

    @Test void shortByOneQuantumNeverFallsBackToNotesOrPostsAnyLeg() { // #25
        register("a", MICRO);
        register("b", MICRO);
        fund("a", Money.parse("1.0149"));
        assertTrue(books.creditHeld(BUYER, "note", TEN).success());
        assertTrue(books.recordSovereignTrade("b", ONE).success());
        var before = books.toJson();
        var result = books.settleAtomicSplit(BUYER, SELLER, TAX, "b", "a", ONE, new BigDecimal("0.1"), null);
        assertFalse(result.success());
        assertEquals("insufficient_funds", result.code());
        assertEquals(Money.ZERO, result.buyerPaid());
        assertEquals(Money.ZERO, result.spreadToReserve());
        assertEquals(before, books.toJson());
    }

    @Test void noteLegsUseOnlyPrefundedClearingNotesAndNeverIncreaseCentralClaims() {
        register("a", MICRO);
        fund("a", TEN);
        var issued = books.centralIssuedExact();
        assertEquals(Money.parse("10.15"), issued);
        assertEquals(issued, books.centralM1Exact());
        books = books.copyExact();
        var r = books.settleAtomicSplit(BUYER, SELLER, TAX, "note", "a", valueOf(5), new BigDecimal("0.123"), null);
        assertTrue(r.success());
        assertEquals(Money.parse("4.385"), books.balanceExact(SELLER, "note"));
        assertEquals(Money.parse("0.615"), books.balanceExact(TAX, "note"));
        assertEquals(Money.parse("0.225"), books.fxClearingReserve());
        assertEquals(issued, books.centralIssuedExact());
        assertEquals(issued, books.copyExact().centralM1Exact());
        assertEquals("5.15", snapshot().get("fxClearingNotes").getAsString());
        // A price change cannot authorize issuance, nor a draw on an unrelated account.
        var changed = snapshot();
        changed.getAsJsonObject("sovereignCurrencies").getAsJsonObject("a").addProperty("eMicro", 2 * MICRO);
        load(changed);
        var before = books.toJson();
        assertEquals("insufficient_funds",
                books.settleAtomicSplit(BUYER, SELLER, TAX, "note", "a", valueOf(6), ZERO, null).code());
        assertEquals(before, books.toJson());
        books.checkInvariants();
    }

    @Test void interventionCanRetireMarketInventoryButNeverCustomerBalances() {
        assertTrue(books.registerSovereign(SELLER, TAX, "a", HARD_PEG, MICRO).success());
        fund("a", TEN);
        assertTrue(books.creditHeld(TAX, "note", TEN).success());
        assertTrue(books.fundSovereignReserve("a", TEN).success());
        assertTrue(books.issueSovereignToMarket("a", ONE).success());
        assertTrue(books.recordSovereignOutflow("a", valueOf(20)).success());
        books = books.copyExact();
        assertTrue(books.runSovereignMacro(1).success());
        assertEquals(Money.parse("9"), books.sovereignCurrency("a").noteReserve());
        assertEquals(Money.parse("10"), books.copyExact().sovereignCurrency("a").moneyStockM());
        assertEquals(Money.parse("10"), books.balanceExact(BUYER, "a"));
        assertEquals(books.centralIssuedExact(), books.centralM1Exact());
        books.checkInvariants();
    }

    @Test void largeTradeUsesLogOfNoteNotionalAboveThresholdAndBaseSpreadIsBounded() {
        register("a", 2 * MICRO);
        assertEquals(Money.parse("10150"), books.quoteCrossCurrency("note", "a", valueOf(5000)).payAmount());
        // ln(1 + 20000/10000) = 1.098612 in micros.
        assertEquals(Money.parse("20321.9723"), books.quoteCrossCurrency("note", "a", valueOf(10000)).payAmount());
        for (int spread : new int[]{10, 20}) {
            var root = snapshot();
            root.addProperty("fxSpreadPermille", spread);
            root.addProperty("fxLargeThreshold", "2");
            root.addProperty("slipPermille", 2);
            load(root);
            assertEquals(Money.of(valueOf(1000 + spread, 3)), books.quoteCrossCurrency("a", "note", valueOf(2)).payAmount());
            assertEquals(Money.of(valueOf(2 * (1000 + spread), 3).add(new BigDecimal("0.0044"))),
                    books.quoteCrossCurrency("a", "note", valueOf(4)).payAmount());
        }
        for (int spread : new int[]{9, 21}) {
            var invalid = snapshot();
            invalid.addProperty("fxSpreadPermille", spread);
            assertThrows(IllegalArgumentException.class, () -> load(invalid));
        }
    }

    @Test void extremeRatesAndTinyAmountsNeverMakeFreePurchasesOrOverflow() {
        register("a", Long.MAX_VALUE);
        register("b", 1);
        var q = books.quoteCrossCurrency("a", "b", Money.UNIT);
        assertEquals(Money.UNIT, q.payAmount());
        assertEquals(valueOf(Long.MAX_VALUE - 1, 10).setScale(4, RoundingMode.DOWN), q.spreadToReserve());
        var huge = books.quoteCrossCurrency("b", "a", new BigDecimal(BigInteger.TEN.pow(25)));
        assertTrue(huge.payAmount().compareTo(new BigDecimal(BigInteger.TEN.pow(43))) > 0);
    }

    @Test void unionSharesThePriceButKeepsBalancesAndMarketInventorySeparate() {
        register("a", MICRO);
        register("b", 2 * MICRO);
        assertTrue(books.joinCurrencyUnion("ab", "a", "b").success());
        assertTrue(books.issueSovereignToMarket("b", TEN).success());
        fund("a", valueOf(101));
        var root = snapshot();
        root.addProperty("fxSpreadPermille", 10);
        load(root);
        var first = convert("a", "b", valueOf(100));
        assertEquals(Money.parse("101"), first.buyerPaid());
        assertEquals(Money.ZERO, books.balanceExact(BUYER, "a"));
        assertEquals(Money.parse("100"), books.balanceExact(BUYER, "b"));
        var back = convert("b", "a", Money.parse("99.0099"));
        assertEquals(Money.parse("100"), back.buyerPaid());
        books = books.copyExact();
        assertEquals(Money.parse("99.0099"), books.sovereignCurrency("a").moneyStockM());
        assertEquals(Money.parse("10"), books.sovereignCurrency("b").moneyStockM());
        assertEquals(Money.ZERO, books.balanceExact(BUYER, "b"));
        books.checkInvariants();
    }

    @Test void preSettlementRegistryDefaultsAreAdditiveAndInvalidClearingStateIsRejected() {
        register("a", MICRO);
        var old = snapshot();
        for (String key : new String[]{"fxSpreadPermille", "fxLargeThreshold", "slipPermille",
                "fxClearingReserve", "fxClearingNotes", "fxClearingDust"}) old.remove(key);
        load(old);
        assertEquals(Money.ZERO, books.fxClearingReserve());
        assertEquals(Money.parse("1.015"), books.quoteCrossCurrency("a", "note", ONE).payAmount());
        for (String key : new String[]{"fxLargeThreshold", "slipPermille", "fxClearingNotes",
                "fxClearingReserve", "fxClearingDust"}) {
            var invalid = old.deepCopy();
            invalid.addProperty(key, -1);
            assertThrows(IllegalArgumentException.class, () -> load(invalid));
        }
        fund("a", TEN);
        var invalid = snapshot();
        invalid.getAsJsonObject("sovereignCurrencies").getAsJsonObject("a").addProperty("moneyStockM", "9.9999");
        assertThrows(IllegalArgumentException.class, () -> load(invalid));
    }

    @Test void expiryWrongTermsAndWorseRequoteAreAtomicButImprovementIsAccepted() {
        register("a", MICRO);
        assertTrue(books.creditHeld(BUYER, "note", TEN).success());
        var q = books.quoteCrossCurrency("note", "a", ONE);
        var expired = new FxQuote("note", "a", q.payAmount(), q.receiveAmount(), q.spreadToReserve(),
                MICRO, MICRO, q.quoteSerial(), 0);
        var before = books.toJson();
        assertEquals("stale_quote", books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "note", ONE, ZERO, expired).code());
        assertEquals("stale_quote", books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "note", TEN, ZERO, q).code());
        assertEquals(before, books.toJson());
        var settings = snapshot();
        settings.addProperty("fxSpreadPermille", 16);
        load(settings);
        before = books.toJson();
        assertEquals("slippage", books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "note", ONE, ZERO, q).code());
        assertEquals(before, books.toJson());
        settings.addProperty("fxSpreadPermille", 14);
        load(settings);
        var result = books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "note", ONE, ZERO, q);
        assertTrue(result.success());
        assertEquals(Money.parse("1.014"), result.buyerPaid());
        assertEquals(q.quoteSerial(), result.quoteSerial());
    }

    @Test void rejectsInvalidAmountsTaxesAndNonSovereignPairsWithoutPosting() {
        register("a", MICRO);
        var before = books.toJson();
        for (var amount : new BigDecimal[]{null, ZERO, TEN.negate(), new BigDecimal("0.00001")})
            assertEquals("bad_amount", books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "note", amount, ZERO, null).code());
        for (var tax : new BigDecimal[]{null, ONE.negate(), ONE, TEN})
            assertEquals("bad_tax", books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "note", ONE, tax, null).code());
        assertEquals("bad_tax", books.settleAtomicSplit(BUYER, SELLER, null, "a", "note", ONE, ONE.movePointLeft(2), null).code());
        assertEquals("same_currency", books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "a", ONE, ZERO, null).code());
        assertEquals("unknown_currency", books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "b", ONE, ZERO, null).code());
        assertEquals("unknown_sovereign", books.settleAtomicSplit(BUYER, SELLER, TAX, "diamond", "a", ONE, ZERO, null).code());
        assertEquals(before, books.toJson());
    }

    @Test void disabledSovereignsKeepBothLegacyDiamondQuotesAndSnapshotV1() { // #30
        assertTrue(books.creditUnbacked(TAX, "note", BigInteger.valueOf(2000)).success());
        var before = books.toJson();
        assertFalse(snapshot().has("fxClearingReserve"));
        assertFalse(snapshot().has("sovereignCurrencies"));
        assertEquals(1, snapshot().get("version").getAsInt());
        assertEquals("unknown_sovereign",
                books.settleAtomicSplit(BUYER, SELLER, TAX, "a", "note", ONE, ZERO, null).code());
        assertEquals(before, books.toJson());
        books = books.copyExact();
        var sell = books.quoteHardExchange("diamond", "note", BigInteger.ONE);
        var buy = books.quoteHardExchange("note", "diamond", BigInteger.ONE);
        assertEquals(Money.parse("1"), sell.debit());
        assertEquals(Money.parse("0.9803"), sell.credit());
        assertEquals(Money.parse("1.02"), buy.debit());
        assertEquals(Money.parse("1"), buy.credit());
    }
}
