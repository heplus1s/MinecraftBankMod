package dev.jdguo.bank.ledger;

import dev.jdguo.bank.currency.BankConfig;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LightUnitArcadeTest {
    private final UUID unit = UUID.randomUUID(), marker = UUID.randomUUID(), other = UUID.randomUUID();
    private static final String VENUE = "arcadehall_light_units";
    private static final String HUMAN_VENUE = "arcadehall";

    private static BigDecimal d(String amount) { return new BigDecimal(amount); }
    private static void ok(TxResult result) { assertTrue(result.success(), result.message()); }

    private BankBooks funded() {
        var bank = BankBooks.create(BankConfig.defaults());
        for (var currency : new String[]{"note", "copper", "diamond"}) bank.setAlpha(currency, BigDecimal.ZERO);
        bank.setReserve("diamond", BigInteger.valueOf(1000));
        ok(bank.creditUnbacked(other, "note", BigInteger.valueOf(1000)));
        ok(bank.transferTreasury(unit, "note", d("5.5000"), false));
        ok(bank.transferTreasury(other, "note", d("2"), false));
        return bank;
    }

    @Test void realCustodyMovesBothWaysAndReceiptsBindEveryParameterAcrossReload() {
        var bank = funded();
        ok(bank.moveExternalFunds(VENUE, other, true, d("0.5"), bank.externalTreasuryQuote(), VENUE+"_"+UUID.randomUUID()));
        assertEquals(5000L, bank.lightUnitArcadeVenueAvailable().longValue());
        var lose = UUID.randomUUID();
        var win = UUID.randomUUID();
        var issued = bank.centralIssuedExact();
        assertEquals("NOT_FOUND", bank.lightUnitArcadeReceipt(unit, marker, 5000, 0, lose));
        ok(bank.postLightUnitArcadeRound(unit, marker, 5000, 0, lose));
        assertEquals(50_000L, bank.lightUnitArcadeAvailable(unit).longValue());
        // Win withdraws only the actual net loss from the reserve.
        ok(bank.postLightUnitArcadeRound(unit, marker, 5000, 10000, win));
        assertEquals(55_000L, bank.lightUnitArcadeAvailable(unit).longValue());
        var restored = BankBooks.fromJson(bank.toJson(), BankConfig.defaults());
        assertEquals("PAID", restored.lightUnitArcadeReceipt(unit, marker, 5000, 10000, win));
        assertEquals("CONFLICT", restored.lightUnitArcadeReceipt(unit, UUID.randomUUID(), 5000, 10000, win));
        assertEquals("CONFLICT", restored.lightUnitArcadeReceipt(unit, marker, 5000, 0, win));
        assertEquals("CONFLICT", restored.lightUnitArcadeReceipt(other, marker, 5000, 10000, win));
        assertFalse(restored.postLightUnitArcadeRound(unit, marker, 5000, 10000, win).success());
        assertEquals(55_000L, restored.lightUnitArcadeAvailable(unit).longValue());
        assertEquals(20_000L, restored.lightUnitArcadeAvailable(other).longValue());
        assertEquals(0, issued.compareTo(restored.centralIssuedExact()));
        assertFalse(restored.externalTransferRecorded(VENUE, VENUE + "_" + win));
        assertEquals(2, restored.externalSpending(unit).size());
        assertTrue(restored.externalSpending(other).isEmpty());
        assertEquals(5000L, restored.lightUnitArcadeVenueAvailable().longValue());
        assertEquals("insufficient_funds", restored.creditFromExternal(VENUE, other, d("0.5001"), VENUE+"_"+UUID.randomUUID()).code());
        restored.checkInvariants();
    }

    @Test void insolvencyMinimumRetentionAndInvalidBoundsLeaveEntireLedgerUnchanged() {
        var bank = funded();
        ok(bank.moveExternalFunds(HUMAN_VENUE, other, true, d("3"), bank.externalTreasuryQuote(), HUMAN_VENUE+"_"+UUID.randomUUID()));
        assertEquals(0L, bank.lightUnitArcadeVenueAvailable().longValue(), "Existing human venue is not worker venue backing");
        var before = bank.toJson();
        assertEquals("insufficient_funds", bank.postLightUnitArcadeRound(unit, marker, 1, 2, UUID.randomUUID()).code());
        assertEquals("insufficient_funds", bank.postLightUnitArcadeRound(unit, marker, 1, 0, UUID.randomUUID()).code());
        assertEquals("insufficient_funds", bank.postLightUnitArcadeRound(other, marker, 1, 0, UUID.randomUUID()).code());
        assertEquals("invalid_arcade_round", bank.postLightUnitArcadeRound(unit, marker, 10001, 0, UUID.randomUUID()).code());
        assertEquals("invalid_arcade_round", bank.postLightUnitArcadeRound(unit, marker, 100, 300, UUID.randomUUID()).code());
        assertEquals(before, bank.toJson());
    }
}
