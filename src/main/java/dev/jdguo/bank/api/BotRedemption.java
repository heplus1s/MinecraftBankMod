package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.ModulePayment.Outcome;
import dev.jdguo.bank.persistence.BankRuntime;
import java.math.BigDecimal;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

/** Narrow server bridge for spending a consenting in-game Bot's own savings. No human-payer endpoint. */
public final class BotRedemption {
    private BotRedemption() {}
    public static boolean hasFunds(ServerPlayerEntity resident,String currency,BigDecimal amount) {
        if(!ordinary(resident) || currency==null || amount==null || amount.signum()<=0) return false;
        return BankRuntime.books().balanceExact(resident.getUuid(),currency).compareTo(amount)>=0;
    }
    public static Outcome post(ServerPlayerEntity resident,UUID owner,UUID operation,String currency,BigDecimal amount) {
        if(!ordinary(resident)) return Outcome.UNAVAILABLE;
        try {
            var authority=Class.forName("dev.societybots.fabric.SocietyBotsMod");
            if(!Boolean.TRUE.equals(authority.getMethod("permitsRedemption",ServerPlayerEntity.class,UUID.class,
                    UUID.class,String.class,BigDecimal.class).invoke(null,resident,owner,operation,currency,amount))) return Outcome.DENIED;
        } catch(ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return Outcome.UNAVAILABLE; }
        UUID payer=resident.getUuid();
        var prior=receipt(resident.getServer(),payer,owner,operation,currency,amount);
        if(prior!=Outcome.NOT_FOUND) return prior;
        var saved=BankRuntime.transact(row->row.postBotRedemption(payer,owner,operation,currency,amount));
        return saved.success()?receipt(resident.getServer(),payer,owner,operation,currency,amount):Outcome.UNAVAILABLE;
    }
    public static Outcome receipt(MinecraftServer server,UUID resident,UUID owner,UUID operation,String currency,BigDecimal amount) {
        return ready(server)?BankRuntime.books().botRedemptionReceipt(resident,owner,operation,currency,amount):Outcome.UNAVAILABLE;
    }
    /** Clear only the paid redemption's exact household mandate; neither player needs to be online. */
    public static Outcome revokePaidPayroll(MinecraftServer server,UUID resident,UUID owner,UUID contract,
                                            UUID operation,String currency,BigDecimal amount) {
        if(!ready(server) || contract==null) return Outcome.UNAVAILABLE;
        Outcome paid=receipt(server,resident,owner,operation,currency,amount);
        if(paid!=Outcome.PAID) return paid;
        try {
            var authority=Class.forName("dev.societybots.fabric.SocietyBotsMod");
            if(!Boolean.TRUE.equals(authority.getMethod("permitsRedemptionPayrollRevocation",MinecraftServer.class,
                    UUID.class,UUID.class,UUID.class,UUID.class,String.class,BigDecimal.class)
                    .invoke(null,server,resident,owner,contract,operation,currency,amount))) return Outcome.DENIED;
            var saved=BankRuntime.transact(books->books.revokePaidBotRedemptionMandate(resident,owner,contract,operation,currency,amount));
            return saved.success()?Outcome.PAID:"denied".equals(saved.code())?Outcome.DENIED:Outcome.UNAVAILABLE;
        } catch(ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return Outcome.UNAVAILABLE; }
    }
    private static boolean ready(MinecraftServer server) {
        return server!=null && server.isOnThread() && BankRuntime.server==server && BankRuntime.state!=null
                && FabricLoader.getInstance().isModLoaded("societybots");
    }
    private static boolean ordinary(ServerPlayerEntity bot) {
        if(bot==null || !ready(bot.getServer()) || !bot.isAlive() || !bot.getClass().getName().equals("carpet.patches.EntityPlayerMPFake")
                || bot.getServer().getPlayerManager().getPlayer(bot.getUuid())!=bot) return false;
        try {
            var authority=Class.forName("dev.societybots.fabric.SocietyBotsMod");
            return Boolean.TRUE.equals(authority.getMethod("isRegisteredOrdinary",ServerPlayerEntity.class).invoke(null,bot));
        } catch(ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return false; }
    }
}
