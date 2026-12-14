package dev.jdguo.bank.sovereign;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.jdguo.bank.api.SovereignCurrencies;
import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.CentralAdjustment;
import dev.jdguo.bank.ledger.CentralChannel;
import dev.jdguo.bank.ledger.CentralDashboard;
import dev.jdguo.bank.ledger.Money;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.persistence.BankWorldState;
import dev.jdguo.bank.text.BankPhrases;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static dev.jdguo.bank.sovereign.ExchangeRateRegime.*;
import static dev.jdguo.bank.sovereign.MacroMath.MICRO;
import static org.junit.jupiter.api.Assertions.*;

class SovereignRegistryTest {
    private final UUID issuer = new UUID(1, 2), treasury = new UUID(1, 3);
    private final BankBooks books = BankBooks.create(BankConfig.defaults());

    private JsonObject snapshot() {
        return JsonParser.parseString(books.toJson()).getAsJsonObject();
    }

    @Test void registrationHasOnlyTheFiveFinancialArgumentsAndRejectsCollisions() {
        for (Class<?> type : List.of(SovereignCurrencies.class, BankBooks.class)) {
            var signatures = Arrays.stream(type.getDeclaredMethods())
                    .filter(m -> m.getName().equals("registerSovereign")).toList();
            assertEquals(1, signatures.size());
            assertArrayEquals(new Class<?>[] {UUID.class, UUID.class, String.class, ExchangeRateRegime.class, long.class},
                    signatures.get(0).getParameterTypes());
        }
        String before = books.toJson();
        for (String id : new String[]{null, "note", "diamond", "copper", "", "ABC", "with space", "a".repeat(33)}) {
            assertFalse(books.registerSovereign(issuer, treasury, id, HARD_PEG, MICRO).success());
        }
        assertFalse(books.registerSovereign(null, treasury, "a", FREE_FLOAT, MICRO).success());
        assertFalse(books.registerSovereign(issuer, null, "a", FREE_FLOAT, MICRO).success());
        assertFalse(books.registerSovereign(issuer, treasury, "a", null, MICRO).success());
        assertFalse(books.registerSovereign(issuer, treasury, "a", HARD_PEG, 0).success());
        assertEquals("union_required", books.registerSovereign(issuer, treasury, "a", CURRENCY_UNION, MICRO).code());
        assertEquals(before, books.toJson());
        assertTrue(books.registerSovereign(issuer, treasury, "a_2", FREE_FLOAT, MICRO).success());
        assertEquals("currency_conflict", books.registerSovereign(treasury, issuer, "a_2", HARD_PEG, 1).code());
        assertEquals(issuer, books.sovereignCurrency("a_2").issuerId());
        assertNull(books.currency("a_2"));
        assertNull(books.quoteHardExchange("a_2", "note", BigInteger.ONE));
    }

    @Test void disabledRegistryIsAbsentAndMacroIsAnExactNoOp() {
        assertTrue(books.creditHeld(issuer, "note", BigInteger.TEN).success());
        String before = books.toJson();
        assertFalse(snapshot().has("sovereignCurrencies"));
        assertFalse(CentralDashboard.of(books).json().has("sovereignQuotes"));
        var copy = books.copyExact();
        assertFalse(copy.sovereignMacroDue(0));
        assertFalse(copy.runSovereignMacro(99).success());
        assertEquals("unknown_sovereign", copy.recordSovereignTrade("a", BigDecimal.ONE).code());
        assertEquals(before, copy.toJson());
        var quote = books.quoteHardExchange("diamond", "note", BigInteger.ONE);
        assertNotNull(quote);
        assertTrue(copy.registerSovereign(issuer, treasury, "a", FREE_FLOAT, MICRO).success());
        assertTrue(copy.runSovereignMacro(0).success());
        assertEquals(quote, copy.quoteHardExchange("diamond", "note", BigInteger.ONE));
        assertEquals(1, JsonParser.parseString(copy.toJson()).getAsJsonObject().get("version").getAsInt());
    }

    @Test void runtimePublishesImmutableSnapshotsAndDoesNotWriteWithoutServerThread() {
        var oldState = BankRuntime.state;
        try {
            BankRuntime.state = new BankWorldState(books);
            assertEquals("bank_not_ready", SovereignCurrencies.registerSovereign(issuer, treasury, "a", FREE_FLOAT, MICRO).code());
            assertTrue(SovereignCurrencies.listAll().isEmpty());
            assertTrue(SovereignCurrencies.find("note").isEmpty());
            assertEquals(MICRO, SovereignCurrencies.eMicro("note").orElseThrow());
            assertTrue(SovereignCurrencies.eMicro("unknown").isEmpty());
            assertTrue(books.registerSovereign(issuer, treasury, "a", FREE_FLOAT, MICRO).success());
            var outputs = SovereignCurrencies.listAll();
            assertThrows(UnsupportedOperationException.class, outputs::clear);
            assertEquals(outputs.get(0), SovereignCurrencies.find("a").orElseThrow());
            assertTrue(books.recordSovereignOutflow("a", BigDecimal.TEN).success());
            assertTrue(books.runSovereignMacro(1).success());
            assertEquals(MICRO, outputs.get(0).eMicro());
            assertEquals(950_000, SovereignCurrencies.eMicro("a").orElseThrow());
        } finally {
            BankRuntime.state = oldState;
        }
    }

