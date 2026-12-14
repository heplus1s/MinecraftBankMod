package dev.jdguo.bank.ledger;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.jdguo.bank.currency.IssuanceBackingMode;
import dev.jdguo.bank.sovereign.SovereignQuote;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;

/** Gross note liabilities include treasury holdings. Public M1 excludes them. */
public record CentralDashboard(BigDecimal liabilities, BigDecimal publicM1, BigInteger diamondEquivalentFree,
        BigInteger collateralRoom, BigInteger creditPolicyRoom, IssuanceBackingMode mode, BigDecimal officialRate,
        List<SovereignQuote> sovereignQuotes) {
    public CentralDashboard {
        sovereignQuotes = List.copyOf(sovereignQuotes);
    }

    public static CentralDashboard of(BankBooks books) {
        var note = books.primaryVirtual();
        if (note == null) return null;
        return new CentralDashboard(books.centralIssuedExact(), books.centralM1Exact(), books.diamondEquivalentFree(),
                books.collateralRoom(note), books.creditPolicyRoom(note), books.effectiveMode(note),
                books.unitsPer("diamond", note.id()), books.sovereignQuotes());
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
        if (!sovereignQuotes.isEmpty()) {
            JsonArray quotes = new JsonArray();
            for (var quote : sovereignQuotes) {
                JsonObject q = new JsonObject();
                q.addProperty("currencyId", quote.currencyId());
                q.addProperty("eMicro", quote.eMicro());
                q.addProperty("pMicro", quote.pMicro());
                q.addProperty("light", quote.light().name());
                q.addProperty("weakRejected", quote.isWeakRejected());
                q.addProperty("display", quote.display());
                quotes.add(q);
            }
            row.add("sovereignQuotes", quotes);
        }
        return row;
    }
}
