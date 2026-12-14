package dev.jdguo.bank.ledger;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.currency.ConfigJson;
import dev.jdguo.bank.currency.CurrencyDef;
import dev.jdguo.bank.currency.IssuanceBackingMode;
import dev.jdguo.bank.market.NoteRegime;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static dev.jdguo.bank.currency.IssuanceBackingMode.*;
import static dev.jdguo.bank.ledger.CreditPolicyCeilingMode.*;
import static org.junit.jupiter.api.Assertions.*;

class IssuancePolicyRoomTest {
    private final UUID operator = UUID.randomUUID();
    private final UUID player = UUID.randomUUID();

    private static BigInteger n(long amount) { return BigInteger.valueOf(amount); }

    private static BankBooks policy(IssuanceBackingMode mode, long reserve, long ceiling) {
        var books = BankBooks.create(BankConfig.defaults());
        books.setOpeningReserve("copper", BigInteger.ZERO);
        books.setOpeningReserve("diamond", n(reserve));
        books.setLiveIssuanceBackingMode(mode);
        books.setCreditPolicyCeiling(n(ceiling), UNBACKED_OUTSTANDING);
        return books;
    }

    @Test void defaultKeepsTheLegacyCapAndUnrestrictedAdminOverride() {
        var b = BankBooks.create(BankConfig.defaults());
        var note = b.primaryVirtual();
        assertEquals(FULL_RESERVE, b.effectiveMode(note));
        assertEquals(BigDecimal.ONE, note.minReserveRatio());
        assertEquals(BigDecimal.ONE, note.parPerBacking());
        assertEquals(BigDecimal.ONE, note.haircut());
        assertEquals(n(2000), b.collateralRoom(note));
        assertEquals(b.backedRoom(note), b.issuableRoom(note));
        assertEquals(n(0), b.creditPolicyRoom(note));
        String before = b.toJson();
        assertEquals("over_cap", b.creditBacked(operator, "note", n(2001)).code());
        assertEquals("over_collateral", b.creditByPolicy(operator, "note", n(2001)).code());
        assertEquals(before, b.toJson());
        assertTrue(b.creditUnbacked(operator, "note", n(2001)).success());
        assertEquals(Money.of(n(2001)), b.treasuryExact("note"));
        b.checkInvariants();
    }

    @Test void fullIssueLocksBothMetalsAndRetirementRestoresRoom() {
        var b = BankBooks.create(BankConfig.defaults());
        BigInteger room = b.collateralRoom(b.primaryVirtual());
        assertTrue(b.creditBacked(operator, "note", room).success());
        assertEquals(n(1000), b.supply("diamond").locked());
        assertEquals(n(1000000), b.supply("copper").locked());
        assertEquals(n(0), b.issuableRoom(b.primaryVirtual()));
        assertTrue(b.retire(operator, "note", room).success());
        assertEquals(room, b.collateralRoom(b.primaryVirtual()));
        b.checkInvariants();
    }

    @Test void fractionalRatioAndDefinitionSurviveConfigRenameAndSnapshot() {
        var config = JsonParser.parseString(ConfigJson.write(BankConfig.defaults())).getAsJsonObject();
        var definition = config.getAsJsonArray("currencies").get(2).getAsJsonObject();
        definition.addProperty("issuanceBackingMode", "FRACTIONAL_RESERVE");
        definition.addProperty("minReserveRatio", "0.2");
        var parsed = ConfigJson.parse(config.toString());
        var b = BankBooks.create(ConfigJson.parse(ConfigJson.write(parsed)));
        b.setOpeningReserve("diamond", n(100));
        b.setOpeningReserve("copper", n(0));
        assertTrue(b.renameCentralCurrency("测试券", true).success());
        b = b.copyExact();
        var note = b.primaryVirtual();
        assertEquals(FRACTIONAL_RESERVE, note.issuanceBackingMode());
        assertEquals(n(500), b.collateralRoom(note));
        b.setLiveIssuanceBackingMode(SOVEREIGN_CREDIT);
        assertEquals(SOVEREIGN_CREDIT, b.copyExact().effectiveMode(note));
        assertEquals(FULL_RESERVE, b.effectiveMode(b.currency("diamond")));
        assertEquals(FULL_RESERVE, CurrencyDef.orphan("missing").issuanceBackingMode());
        b.setLiveIssuanceBackingMode(null);
        assertEquals(FRACTIONAL_RESERVE, b.effectiveMode(note));
        assertTrue(b.creditByPolicy(operator, "note", n(500)).success());
        assertEquals(n(100), b.supply("diamond").locked());
    }

