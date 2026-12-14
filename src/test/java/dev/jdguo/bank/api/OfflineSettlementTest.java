package dev.jdguo.bank.api;

import com.google.gson.JsonParser;
import dev.jdguo.bank.commands.FinancialCommandScenarios;
import dev.jdguo.bank.currency.BankConfig;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.ModulePayment.Outcome;
import dev.jdguo.bank.ledger.Money;
import dev.jdguo.bank.market.NoteRegime;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.persistence.BankWorldState;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.tools.ToolProvider;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static dev.jdguo.bank.api.SovereignFxSettlement.*;
import static dev.jdguo.bank.persistence.BankRuntime.books;
import static dev.jdguo.bank.sovereign.ExchangeRateRegime.FREE_FLOAT;
import static java.math.BigDecimal.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the real facades, copy-on-write runtime and atomic file commit with no game process. */
public class OfflineSettlementTest {
    @TempDir static Path classes;
    @TempDir Path world;

    // Supply only the game/loader calls used by these endpoints. A private class loader keeps
    // these fixtures out of both the mod and the rest of the test suite's Minecraft classpath.
    private static final Map<String, String> STUBS = Map.of(
            "net.fabricmc.loader.api.FabricLoader", """
                public interface FabricLoader {
                    static FabricLoader getInstance() { return id -> true; }
                    boolean isModLoaded(String id);
                }""",
            "net.minecraft.util.WorldSavePath", """
                public class WorldSavePath { public static final WorldSavePath ROOT = new WorldSavePath(); }""",
            "net.minecraft.server.world.ServerWorld", """
                public class ServerWorld { public long getTime() { return 1; } }""",
            "net.minecraft.server.MinecraftServer", """
                import java.nio.file.Path;
                import net.minecraft.server.world.ServerWorld;
                public class MinecraftServer {
                    private final PlayerManager players = new PlayerManager();
                    private final Path path;
                    public MinecraftServer(Path path) { this.path = path; }
                    public Path getSavePath(net.minecraft.util.WorldSavePath root) { return path; }
                    public boolean isOnThread() { return true; }
                    public ServerWorld getOverworld() { return new ServerWorld(); }
                    public PlayerManager getPlayerManager() { return players; }
                    public net.minecraft.util.UserCache getUserCache() { return new net.minecraft.util.UserCache(); }
                }""",
            "net.minecraft.util.UserCache", """
                import com.mojang.authlib.GameProfile;
                import java.util.*;
                public class UserCache {
                    public Optional<GameProfile> findByName(String name) {
                        return "Seller".equals(name) ? Optional.of(new GameProfile(new UUID(0, 2), name)) : Optional.empty();
                    }
                }""",
            "net.minecraft.server.command.ServerCommandSource", """
                import java.util.function.*;
                import net.minecraft.server.MinecraftServer;
                import net.minecraft.server.network.ServerPlayerEntity;
                import net.minecraft.text.Text;
                public record ServerCommandSource(MinecraftServer getServer, ServerPlayerEntity getPlayer,
                                                  int level, Consumer<Text> feedback) {
                    public boolean hasPermissionLevel(int required) { return level >= required; }
                    public void sendFeedback(Supplier<Text> line, boolean broadcast) {
                        if (broadcast) throw new AssertionError("Private command feedback was broadcast");
                        feedback.accept(line.get());
                    }
                }""",
            "net.minecraft.server.PlayerManager", """
                import net.minecraft.server.network.ServerPlayerEntity;
                public class PlayerManager {
                    public ServerPlayerEntity current;
                    public ServerPlayerEntity getPlayer(java.util.UUID id) { return current; }
                    public ServerPlayerEntity getPlayer(String name) { return "Buyer".equals(name) ? current : null; }
                }""",
            "net.minecraft.server.network.ServerPlayNetworkHandler", "public class ServerPlayNetworkHandler {}",
            "net.minecraft.server.network.ServerPlayerEntity", """
                import net.minecraft.server.MinecraftServer;
                public class ServerPlayerEntity {
                    public ServerPlayNetworkHandler networkHandler = new ServerPlayNetworkHandler();
                    private final MinecraftServer server;
                    public ServerPlayerEntity(MinecraftServer server) {
                        this.server = server;
                        server.getPlayerManager().current = this;
                    }
                    public MinecraftServer getServer() { return server; }
                    public java.util.UUID getUuid() { return new java.util.UUID(0, 1); }
                    public boolean isAlive() { return true; }
                    public boolean hasPermissionLevel(int level) { return level <= 2; }
                    public net.minecraft.text.Text buttons;
                    public void sendMessage(net.minecraft.text.Text text, boolean overlay) { buttons = text; }
                }""",
            "carpet.patches.EntityPlayerMPFake", """
                public class EntityPlayerMPFake extends net.minecraft.server.network.ServerPlayerEntity {
                    public EntityPlayerMPFake(net.minecraft.server.MinecraftServer server) { super(server); }
                }""");

