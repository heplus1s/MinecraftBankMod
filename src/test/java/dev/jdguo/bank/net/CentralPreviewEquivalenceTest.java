package dev.jdguo.bank.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.currency.IssuanceBackingMode;
import dev.jdguo.bank.ledger.*;
import dev.jdguo.bank.text.BankPhrases;
import dev.jdguo.bank.text.BankTalk;
import dev.jdguo.bank.text.Spoken;
import dev.jdguo.bank.text.Tone;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;
import net.minecraft.text.ClickEvent;
import org.junit.jupiter.api.Test;

import static dev.jdguo.bank.net.CentralAdjustmentUi.*;
import static org.junit.jupiter.api.Assertions.*;

class CentralPreviewEquivalenceTest {
    private final UUID operator = UUID.randomUUID();
    private final BankUiNetwork.Session session = new BankUiNetwork.Session("管理", true);
    private final BankBooks books = BankBooks.create(BankConfig.defaults());

    private CentralAdjustment fiscal(String quantity) {
        return quote(books, "fiscal_infra", quantity, "diamond");
    }

    @Test void tamperingExpiryAndReplayCannotPost() {
        String before = books.toJson();
        var pending = stage(session, fiscal("10"), 1000);
        assertEquals("invalid_token", consume(session, pending.token() + "x", 2000, q -> fail()).code());
        assertEquals("expired_preview", consume(session, pending.token(), 61000, q -> fail()).code());
        assertEquals(before, books.toJson());
        var next = stage(session, fiscal("10"), 62000);
        assertNotEquals(pending.token(), next.token());
        assertTrue(consume(session, next.token(), 121999, q -> q.confirm(books)).success());
        String posted = books.toJson();
        assertEquals("invalid_token", consume(session, next.token(), 121999, q -> fail()).code());
        assertEquals(posted, books.toJson());
    }

    @Test void cancellationReplacementAndNonAdminSessionsCannotApprove() {
        var customer = new BankUiNetwork.Session("柜台", false);
        String before = books.toJson();
        assertNull(stage(customer, fiscal("10"), 0));
        var first = stage(session, fiscal("10"), 0);
        var next = stage(session, fiscal("20"), 1);
        assertEquals("denied", consume(customer, next.token(), 2, q -> fail()).code());
        assertEquals(0, cancel(session, first.token()));
        assertEquals("invalid_token", consume(session, first.token(), 2, q -> fail()).code());
        assertEquals(1, cancel(session, next.token()));
        assertEquals("invalid_token", consume(session, next.token(), 2, q -> fail()).code());
        assertEquals(before, books.toJson());
    }

    @Test void staleLedgerOrPolicyConsumesTokenEvenWhenConfirmationFails() {
        var pending = stage(session, fiscal("10"), 0);
        assertTrue(books.deposit(operator, "diamond", BigInteger.ONE).success());
        String before = books.toJson();
        assertEquals("stale_preview", consume(session, pending.token(), 2, q -> q.confirm(books)).code());
        assertNull(session.adjustment);
        assertEquals(before, books.toJson());
        var other = stage(session, fiscal("10"), 10);
        books.setLiveIssuanceBackingMode(IssuanceBackingMode.SOVEREIGN_CREDIT);
        before = books.toJson();
        assertEquals("stale_preview", consume(session, other.token(), 11, q -> q.confirm(books)).code());
        assertEquals(before, books.toJson());
    }