    @Test void retiringOneFractionalNoteCannotFreeThePledgeForFourOtherNotes() {
        var snapshot = JsonParser.parseString(policy(FRACTIONAL_RESERVE, 2, 0).toJson()).getAsJsonObject();
        snapshot.getAsJsonObject("currencies").getAsJsonObject("note").addProperty("minReserveRatio", "0.2");
        var b = BankBooks.fromJson(snapshot.toString(), BankConfig.defaults());
        assertTrue(b.creditByPolicy(operator, "note", n(10)).success());
        assertTrue(b.retire(operator, "note", n(1)).success());
        assertEquals(n(2), b.supply("diamond").locked());
        assertEquals(n(0), b.collateralRoom(b.primaryVirtual()));
        assertTrue(b.retire(operator, "note", n(4)).success());
        assertEquals(n(1), b.supply("diamond").locked());
        assertTrue(b.retire(operator, "note", n(5)).success());
        assertEquals(n(0), b.supply("diamond").locked());
        b.checkInvariants();
    }

    @Test void unbackedCreditUsesOnlyTheRemainingCeilingIncludingFractionalBalances() {
        var b = policy(FRACTIONAL_RESERVE, 100, 1000);
        assertTrue(b.creditUnbacked(operator, "note", n(200)).success());
        assertEquals(n(800), b.creditPolicyRoom(b.primaryVirtual()));
        assertTrue(b.creditUnbacked(operator, "note", new BigDecimal("0.0001")).success());
        assertEquals(n(799), b.creditPolicyRoom(b.primaryVirtual()));
        assertEquals("over_policy", b.creditUnbacked(operator, "note", n(800)).code());
        assertTrue(b.creditUnbacked(operator, "note", new BigDecimal("799.9999")).success());
        assertEquals(n(0), b.creditPolicyRoom(b.primaryVirtual()));
        assertEquals("over_policy", b.creditUnbacked(operator, "note", Money.UNIT).code());
        b.checkInvariants();
    }

    @Test void sovereignCreditDoesNotPledgeEvenWhenCollateralIsAvailable() {
        var b = policy(SOVEREIGN_CREDIT, 1000, 500);
        assertEquals(n(500), b.issuableRoom(b.primaryVirtual()));
        assertTrue(b.creditByPolicy(operator, "note", n(300)).success());
        assertEquals(n(0), b.supply("diamond").locked());
        assertEquals(b.supply("note").anchor(), b.supply("note").reserve());
        assertEquals(n(200), b.issuableRoom(b.primaryVirtual()));
        assertEquals("over_policy", b.creditByPolicy(operator, "note", n(201)).code());
        assertTrue(b.creditByPolicy(operator, "note", n(200)).success());
        assertEquals(n(0), b.issuableRoom(b.primaryVirtual()));
        assertEquals(Money.of(n(500)), b.centralIssuedExact());
        b.checkInvariants();
    }

    @Test void mixedIssueFillsCollateralFirstAndRetiresCreditFirst() {
        var b = policy(FRACTIONAL_RESERVE, 50, 100);
        var note = b.primaryVirtual();
        assertEquals(n(150), b.issuableRoom(note));
        var posted = b.creditByPolicy(operator, "note", n(120));
        assertTrue(posted.success());
        assertEquals(n(120), posted.amount());
        assertEquals(n(50), b.supply("diamond").locked());
        assertEquals(n(50), b.supply("note").reserve().subtract(b.supply("note").anchor()));
        assertEquals(n(30), b.creditPolicyRoom(note));
        assertEquals(Money.of(n(120)), b.treasuryExact("note"));
        assertEquals(Money.ZERO, b.balanceExact(operator, "note"));
        assertTrue(b.retire(operator, "note", n(70)).success());
        assertEquals(n(50), b.supply("diamond").locked());
        assertEquals(n(100), b.creditPolicyRoom(note));
        assertTrue(b.retire(operator, "note", n(20)).success());
        assertEquals(n(30), b.supply("diamond").locked());
        assertEquals(n(120), b.issuableRoom(note));
        b.checkInvariants();
    }

