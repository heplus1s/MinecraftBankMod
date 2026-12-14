package dev.jdguo.bank.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.jdguo.bank.api.OfflineSettlementTest;
import dev.jdguo.bank.api.SovereignFxSettlement;
import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.currency.IssuanceBackingMode;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.CreditPolicyCeilingMode;
import dev.jdguo.bank.ledger.Money;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.persistence.BankWorldState;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;

import static dev.jdguo.bank.currency.IssuanceBackingMode.*;
import static dev.jdguo.bank.persistence.BankRuntime.books;
import static org.junit.jupiter.api.Assertions.*;

/** Invoked inside OfflineSettlementTest's private game fixtures, using the real /bank tree. */
public final class FinancialCommandScenarios extends OfflineSettlementTest.Scenarios {
    private final CommandDispatcher<ServerCommandSource> dispatcher = new CommandDispatcher<>();

    public FinancialCommandScenarios(Path path) throws Exception {
        super(path);
        dispatcher.register(BankCommands.commandTree(null));
    }

    // Each invocation gets a fresh source and the same concatenating output as RCON.
    private String execute(ServerPlayerEntity player, int level, String command, int expected) throws Exception {
        StringBuilder output = new StringBuilder();
        Consumer<Text> feedback = line -> {
            if (player != null && !output.isEmpty()) output.append('\n');
            output.append(line.getString());
        };
        var source = ServerCommandSource.class
                .getConstructor(MinecraftServer.class, ServerPlayerEntity.class, int.class, Consumer.class)
                .newInstance(BankRuntime.server, player, level, feedback);
        assertEquals(expected, dispatcher.execute("bank " + command, source), () -> command + " " + output);
        assertFalse(output.isEmpty(), command);
        return output.toString();
    }

    private String op(String command) throws Exception {
        return execute(null, 2, command, 1);
    }

    private void rejected(String command, String code) throws Exception {
        String output = execute(null, 2, command, 0);
        assertTrue(output.contains("code=" + code), output);
    }

    private ServerPlayerEntity player() throws Exception {
        return ServerPlayerEntity.class.getConstructor(MinecraftServer.class).newInstance(BankRuntime.server);
    }

    private String token(String output) {
        String line = output.lines().filter(s -> s.startsWith("confirm_token=")).findFirst().orElseThrow();
        return UUID.fromString(line.substring("confirm_token=".length())).toString();
    }

    public void console() throws Exception {
        String before = books().toJson();
        String preview = op("central preview FISCAL_INFRA 10");
        assertTrue(preview.contains("+10 note"), preview);
        assertTrue(preview.contains("央行券负债"), preview);
        String token = token(preview);
        rejected("central confirm wrong", "invalid_token");
        assertEquals(before, books().toJson());
        String confirmed = op("central confirm " + token);
        assertTrue(confirmed.contains("code=ok"));
        assertEquals(token, token(confirmed));
        assertEquals(Money.parse("10"), books().treasuryExact("note"));
        rejected("central confirm " + token, "invalid_token");
        assertEquals(books().toJson(), Files.readString(backup));
    }

    public void sessions() throws Exception {
        var player = player();
        String chat = token(execute(player, 2, "central preview FISCAL_INFRA 15", 1));
        var buttons = (Text) player.getClass().getField("buttons").get(player);
        var commands = buttons.getSiblings().stream().map(t -> t.getStyle().getClickEvent())
                .filter(click -> click != null && click.getAction() == ClickEvent.Action.RUN_COMMAND)
                .map(ClickEvent::getValue).toList();
        assertEquals(List.of("/bank central confirm " + chat, "/bank central cancel " + chat), commands);
        String console = token(op("central preview FISCAL_INFRA 10"));
        assertNotEquals(chat, console);
        rejected("central confirm " + chat, "invalid_token");
        rejected("central cancel " + chat, "invalid_token");
        assertTrue(op("central cancel " + console).contains("code=ok"));
        rejected("central confirm " + console, "invalid_token");
        assertTrue(execute(player, 2, "central confirm " + chat, 1).contains("code=ok"));
        assertEquals(Money.parse("15"), books().treasuryExact("note"));
        execute(player, 2, "central preview FISCAL_INFRA 1", 1);
        execute(player, 2, "central cancel", 1);
        op("central preview FISCAL_INFRA 1");
        op("central cancel");
        rejected("central cancel", "invalid_token");
    }