    @Test void previewReportsFrozenRatesAndCannotCommitAfterMacroDay() {
        assertTrue(books.registerSovereign(issuer, treasury, "a", MANAGED_FLOAT, 1_000_001).success());
        String before = books.toJson();
        var preview = CentralAdjustment.preview(books, CentralChannel.FISCAL_INFRA, "5");
        assertTrue(preview.allowed());
        assertEquals(preview.before().sovereignQuotes(), preview.after().sovereignQuotes());
        var row = preview.json().getAsJsonObject("after").getAsJsonArray("sovereignQuotes").get(0).getAsJsonObject();
        assertEquals(1_000_001, row.get("eMicro").getAsLong());
        assertEquals(MICRO, row.get("pMicro").getAsLong());
        assertEquals("GREEN", row.get("light").getAsString());
        assertTrue(BankPhrases.centralPreview(preview).stream().anyMatch(line -> line.zh().equals("a  E 1.000001  P 1  GREEN")));
        assertEquals(before, books.toJson());
        assertTrue(books.runSovereignMacro(1).success());
        assertEquals("stale_preview", preview.confirm(books).code());
    }

    @Test void fundingAndInputFailuresLeaveTheLedgerUntouched() {
        assertTrue(books.registerSovereign(issuer, treasury, "a", HARD_PEG, MICRO).success());
        assertTrue(books.creditHeld(treasury, "note", BigInteger.TEN).success());
        String before = books.toJson();
        assertEquals("insufficient_funds", books.fundSovereignReserve("a", Money.parse("10.0001")).code());
        assertEquals("insufficient_funds", books.postSovereignInflow("a", issuer, BigDecimal.ONE).code());
        assertFalse(books.fundSovereignReserve("a", BigDecimal.ONE.negate()).success());
        assertFalse(books.postSovereignInflow("a", treasury, new BigDecimal("0.00001")).success());
        assertFalse(books.issueSovereignToMarket("a", null).success());
        assertFalse(books.recordSovereignTrade("a", BigDecimal.ONE.negate()).success());
        assertFalse(books.recordSovereignOutflow("a", BigDecimal.ONE.negate()).success());
        assertEquals(before, books.toJson());
    }

    @Test void policyAndPendingActivityRoundTripWithoutChangingSignsOrPrecision() {
        assertTrue(books.registerSovereign(issuer, treasury, "a", FREE_FLOAT, MICRO).success());
        assertTrue(books.recordSovereignOutflow("a", Money.parse("47.1234")).success());
        assertTrue(books.recordSovereignTrade("a", Money.parse("2.0001")).success());
        var json = snapshot();
        assertEquals(1, json.get("sovereignLedgerVersion").getAsInt());
        assertEquals("-47.1234", json.getAsJsonObject("sovereignCurrencies").getAsJsonObject("a").get("fxFlowNet").getAsString());
        json.getAsJsonObject("sovereignMacroPolicy").addProperty("alphaMicro", 0);
        var copy = BankBooks.fromJson(json.toString(), BankConfig.defaults()).copyExact();
        assertTrue(copy.runSovereignMacro(10).success());
        assertEquals(MICRO, copy.sovereignCurrency("a").eMicro());
        assertTrue(books.runSovereignMacro(10).success());
        assertNotEquals(MICRO, books.sovereignCurrency("a").eMicro());
        String closed = books.toJson();
        assertFalse(books.sovereignMacroDue(10));
        assertFalse(books.runSovereignMacro(10).success());
        assertEquals(closed, books.toJson());
    }

    @Test void invalidSnapshotCannotShadowACommodityOrBypassTheUnionLead() {
        assertTrue(books.registerSovereign(issuer, treasury, "a", HARD_PEG, MICRO).success());
        var json = snapshot();
        var currencies = json.getAsJsonObject("sovereignCurrencies");
        currencies.add("diamond", currencies.remove("a"));
        assertThrows(IllegalArgumentException.class, () -> BankBooks.fromJson(json.toString(), BankConfig.defaults()));
        assertTrue(books.registerSovereign(issuer, treasury, "b", FREE_FLOAT, MICRO).success());
        assertTrue(books.joinCurrencyUnion("shared", "a", "b").success());
        var invalid = snapshot();
        invalid.remove("currencyUnions");
        assertThrows(IllegalArgumentException.class, () -> BankBooks.fromJson(invalid.toString(), BankConfig.defaults()));
        var negative = snapshot();
        negative.getAsJsonObject("sovereignCurrencies").getAsJsonObject("b").addProperty("noteReserve", "-1");
        assertThrows(IllegalArgumentException.class, () -> BankBooks.fromJson(negative.toString(), BankConfig.defaults()));
    }
}