    @Test void overPolicyAndInvalidRequestsNeverPostTheCollateralLeg() {
        var b = policy(FRACTIONAL_RESERVE, 50, 100);
        String before = b.toJson();
        assertEquals("over_policy", b.creditByPolicy(operator, "note", n(151)).code());
        assertEquals("not_issuable", b.creditByPolicy(operator, "diamond", n(1)).code());
        assertEquals("unknown_currency", b.creditByPolicy(operator, "missing", n(1)).code());
        for (var amount : new BigInteger[]{null, n(0), n(-1)})
            assertEquals("bad_amount", b.creditByPolicy(operator, "note", amount).code());
        assertEquals(before, b.toJson());
    }

    @Test void totalLiabilityGapCountsLockedMetalOnceAndDoesNotSpendCustody() {
        var b = policy(FRACTIONAL_RESERVE, 50, 100);
        assertTrue(b.creditBacked(operator, "note", n(40)).success());
        assertTrue(b.creditUnbacked(operator, "note", n(30)).success());
        assertTrue(b.deposit(player, "diamond", n(1000)).success());
        assertEquals(n(70), b.creditPolicyRoom(b.primaryVirtual()));
        b.setCreditPolicyCeiling(n(100), TOTAL_LIABILITY_GAP);
        var copy = b.copyExact();
        assertEquals(TOTAL_LIABILITY_GAP, copy.creditPolicyCeilingMode());
        assertEquals(n(80), copy.creditPolicyRoom(copy.primaryVirtual()));
        assertEquals("over_policy", copy.creditByPolicy(operator, "note", n(81)).code());
        assertTrue(copy.creditByPolicy(operator, "note", n(80)).success());
        assertEquals(n(0), copy.creditPolicyRoom(copy.primaryVirtual()));
        copy.checkInvariants();
    }

    @Test void mixedTotalGapCannotRoundAwayAnExistingFractionalClaim() {
        var b = policy(FRACTIONAL_RESERVE, 50, 100);
        b.setCreditPolicyCeiling(n(100), TOTAL_LIABILITY_GAP);
        assertTrue(b.creditHeld(player, "note", Money.UNIT).success());
        assertEquals(n(149), b.issuableRoom(b.primaryVirtual()));
        String before = b.toJson();
        assertEquals("over_policy", b.creditByPolicy(operator, "note", n(150)).code());
        assertEquals(before, b.toJson());
        assertTrue(b.creditByPolicy(operator, "note", n(149)).success());
        assertEquals(n(0), b.creditPolicyRoom(b.primaryVirtual()));
        b.checkInvariants();
    }

    @Test void totalGapAndPledgesUseTheSameWholeCopperConversion() {
        var b = policy(FRACTIONAL_RESERVE, 10, 100);
        b.setOpeningReserve("copper", n(13));
        b.setCreditPolicyCeiling(n(100), TOTAL_LIABILITY_GAP);
        BigInteger room = b.issuableRoom(b.primaryVirtual());
        assertEquals(n(123), room);
        assertTrue(b.creditByPolicy(operator, "note", room).success());
        assertEquals(n(0), b.issuableRoom(b.primaryVirtual()));
        assertTrue(b.retire(operator, "note", n(1)).success());
        assertEquals(n(1), b.creditPolicyRoom(b.primaryVirtual()));
        b.checkInvariants();
    }