    public void stale() throws Exception {
        String token = token(op("central preview FISCAL_INFRA 1"));
        op("admin backing note SOVEREIGN_CREDIT 10000 3000");
        String before = books().toJson();
        rejected("central confirm " + token, "stale_preview");
        rejected("central confirm " + token, "invalid_token");
        String denied = execute(null, 2, "central preview FISCAL_INFRA 1001", 0);
        rejected("central confirm " + token(denied), "invalid_preview");
        String fresh = token(op("central preview FISCAL_INFRA 1"));
        BankRuntime.state = new BankWorldState(books().copyExact());
        rejected("central confirm " + fresh, "invalid_token");
        assertEquals(before, books().toJson());
    }

    public void backing() throws Exception {
        books().setCreditPolicyCeiling(BigInteger.TEN, CreditPolicyCeilingMode.TOTAL_LIABILITY_GAP);
        String output = op("admin backing note FRACTIONAL_RESERVE 2000 5000");
        assertTrue(output.contains("mode=FRACTIONAL_RESERVE"), output);
        assertTrue(output.contains("minReserveRatio=0.2000"), output);
        assertTrue(output.contains("creditLimit=5000"), output);
        checkPolicy(FRACTIONAL_RESERVE);
        assertTrue(op("admin backing note SOVEREIGN_CREDIT").contains("mode=SOVEREIGN_CREDIT"));
        checkPolicy(SOVEREIGN_CREDIT);
        String before = books().toJson();
        rejected("admin backing missing FULL_RESERVE", "unknown_currency");
        rejected("admin backing diamond FULL_RESERVE", "not_issuable");
        rejected("admin backing note BAD 3000 40", "invalid_backing_mode");
        assertEquals(before, books().toJson());
        assertEquals(before, Files.readString(backup));
        op("admin backing note FULL_RESERVE 10000");
        assertEquals(FULL_RESERVE, books().liveIssuanceBackingMode());
        assertEquals(Money.parse("1"), books().currency("note").minReserveRatio());
    }

    private void checkPolicy(IssuanceBackingMode mode) throws Exception {
        String saved = Files.readString(backup);
        assertEquals(books().toJson(), saved);
        var restored = BankBooks.fromJson(saved, BankConfig.defaults());
        for (var copy : List.of(books().copyExact(), restored)) {
            copy.applyPolicy(BankConfig.defaults());
            assertEquals(mode, copy.liveIssuanceBackingMode());
            assertEquals(mode, copy.effectiveMode(copy.primaryVirtual()));
            assertEquals(Money.parse("0.2"), copy.primaryVirtual().minReserveRatio());
            assertEquals(BigInteger.valueOf(5000), copy.creditPolicyCeiling());
            assertEquals(CreditPolicyCeilingMode.TOTAL_LIABILITY_GAP, copy.creditPolicyCeilingMode());
        }
        BankRuntime.state = new BankWorldState(restored);
    }

    public void registry() throws Exception {
        var player = player();
        assertTrue(execute(player, 0, "sovereign list", 1).contains("count=0"));
        String registered = op("admin sovereign register a \"央行 甲\" MANAGED_FLOAT");
        assertTrue(registered.contains("displayName=\"央行 甲\""), registered);
        execute(player, 2, "admin sovereign register b Beta HARD_PEG 1250000", 1);
        BankRuntime.state = new BankWorldState(BankBooks.fromJson(Files.readString(backup), BankConfig.defaults()));
        var a = SovereignFxSettlement.find("a").orElseThrow();
        assertEquals(new UUID(0, 0), a.issuerId());
        assertEquals(a.issuerId(), a.treasuryAccountId());
        var b = SovereignFxSettlement.find("b").orElseThrow();
        assertEquals(player.getUuid(), b.issuerId());
        assertEquals(b.issuerId(), b.treasuryAccountId());
        assertTrue(op("sovereign info b").contains("eMicro=1250000"));
        assertTrue(execute(player, 0, "sovereign list", 1).contains("currencies=a,b"));
        String info = execute(player, 0, "sovereign info a", 1);
        for (String field : List.of("currencyId=a", "eMicro=1000000", "pMicro=1000000", "regime=MANAGED_FLOAT",
                "light=GREEN", "weakRejected=false", "displayName=\"央行 甲\"")) assertTrue(info.contains(field), info);
        String before = books().toJson();
        rejected("admin sovereign register a Changed FREE_FLOAT", "currency_conflict");
        rejected("admin sovereign register c Gamma CURRENCY_UNION", "union_required");
        rejected("admin sovereign register c Gamma BAD", "invalid_regime");
        rejected("sovereign info c", "unknown_sovereign");
        assertEquals(before, books().toJson());
        assertEquals(before, Files.readString(backup));
    }

