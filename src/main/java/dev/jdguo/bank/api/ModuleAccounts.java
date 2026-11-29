package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.ModuleSavings;
import dev.jdguo.bank.ledger.ModulePayment;
import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.persistence.BankRuntime;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.network.ServerPlayerEntity;
import java.math.BigInteger;
import java.math.BigDecimal;
import net.minecraft.server.MinecraftServer;
import java.util.Optional;
import java.util.UUID;

/** Server addon API: call from an owner-confirmed action, never directly from client packet arguments. */
public final class ModuleAccounts {
    private ModuleAccounts() {}
    public static TxResult open(ServerPlayerEntity owner, String addon, String purpose, UUID localKey) {
        if(!authenticated(owner,addon)) return TxResult.fail("denied","An online owner must request the account");
        final ModuleSavings request;
        try { request=new ModuleSavings(addon,owner.getUuid(),purpose,localKey); }
        catch(IllegalArgumentException | NullPointerException invalid) {
            return TxResult.fail("bad_account","Invalid account scope");
        }
        var current=BankRuntime.books().moduleSavings(request.id());
        if(request.equals(current)) return TxResult.okInstrument(BigInteger.ZERO,"Module account already open",request.id());
        return BankRuntime.transact(books->books.openModuleSavings(request));
    }
    public static Optional<ModuleSavings> find(ServerPlayerEntity owner, String addon, UUID accountId) {
        if(!authenticated(owner,addon)) return Optional.empty();
        return Optional.ofNullable(BankRuntime.books().moduleSavings(accountId))
                .filter(a->a.owner().equals(owner.getUuid()) && a.addon().equals(addon));
    }
    /** Empty means the account is not open or the bank/owner is unavailable; not a zero balance. */
    public static Optional<String> centralBalance(ServerPlayerEntity owner, String addon, String purpose, UUID localKey) {
        if(!authenticated(owner,addon)) return Optional.empty();
        try {
            var request=new ModuleSavings(addon,owner.getUuid(),purpose,localKey);
            var books=BankRuntime.books();
            if(!request.equals(books.moduleSavings(request.id())) || books.primaryVirtual()==null) return Optional.empty();
            return Optional.of(books.balanceExact(request.id(),books.primaryVirtual().id()).toPlainString());
        } catch(IllegalArgumentException | NullPointerException invalid) { return Optional.empty(); }
    }
    /** Funding is a separate owner-confirmed action. The account and payer are derived, never supplied by a delegate. */
    public static TxResult fund(ServerPlayerEntity owner, String addon, String purpose, UUID localKey,
                                BigInteger amount, UUID operation) {
        if(!authenticated(owner,addon)) return TxResult.fail("denied","An online owner must approve funding");
        final ModuleSavings account;
        try { account=new ModuleSavings(addon,owner.getUuid(),purpose,localKey); }
        catch(IllegalArgumentException | NullPointerException invalid) {
            return TxResult.fail("bad_account","Invalid account scope");
        }
        return BankRuntime.transact(books->books.fundModuleSavings(account,owner.getUuid(),amount,operation));
    }
    public static int paymentProtocol() { return 1; }

    /** Only from the owner's confirmed, server-quoted instruction. A random ID identifies one mandate. */
    public static TxResult authorizePayment(ServerPlayerEntity owner,String addon,String purpose,UUID localKey,
                                            UUID mandate,UUID payee,String currency,BigDecimal perPayment,
                                            BigDecimal total,long expiresAt) {
        if(!authenticated(owner,addon)) return TxResult.fail("denied","Live account owner required");
        try {
            var account=new ModuleSavings(addon,owner.getUuid(),purpose,localKey);
            var grant=new ModulePayment.Mandate(account,mandate,payee,currency,perPayment,total,expiresAt);
            long now=owner.getServer().getOverworld().getTime();
            return BankRuntime.transact(books->books.authorizeModulePayment(grant,owner.getUuid(),now));
        } catch(IllegalArgumentException | NullPointerException invalid) {
            return TxResult.fail("bad_mandate","Invalid module payment terms");
        }
    }