    @Test void chatAndGuiUseTheSameQuoteAndPostExactlyItsConsequencesForAllChannels() {
        books.setAlpha("note", BigDecimal.ZERO);
        books.setOpeningReserve("copper", BigInteger.ZERO);
        assertTrue(books.creditUnbacked(operator, "note", BigInteger.valueOf(100)).success());
        String before = books.toJson();
        for (var channel : CentralChannel.values()) {
            String input = channel == CentralChannel.FX_DEFEND_SELL ? "8" : "25";
            var chat = quote(books, channel.name(), input, "diamond");
            var gui = packetQuote(books, new String[]{"admin-adjust-preview", channel.name(), input});
            assertTrue(chat.allowed(), chat.reason());
            assertEquals(channel, chat.channel());
            assertEquals(chat, gui);
            assertEquals(before, books.toJson());
            var pending = stage(session, chat, System.currentTimeMillis());
            var payload = new JsonObject();
            addPreview(payload, session);
            var sent = payload.getAsJsonObject("centralAdjustmentPreview");
            assertEquals(pending.token(), sent.get("token").getAsString());
            assertEquals(gui.amount(), sent.get("amount").getAsBigInteger());
            assertEquals(gui.after().json(), sent.getAsJsonObject("after"));
            var candidate = books.copyExact();
            var result = consume(session, sent.get("token").getAsString(), System.currentTimeMillis(), approved -> {
                assertSame(chat, approved);
                return approved.confirm(candidate);
            });
            assertTrue(result.success(), result.message());
            assertEquals(chat.amount(), result.amount());
            assertEquals(chat.after(), CentralDashboard.of(candidate));
            assertEquals(chat.rateAfter(), candidate.unitsPer("diamond", "note"));
            assertEquals(chat.treasuryAfter(), candidate.treasuryExact(chat.currency()));
            assertEquals(chat.reserveAfter(), candidate.supply(chat.currency()).reserveExact());
            candidate.checkInvariants();
        }
        assertEquals(before, books.toJson());
    }

    @Test void quantityRemainsUnbackedAndCannotBypassPolicyThroughLegacyPackets() {
        assertTrue(fiscal("5000").allowed());
        books.setLiveIssuanceBackingMode(IssuanceBackingMode.FRACTIONAL_RESERVE);
        books.setCreditPolicyCeiling(BigInteger.TEN, CreditPolicyCeilingMode.UNBACKED_OUTSTANDING);
        var preview = fiscal("10");
        assertEquals(preview, packetQuote(books, "admin-adjust-preview quantity increase 10".split(" ")));
        assertEquals(BigInteger.ZERO, preview.after().creditPolicyRoom());
        assertEquals(preview.before().diamondEquivalentFree(), preview.after().diamondEquivalentFree());
        var denied = packetQuote(books, "admin-adjust-preview quantity increase 11".split(" "));
        assertFalse(denied.allowed());
        var invalid = stage(session, denied, 1);
        assertEquals("invalid_preview", consume(session, invalid.token(), 2, q -> fail()).code());
        assertFalse(quote(books, "unknown", "10", "diamond").allowed());
        assertTrue(preview.confirm(books).success());
        assertEquals(BigInteger.ZERO, books.supply("diamond").locked());
        assertEquals(BigInteger.ZERO, books.supply("copper").locked());
        assertEquals(Money.of(BigInteger.TEN), books.treasuryExact("note"));
    }

    @Test void dashboardUsesGrossIssuedStockAndDistinguishesPublicM1AndMissingRate() {
        var empty = CentralDashboard.of(books);
        assertNull(empty.officialRate());
        assertFalse(empty.json().has("officialRate"));
        assertTrue(books.creditHeld(operator, "note", BigInteger.TEN).success());
        assertTrue(books.creditBacked(operator, "note", BigInteger.ONE).success());
        var quote = fiscal("1");
        assertEquals(Money.of(BigInteger.valueOf(11)), quote.before().liabilities());
        assertEquals(Money.of(BigInteger.TEN), quote.before().publicM1());
        var snapshot = JsonParser.parseString(BankUiSnapshot.json(books, operator, true, "management", false)).getAsJsonObject();
        assertEquals(quote.before().json(), snapshot.getAsJsonObject("centralDashboard"));
        var customer = JsonParser.parseString(BankUiSnapshot.json(books, operator, false, "savings", false)).getAsJsonObject();
        assertFalse(customer.has("centralDashboard"));
        assertTrue(BankPhrases.centralPreview(quote).stream().anyMatch(line -> line.zh().contains("抵押可发")));
    }

    @Test void chatClickExecutesTheExactTokenCommand() {
        String command = "/bank central confirm " + UUID.randomUUID();
        var text = BankTalk.run(null, new Spoken("确认", "Confirm", Tone.GREEN), command);
        var click = text.getStyle().getClickEvent();
        assertNotNull(click);
        assertEquals(ClickEvent.Action.RUN_COMMAND, click.getAction());
        assertEquals(command, click.getValue());
    }
}