    public void trade() throws Exception {
        var player = player();
        op("admin sovereign register a Alpha FREE_FLOAT");
        String quote = execute(player, 0, "fx quote note a 10", 1);
        for (String field : List.of("payAmount=10.15", "receiveAmount=10", "spreadToReserve=0.15",
                "ePayMicro=1000000", "eReceiveMicro=1000000", "quoteSerial=")) assertTrue(quote.contains(field), quote);
        String receipt = op("admin fx settle Buyer Seller " + tax + " note a 10 2000");
        assertTrue(receipt.contains("code=ok buyerPaid=10.15 sellerReceived=8 taxReceived=2 spreadToReserve=0.15"), receipt);
        assertTrue(receipt.endsWith(quote.substring(quote.indexOf("quoteSerial="))), receipt);
        assertEquals(Money.parse("1989.85"), books().balanceExact(buyer, "note"));
        assertEquals(Money.parse("8"), books().balanceExact(seller, "a"));
        assertEquals(Money.parse("2"), books().balanceExact(tax, "a"));
        assertEquals(Money.parse("0.15"), books().fxClearingReserve());
        books().checkInvariants();
        var committed = books();
        String saved = Files.readString(backup);
        assertEquals(committed.toJson(), saved);
        rejected("admin fx settle " + buyer + " " + seller + " " + tax + " note a 2000 100", "insufficient_funds");
        rejected("admin fx settle Buyer Unknown " + tax + " note a 10 0", "bad_account");
        rejected("admin fx settle Buyer Seller 1-1-1-1-1 note a 10 0", "bad_account");
        rejected("admin fx settle Buyer Seller " + tax + " note a 10 10000", "bad_tax");
        assertSame(committed, books());
        assertEquals(saved, books().toJson());
        assertEquals(saved, Files.readString(backup));
    }

    public void quotes() throws Exception {
        op("admin sovereign register a Alpha HARD_PEG 2000000");
        var player = player();
        String before = books().toJson();
        String quote = execute(player, 0, "fx quote note a 1.25", 1);
        assertTrue(quote.contains("payAmount=2.5375 receiveAmount=1.25"), quote);
        assertTrue(quote.contains("ePayMicro=1000000 eReceiveMicro=2000000"), quote);
        op("fx quote note a 5");
        rejected("fx quote note absent 2", "unknown_currency");
        rejected("fx quote note a 1.00001", "bad_amount");
        rejected("fx quote note a 1e500", "bad_amount");
        rejected("admin fx settle Buyer Seller " + tax + " note a 5 0", "stale_quote");
        assertEquals(before, books().toJson());
        op("admin fx settle Buyer Seller " + tax + " note a 1.25 0");
        assertEquals(Money.parse("1.25"), books().balanceExact(seller, "a"));
    }

    public void permissions() throws Exception {
        String before = books().toJson();
        var player = player();
        for (String command : List.of("central preview FISCAL_INFRA 1", "central confirm test", "central cancel",
                "admin backing note FRACTIONAL_RESERVE", "admin sovereign register a Alpha FREE_FLOAT",
                "admin fx settle Buyer Seller " + tax + " note a 10 0")) {
            assertThrows(CommandSyntaxException.class, () -> execute(player, 1, command, 1), command);
        }
        assertEquals(before, books().toJson());
    }

    public void failedSave() throws Exception {
        var current = books();
        String before = Files.readString(backup);
        Files.createDirectory(backup.resolveSibling(backup.getFileName() + ".transaction.tmp"));
        rejected("admin backing note FRACTIONAL_RESERVE 2500 8000", "save_failed");
        rejected("admin sovereign register a Alpha FREE_FLOAT", "ledger_unavailable");
        assertSame(current, books());
        assertEquals(before, books().toJson());
        assertEquals(before, Files.readString(backup));
        assertTrue(SovereignFxSettlement.find("a").isEmpty());
    }
}