    public static TxResult revokePayment(ServerPlayerEntity owner,String addon,String purpose,UUID localKey,UUID mandate) {
        if(!authenticated(owner,addon)) return TxResult.fail("denied","Live account owner required");
        try {
            var account=new ModuleSavings(addon,owner.getUuid(),purpose,localKey);
            return BankRuntime.transact(books->books.revokeModulePayment(account,mandate,owner.getUuid()));
        } catch(IllegalArgumentException | NullPointerException invalid) {
            return TxResult.fail("bad_mandate","Invalid module payment terms");
        }
    }

    /** For installed, trusted server addons only. No owner or payee login required after approval. */
    public static ModulePayment.Outcome postPayment(MinecraftServer server,String addon,UUID owner,String purpose,UUID localKey,
                                                    UUID mandate,UUID operation,UUID payee,String currency,BigDecimal amount) {
        if(!ready(server,addon)) return ModulePayment.Outcome.UNAVAILABLE;
        try {
            var request=payment(addon,owner,purpose,localKey,mandate,operation,payee,currency,amount);
            var prior=BankRuntime.books().modulePaymentReceipt(request);
            if(prior!=ModulePayment.Outcome.NOT_FOUND) return prior;
            long now=server.getOverworld().getTime();
            var saved=BankRuntime.transact(books->books.postModulePayment(request,now));
            if(saved.success()) return BankRuntime.books().modulePaymentReceipt(request);
            return switch(saved.code()) {
                case "denied" -> ModulePayment.Outcome.DENIED;
                case "reference_conflict" -> ModulePayment.Outcome.CONFLICT;
                default -> ModulePayment.Outcome.UNAVAILABLE;
            };
        } catch(IllegalArgumentException | NullPointerException invalid) {
            return ModulePayment.Outcome.DENIED;
        }
    }

    /** Read-only; existing receipts remain available after mandate revocation or expiry. */
    public static ModulePayment.Outcome paymentReceipt(MinecraftServer server,String addon,UUID owner,String purpose,
                                                       UUID localKey,UUID mandate,UUID operation,UUID payee,String currency,
                                                       BigDecimal amount) {
        if(!ready(server,addon)) return ModulePayment.Outcome.UNAVAILABLE;
        try {
            return BankRuntime.books().modulePaymentReceipt(payment(addon,owner,purpose,localKey,mandate,operation,payee,currency,amount));
        } catch(IllegalArgumentException | NullPointerException invalid) {
            return ModulePayment.Outcome.DENIED;
        }
    }

    /** Does this newly due payment have an active, matching grant? No funds move here. */
    public static boolean canPostPayment(MinecraftServer server,String addon,UUID owner,String purpose,
                                         UUID localKey,UUID mandate,UUID operation,UUID payee,String currency,
                                         BigDecimal amount) {
        if(!ready(server,addon)) return false;
        try {
            return BankRuntime.books().canPostModulePayment(payment(addon,owner,purpose,localKey,mandate,operation,payee,currency,amount),
                    server.getOverworld().getTime());
        } catch(IllegalArgumentException | NullPointerException invalid) { return false; }
    }

    private static ModulePayment.Request payment(String addon,UUID owner,String purpose,UUID localKey,UUID mandate,
                                                  UUID operation,UUID payee,String currency,BigDecimal amount) {
        return new ModulePayment.Request(new ModuleSavings(addon,owner,purpose,localKey),mandate,operation,payee,currency,amount);
    }

    private static boolean ready(MinecraftServer server,String addon) {
        return addon!=null && server!=null && server==BankRuntime.server && BankRuntime.state!=null
                && server.getOverworld()!=null && server.isOnThread() && FabricLoader.getInstance().isModLoaded(addon);
    }
    private static boolean authenticated(ServerPlayerEntity owner,String addon) {
        if(owner==null) return false;
        var server=owner.getServer();
        return ready(server,addon) && owner.isAlive() && owner.networkHandler!=null
                && server.getPlayerManager().getPlayer(owner.getUuid())==owner
                && !owner.getClass().getName().equals("carpet.patches.EntityPlayerMPFake");
    }
}