    @Test void targetRateUsesPolicyAndRejectsAChangedCeiling() {
        for (var mode : IssuanceBackingMode.values()) {
            var b = policy(mode, 50, 100);
            b.setAlpha("note", BigDecimal.ZERO);
            String before = b.toJson();
            var plan = b.previewCentralIssue(new BigDecimal("0.5"));
            assertEquals(before, b.toJson());
            assertEquals(mode != FULL_RESERVE, plan.allowed());
            if (!plan.allowed()) continue;
            assertEquals(n(100), plan.amount());
            var copy = b.copyExact();
            b.setCreditPolicyCeiling(n(99), UNBACKED_OUTSTANDING);
            assertEquals("stale_preview", b.confirmCentralIssue(operator, plan).code());
            assertTrue(copy.confirmCentralIssue(operator, plan).success());
            assertEquals(mode == FRACTIONAL_RESERVE ? n(50) : n(0), copy.supply("diamond").locked());
            assertEquals(plan.resultingRate(), copy.unitsPer("diamond", "note"));
            copy.checkInvariants();
        }
    }

    @Test void retirementOnlyUsesTreasuryAndLeavesPlayerClaimsIntact() {
        var b = policy(FRACTIONAL_RESERVE, 50, 100);
        assertTrue(b.deposit(player, "diamond", n(90)).success());
        assertTrue(b.creditByPolicy(operator, "note", n(60)).success());
        assertTrue(b.creditHeld(player, "note", n(12)).success());
        String before = b.toJson();
        assertEquals("insufficient_issue", b.retire(operator, "note", n(61)).code());
        assertEquals(before, b.toJson());
        assertTrue(b.retire(operator, "note", n(60)).success());
        assertEquals(Money.ZERO, b.treasuryExact("note"));
        assertEquals(n(90), b.supply("diamond").depositVault());
        assertEquals(n(90), b.balance(player, "diamond"));
        assertEquals(n(12), b.balance(player, "note"));
        b.checkInvariants();
    }

    private static JsonObject legacy(BankBooks books) {
        var snapshot = JsonParser.parseString(books.toJson()).getAsJsonObject();
        snapshot.remove("issuancePolicyVersion");
        snapshot.remove("liveIssuanceBackingMode");
        snapshot.remove("creditPolicyCeiling");
        snapshot.remove("creditPolicyCeilingMode");
        snapshot.getAsJsonObject("currencies").entrySet().forEach(e ->
                e.getValue().getAsJsonObject().remove("issuanceBackingMode"));
        return snapshot;
    }

    @Test void oldSnapshotPreservesAccountsEscrowPersonalNotesAndHardQuotes() {
        var b = BankBooks.create(BankConfig.defaults());
        assertTrue(b.deposit(player, "diamond", n(10)).success());
        assertTrue(b.creditUnbacked(operator, "note", n(100)).success());
        assertTrue(b.creditHeld(player, "note", n(30)).success());
        assertTrue(b.freezeContractEscrow(player, operator, "note", n(5), "c", "op").success());
        assertTrue(b.createPersonalNote(player, "TST", NoteRegime.FLOAT, "diamond", n(1)).success());
        assertTrue(b.issuePersonalNoteUnbacked(player, n(8)).success());
        var account = new ModuleSavings("test", player, "payroll", UUID.randomUUID());
        assertTrue(b.openModuleSavings(account).success());
        assertTrue(b.fundModuleSavings(account, player, n(3), UUID.randomUUID()).success());
        var snapshot = legacy(b);
        var loaded = BankBooks.fromJson(snapshot.toString(), BankConfig.defaults());
        assertEquals(1, snapshot.get("version").getAsInt());
        assertEquals(FULL_RESERVE, loaded.effectiveMode(loaded.primaryVirtual()));
        assertEquals(n(0), loaded.creditPolicyCeiling());
        assertEquals(UNBACKED_OUTSTANDING, loaded.creditPolicyCeilingMode());
        assertEquals(snapshot, legacy(loaded));
        assertEquals(account, loaded.moduleSavings(account.id()));
        assertEquals(n(5), loaded.contractEscrowStatus("c").locked());
        assertTrue(loaded.freezeContractEscrow(player, operator, "note", n(5), "c", "op").success());
        assertEquals(b.balance(player, "note"), loaded.balance(player, "note"));
        for (String pay : new String[]{"note", "diamond"}) {
            String receive = "note".equals(pay) ? "diamond" : "note";
            var quote = b.quoteHardExchange(pay, receive, n(1));
            assertNotNull(quote);
            assertEquals(quote, loaded.quoteHardExchange(pay, receive, n(1)));
        }
        loaded.checkInvariants();
    }
}