    @BeforeAll static void compileGameFixtures() throws Exception {
        var classpath = new java.util.StringJoiner(java.io.File.pathSeparator);
        for (var type : List.of(net.minecraft.text.Text.class, com.mojang.brigadier.Message.class,
                com.mojang.authlib.GameProfile.class)) {
            classpath.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        }
        var args = new ArrayList<>(List.of("-proc:none", "-classpath", classpath.toString(), "-d", classes.toString()));
        for (var stub : STUBS.entrySet()) {
            var name = stub.getKey();
            int dot = name.lastIndexOf('.');
            var file = classes.resolve(name.substring(dot + 1) + ".java");
            Files.writeString(file, "package " + name.substring(0, dot) + ";\n" + stub.getValue());
            args.add(file.toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));
    }

    private void run(String scenario) throws Throwable {
        run(Scenarios.class, scenario);
    }

    private void run(Class<?> scenarioClass, String scenario) throws Throwable {
        var urls = new URL[]{classes.toUri().toURL(), BankRuntime.class.getProtectionDomain().getCodeSource().getLocation(),
                getClass().getProtectionDomain().getCodeSource().getLocation()};
        try (var loader = new URLClassLoader(urls, getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!STUBS.containsKey(name) && !name.startsWith("dev.jdguo.bank.")) return super.loadClass(name, resolve);
                Class<?> type = findLoadedClass(name);
                if (type == null) type = findClass(name);
                if (resolve) resolveClass(type);
                return type;
            }
        }) {
            var cases = loader.loadClass(scenarioClass.getName());
            var instance = cases.getConstructor(Path.class).newInstance(world);
            cases.getMethod(scenario).invoke(instance);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    @Test void carpetFakeCannotOpenAuthorizeOrPost() throws Throwable { run("fake"); } // #26
    @Test void paidPayrollWithoutBotAuthorityIsUnavailable() throws Throwable { run("payroll"); } // #27
    @Test void repeatedFreezeDoesNotDebitTwice() throws Throwable { run("freeze"); } // #28
    @Test void rollbackRestoresPendingPayoutOnce() throws Throwable { run("rollback"); } // #29
    @Test void fxPublishesOneDurableCheckpointOrNothing() throws Throwable { run("split"); }
    @Test void buyerPreviewSurvivesBookReplacementAndRejectsHigherPrice() throws Throwable { run("preview"); }
    @Test void consoleFeedbackConfirmsOnce() throws Throwable { run(FinancialCommandScenarios.class, "console"); }
    @Test void playerAndConsolePreviewsAreIndependent() throws Throwable { run(FinancialCommandScenarios.class, "sessions"); }
    @Test void consoleDetectsPolicyChangesAndWorldReplacement() throws Throwable { run(FinancialCommandScenarios.class, "stale"); }
    @Test void backingCommandsSurviveReload() throws Throwable { run(FinancialCommandScenarios.class, "backing"); }
    @Test void sovereignCommandsPreserveIdentityAndLabel() throws Throwable { run(FinancialCommandScenarios.class, "registry"); }
    @Test void fxCommandsResolveAccountsAndSettleAtomically() throws Throwable { run(FinancialCommandScenarios.class, "trade"); }
    @Test void indicativeQuoteDoesNotReplaceBuyerPreview() throws Throwable { run(FinancialCommandScenarios.class, "quotes"); }
    @Test void financialWritesRequirePermissionTwo() throws Throwable { run(FinancialCommandScenarios.class, "permissions"); }
    @Test void failedCommandSavePublishesNoPolicyOrLabel() throws Throwable { run(FinancialCommandScenarios.class, "failedSave"); }

    @Test void unloadedFacadeDoesNotIssueEmptyQuotesOrReceipts() {
        assertNull(BankRuntime.state);
        assertTrue(listAll().isEmpty());
        assertTrue(find("a").isEmpty());
        assertEquals("ledger_unavailable", registerSovereign(UUID.randomUUID(), UUID.randomUUID(), "a", FREE_FLOAT, 1).code());
        assertEquals("ledger_unavailable", assertThrows(IllegalStateException.class,
                () -> quoteCrossCurrency("a", "note", ONE, null)).getMessage());
        assertEquals("ledger_unavailable", settleAtomicSplit(null, null, null, "a", "note", ONE, ZERO).code());
    }

    public static class Scenarios {
        protected final UUID buyer = new UUID(0, 1), seller = new UUID(0, 2), tax = new UUID(0, 3);
        protected final Path backup;

        public Scenarios(Path path) throws Exception {
            BankRuntime.server = MinecraftServer.class.getConstructor(Path.class).newInstance(path);
            BankRuntime.state = new BankWorldState(BankBooks.create(BankConfig.defaults()));
            backup = BankWorldState.backupPath(BankRuntime.server);
            assertTrue(BankRuntime.transact(b -> b.creditHeld(buyer, "note", valueOf(2000))).success());
        }

        public void fake() throws Exception {
            UUID key = UUID.randomUUID(), mandate = UUID.randomUUID();
            var server = BankRuntime.server;
            var fake = (ServerPlayerEntity) Class.forName("carpet.patches.EntityPlayerMPFake")
                    .getConstructor(MinecraftServer.class).newInstance(server);
            assertSame(fake, server.getPlayerManager().getPlayer(buyer));
            String before = books().toJson();
            assertEquals("denied", ModuleAccounts.open(fake, "test", "payroll", key).code());
            assertEquals("denied", ModuleAccounts.authorizePayment(fake, "test", "payroll", key,
                    mandate, seller, "note", ONE, TEN, 100).code());
            assertEquals(Outcome.DENIED, ModuleAccounts.postPayment(server, "test", buyer, "payroll", key,
                    mandate, UUID.randomUUID(), seller, "note", ONE));
            assertEquals(before, books().toJson());
            // Positive control with the same UUID, registration and network state.
            var player = ServerPlayerEntity.class.getConstructor(MinecraftServer.class).newInstance(server);
            assertTrue(ModuleAccounts.open(player, "test", "payroll", key).success());
        }

        public void payroll() {
            var op = UUID.randomUUID();
            assertTrue(BankRuntime.transact(b -> b.postBotRedemption(buyer, seller, op, "note", ONE)).success());
            assertEquals(Outcome.PAID, BotRedemption.receipt(BankRuntime.server, buyer, seller, op, "note", ONE));
            String before = books().toJson();
            Outcome result = BotRedemption.revokePaidPayroll(BankRuntime.server, buyer, seller, tax, op, "note", ONE);
            assertEquals(Outcome.UNAVAILABLE, result);
            assertEquals(before, books().toJson());
        }

        public void freeze() {
            for (int i = 0; i < 2; i++) {
                assertTrue(ContractEscrow.freeze(buyer, seller, "note", BigInteger.TEN, "contract", "op").success());
                assertEquals(BigInteger.TEN, ContractEscrow.status("contract").locked());
                assertEquals(Money.parse("1990"), books().balanceExact(buyer, "note"));
            }
            books().checkInvariants();
        }

        public void rollback() {
            var b = books();
            assertTrue(b.transferShopOperating(buyer, BigInteger.valueOf(100), true).success());
            assertTrue(b.createPersonalNote(seller, "售", NoteRegime.FLOAT, "diamond", BigInteger.ONE).success());
            assertTrue(b.issuePersonalNoteUnbacked(seller, BigInteger.TEN).success());
            assertTrue(b.deposit(seller, "diamond", BigInteger.TEN).success());
            assertTrue(b.depositPersonalReserveExact(seller, TEN).success());
            assertTrue(b.listPersonal(seller, "售", BigInteger.valueOf(3)).success());
            var coin = b.personalNote(seller).id();
            var price = Money.parse("1.25");
            var q = JsonParser.parseString(MarketSettlement.quoteSystemPayout("shop", coin, price)).getAsJsonObject();
            assertTrue(MarketSettlement.executeSystemPayout("shop", buyer, coin, price,
                    q.get("fingerprint").getAsString(), "pending").success());
            assertEquals(Money.parse("98.75"), books().systemAvailableBalance("shop", "note"));
            for (int i = 0; i < 2; i++) {
                assertTrue(MarketSettlement.rollbackSystemPayout("pending").success());
                assertEquals("rolled_back", books().settlementStatus("pending"));
                assertEquals(Money.parse("100"), books().systemAvailableBalance("shop", "note"));
                assertEquals(0, TEN.compareTo(books().personalHoldingExact(coin, seller)));
                assertEquals(BigInteger.valueOf(3), books().personalOffered(coin, seller));
                assertEquals(Money.ZERO, books().balanceExact(seller, "note"));
            }
            books().checkInvariants();
        }

        public void split() throws Exception {
            assertTrue(registerSovereign(seller, tax, "a", FREE_FLOAT, E_MICRO_SCALE).success());
            var info = new SovereignInfo("a", seller, tax, FREE_FLOAT, E_MICRO_SCALE, E_MICRO_SCALE,
                    dev.jdguo.bank.sovereign.CreditTrafficLight.GREEN, false, null);
            assertEquals(info, find("a").orElseThrow());
            assertEquals(List.of(info), listAll());
            assertThrows(UnsupportedOperationException.class, () -> listAll().clear());
            var q = quoteCrossCurrency("note", "a", TEN, buyer);
            var current = books();
            var before = Files.readString(backup);
            var blocked = Files.createDirectory(backup.resolveSibling(backup.getFileName() + ".transaction.tmp"));
            var failed = settleAtomicSplit(buyer, seller, tax, "a", "note", TEN, new BigDecimal("0.2"));
            assertFalse(failed.success());
            assertEquals("ledger_unavailable", failed.code());
            assertEquals(Money.ZERO, failed.buyerPaid());
            assertSame(current, books());
            assertEquals(before, Files.readString(backup));
            Files.delete(blocked);
            var success = settleAtomicSplit(buyer, seller, tax, "a", "note", TEN, new BigDecimal("0.2"));
            assertTrue(success.success());
            assertEquals(q.quoteSerial(), success.quoteSerial());
            assertEquals(current.checkpoint() + 1, books().checkpoint());
            assertEquals(Money.parse("1989.85"), books().balanceExact(buyer, "note"));
            assertEquals(Money.parse("8"), books().balanceExact(seller, "a"));
            assertEquals(Money.parse("2"), books().balanceExact(tax, "a"));
            assertEquals(Money.parse("0.15"), books().fxClearingReserve());
            assertEquals(books().toJson(), Files.readString(backup));
            current = books();
            before = current.toJson();
            var rejected = settleAtomicSplit(buyer, seller, tax, "a", "note", valueOf(2000), ZERO);
            assertEquals("insufficient_funds", rejected.code());
            assertSame(current, books());
            assertEquals(before, books().toJson());
            assertEquals(before, Files.readString(backup));
        }

        public void preview() {
            assertTrue(registerSovereign(seller, tax, "a", FREE_FLOAT, E_MICRO_SCALE).success());
            var q = quoteCrossCurrency("note", "a", ONE, buyer);
            assertTrue(BankRuntime.transact(b -> b.recordSovereignTrade("a", TEN)).success());
            assertTrue(BankRuntime.transact(b -> b.runSovereignMacro(1)).success());
            assertTrue(quoteCrossCurrency("note", "a", ONE, null).payAmount().compareTo(q.payAmount()) > 0);
            var before = books().toJson();
            assertEquals("slippage", settleAtomicSplit(buyer, seller, tax, "a", "note", ONE, ZERO).code());
            assertEquals(before, books().toJson());
            var refreshed = quoteCrossCurrency("note", "a", ONE, buyer);
            var r = settleAtomicSplit(buyer, seller, tax, "a", "note", ONE, ZERO);
            assertTrue(r.success());
            assertEquals(refreshed.payAmount(), r.buyerPaid());
        }
    }
}
