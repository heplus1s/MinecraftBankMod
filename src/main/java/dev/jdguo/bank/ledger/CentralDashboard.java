package dev.jdguo.bank.ledger;

import com.google.gson.JsonObject;
import dev.jdguo.bank.currency.IssuanceBackingMode;
import java.math.BigDecimal;
import java.math.BigInteger;

/** Gross note liabilities include treasury holdings. Public M1 excludes them. */
public record CentralDashboard(BigDecimal liabilities, BigDecimal publicM1, BigInteger diamondEquivalentFree,
        BigInteger collateralRoom, BigInteger creditPolicyRoom, IssuanceBackingMode mode, BigDecimal officialRate) {
    public static CentralDashboard of(BankBooks books) {
        var note = books.primaryVirtual();
        if (note == null) return null;
        return new CentralDashboard(books.centralIssuedExact(), books.centralM1Exact(), books.diamondEquivalentFree(),
                books.collateralRoom(note), books.creditPolicyRoom(note), books.effectiveMode(note),
                books.unitsPer("diamond", note.id()));
    }

    public JsonObject json() {
        JsonObject row = new JsonObject();
        row.addProperty("liabilities", Money.stored(liabilities));
        row.addProperty("publicM1", Money.stored(publicM1));
        row.addProperty("diamondEquivalentFree", diamondEquivalentFree.toString());
        row.addProperty("collateralRoom", collateralRoom.toString());
        row.addProperty("creditPolicyRoom", creditPolicyRoom.toString());
        row.addProperty("mode", mode.name());
        if (officialRate != null) row.addProperty("officialRate", Money.stored(officialRate));
        return row;
    }
}
